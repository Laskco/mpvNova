package app.mpvnova.player.network

import net.schmizz.sshj.ConfigImpl
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import net.schmizz.sshj.userauth.password.PasswordUtils
import net.schmizz.sshj.userauth.password.Resource
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.IOException
import java.security.Security
import java.util.EnumSet

private const val SFTP_CONNECT_TIMEOUT_MS = 10_000
private const val SFTP_SO_TIMEOUT_MS = 15_000
private const val SFTP_READAHEAD_MAX_UNCONFIRMED = 16
private const val MILLIS_PER_SECOND = 1_000L

internal object SftpClientManager {
    private val bcLock = Any()
    @Volatile
    private var bcInitialized = false

    private fun ensureBouncyCastleProvider() {
        if (bcInitialized) return
        synchronized(bcLock) {
            if (bcInitialized) return
            val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (existing !is BouncyCastleProvider) {
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
                Security.addProvider(BouncyCastleProvider())
            }
            bcInitialized = true
        }
    }

    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val ssh = connectAndAuthenticate(server)
        return try {
            ssh.newSFTPClient().use { client ->
                val remoteDir = buildRemotePath(server.basePath, relativePath, isDir = true)
                val baseRel = NetworkModels.normalizeRelativePath(relativePath)
                client.ls(remoteDir).mapNotNull { info -> toNetworkEntry(client, baseRel, info) }
            }
        } finally {
            closeQuietly(ssh)
        }
    }

    private fun toNetworkEntry(
        client: SFTPClient,
        baseRel: String,
        info: RemoteResourceInfo,
    ): NetworkEntry? {
        val name = info.name?.trim().orEmpty()
        if (name.isEmpty() || name == "." || name == "..") return null
        val isDir = resolveIsDirectory(client, info.path, info.attributes.type)
        val size = if (isDir) -1L else info.attributes.size.coerceAtLeast(0L)
        return NetworkEntry(
            name = name,
            path = NetworkModels.joinRelativePath(baseRel, name),
            isDirectory = isDir,
            sizeBytes = size,
            modifiedAtMs = info.attributes.mtime * MILLIS_PER_SECOND,
        )
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val startMs = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        return NetworkTestResult(true, "Connected (${entries.size} items, ${elapsed}ms)")
    }

    fun openStreamHandle(server: NetworkServer, relativePath: String): RandomAccessStreamHandle =
        SftpStreamHandle(server, relativePath)

    private val baseSshConfig: DefaultConfig by lazy {
        ensureBouncyCastleProvider()
        DefaultConfig()
    }

    /**
     * Clone a pre-probed DefaultConfig so sshj 0.50.0 does not re-run cipher/ML-KEM
     * self-tests on every SFTP connect while keeping per-connection lists isolated.
     */
    private fun newSshConfig(): ConfigImpl = ConfigImpl().apply {
        val base = baseSshConfig
        version = base.version
        randomFactory = base.randomFactory
        keepAliveProvider = base.keepAliveProvider
        keyExchangeFactories = ArrayList(base.keyExchangeFactories)
        cipherFactories = ArrayList(base.cipherFactories)
        compressionFactories = ArrayList(base.compressionFactories)
        macFactories = ArrayList(base.macFactories)
        keyAlgorithms = ArrayList(base.keyAlgorithms)
        fileKeyProviderFactories = ArrayList(base.fileKeyProviderFactories)
        isWaitForServerIdentBeforeSendingClientIdent = base.isWaitForServerIdentBeforeSendingClientIdent
        loggerFactory = base.loggerFactory
        isVerifyHostKeyCertificates = base.isVerifyHostKeyCertificates
        maxCircularBufferSize = base.maxCircularBufferSize
        timeoutMs = base.timeoutMs
        channelReadTimeoutMs = base.channelReadTimeoutMs
        channelErrorReadTimeoutMs = base.channelErrorReadTimeoutMs
    }

    private fun connectAndAuthenticate(server: NetworkServer, timeoutMs: Int? = null): SSHClient {
        ensureBouncyCastleProvider()
        val ssh = SSHClient(newSshConfig())
        ssh.connectTimeout = timeoutMs ?: SFTP_CONNECT_TIMEOUT_MS
        ssh.timeout = timeoutMs ?: SFTP_SO_TIMEOUT_MS
        ssh.addHostKeyVerifier(SshHostKeyStore.createVerifier())
        try {
            ssh.connect(server.host.trim(), server.effectivePort())
            val user = server.username.trim()
            if (user.isEmpty()) {
                throw IOException("SFTP requires a username")
            }
            val pass = server.password
            val passwordMethod = AuthPassword(PasswordUtils.createOneOff(pass.toCharArray()))
            val interactiveMethod = AuthKeyboardInteractive(
                object : ChallengeResponseProvider {
                    override fun getSubmethods(): List<String> = emptyList()
                    override fun init(resource: Resource<*>?, name: String?, instruction: String?) = Unit
                    override fun getResponse(prompt: String?, echo: Boolean): CharArray = pass.toCharArray()
                    override fun shouldRetry(): Boolean = false
                },
            )
            ssh.auth(user, listOf(passwordMethod, interactiveMethod))
            return ssh
        } catch (e: IOException) {
            closeQuietly(ssh)
            throw e
        }
    }

    private fun resolveIsDirectory(client: SFTPClient, fullPath: String, type: FileMode.Type?): Boolean {
        if (type == FileMode.Type.DIRECTORY) return true
        if (type != FileMode.Type.SYMLINK) return false
        return runCatching { client.stat(fullPath).type == FileMode.Type.DIRECTORY }.getOrDefault(false)
    }

    internal fun buildRemotePath(basePath: String, relativePath: String, isDir: Boolean): String {
        val isAbsolute = basePath.trim().startsWith("/")
        val joined = NetworkModels.joinRelativePath(basePath, relativePath)
        return when {
            isAbsolute -> if (joined.isEmpty()) "/" else "/$joined"
            joined.isEmpty() -> if (isDir) "." else ""
            else -> joined
        }
    }

    private fun closeQuietly(ssh: SSHClient?) {
        runCatching { ssh?.disconnect() }
        runCatching { ssh?.close() }
    }

    private class SftpStreamHandle(
        private val server: NetworkServer,
        private val relativePath: String,
    ) : RandomAccessStreamHandle {
        private val lock = Any()
        private var closed = false
        private val remoteFilePath = buildRemotePath(server.basePath, relativePath, isDir = false)
        private var ssh: SSHClient? = null
        private var sftp: SFTPClient? = null
        private var remoteFile: RemoteFile? = null
        private var readAheadStream: RemoteFile.ReadAheadRemoteFileInputStream? = null
        private var readAheadOffset: Long = -1L
        private var cachedLength: Long = -1L

        override fun fileLength(): Long = synchronized(lock) {
            if (closed) throw IOException("SFTP stream handle closed")
            if (cachedLength >= 0L) return cachedLength
            val file = ensureOpenLocked()
            val len = file.length()
            if (len < 0L) throw IOException("Could not determine SFTP file length")
            cachedLength = len
            len
        }

        override fun readAt(offset: Long, buffer: ByteArray, maxBytes: Int): Int = synchronized(lock) {
            if (closed) throw IOException("SFTP stream handle closed")
            if (maxBytes <= 0) return 0
            try {
                readSequentialLocked(offset, buffer, maxBytes)
            } catch (e: IOException) {
                if (closed) throw e
                closeInternalLocked()
                readSequentialLocked(offset, buffer, maxBytes)
            }
        }

        private fun readSequentialLocked(offset: Long, buffer: ByteArray, maxBytes: Int): Int {
            val file = ensureOpenLocked()
            val stream = if (readAheadStream != null && readAheadOffset == offset) {
                readAheadStream!!
            } else {
                resetReadAheadLocked()
                file.ReadAheadRemoteFileInputStream(SFTP_READAHEAD_MAX_UNCONFIRMED, offset).also {
                    readAheadStream = it
                    readAheadOffset = offset
                }
            }
            val read = stream.read(buffer, 0, maxBytes)
            if (read > 0) {
                readAheadOffset += read
            } else {
                resetReadAheadLocked()
            }
            return read
        }

        private fun resetReadAheadLocked() {
            runCatching { readAheadStream?.close() }
            readAheadStream = null
            readAheadOffset = -1L
        }

        private fun ensureOpenLocked(): RemoteFile {
            if (closed) throw IOException("SFTP stream handle closed")
            val existing = remoteFile
            if (existing != null && ssh?.isConnected == true) return existing
            closeInternalLocked()
            val openedSsh = connectAndAuthenticate(server, NetworkStreamProxy.configuredStreamTimeoutMsOrNull())
            var openedSftp: SFTPClient? = null
            try {
                openedSftp = openedSsh.newSFTPClient()
                val openedFile = openedSftp.open(remoteFilePath, EnumSet.of(OpenMode.READ))
                ssh = openedSsh
                sftp = openedSftp
                remoteFile = openedFile
                return openedFile
            } catch (e: IOException) {
                runCatching { openedSftp?.close() }
                closeQuietly(openedSsh)
                throw e
            }
        }

        private fun closeInternalLocked() {
            resetReadAheadLocked()
            runCatching { remoteFile?.close() }
            runCatching { sftp?.close() }
            closeQuietly(ssh)
            remoteFile = null
            sftp = null
            ssh = null
        }

        override fun close() = synchronized(lock) {
            closed = true
            closeInternalLocked()
        }
    }
}
