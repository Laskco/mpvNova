package app.mpvnova.player.network

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.apache.commons.net.util.TrustManagerUtils
import java.io.IOException
import java.io.InputStream
import java.time.Duration

private const val FTP_CONNECT_TIMEOUT_MS = 10_000
private const val FTP_SO_TIMEOUT_MS = 15_000
private const val FTP_DATA_TIMEOUT_SEC = 20L
private const val FTP_BUFFER_SIZE = 256 * 1024
private const val MAX_SKIP_FORWARD_BYTES = 256 * 1024L

internal object FtpClientManager {
    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val client = connectAndLogin(server)
        try {
            val remoteDir = buildRemotePath(server.basePath, relativePath, isDir = true)
            val files = listFilesWithFallback(client, remoteDir)
            val baseRel = NetworkModels.normalizeRelativePath(relativePath)
            val entries = ArrayList<NetworkEntry>(files.size)
            files.forEach { file ->
                val name = file?.name?.trim().orEmpty()
                if (file != null && name.isNotEmpty() && name != "." && name != "..") {
                    val childPath = NetworkModels.joinRelativePath(baseRel, name)
                    val isDir = file.isDirectory || (file.isSymbolicLink && isSymlinkDir(client, remoteDir, name))
                    entries.add(
                        NetworkEntry(
                            name = name,
                            path = childPath,
                            isDirectory = isDir,
                            sizeBytes = if (isDir) -1L else file.size.coerceAtLeast(0L),
                            modifiedAtMs = file.timestamp?.timeInMillis ?: 0L,
                        ),
                    )
                }
            }
            return entries
        } finally {
            disconnectQuietly(client)
        }
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val startMs = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        return NetworkTestResult(true, "Connected (${entries.size} items, ${elapsed}ms)")
    }

    fun openStreamHandle(server: NetworkServer, relativePath: String): RandomAccessStreamHandle =
        FtpStreamHandle(server, relativePath)

    private fun connectAndLogin(server: NetworkServer, timeoutMs: Int? = null): FTPClient {
        val client = if (server.useHttps) {
            FTPSClient("TLS", false).apply {
                trustManager = TrustManagerUtils.getDefaultTrustManager(null)
                isEndpointCheckingEnabled = true
            }
        } else {
            FTPClient()
        }
        client.connectTimeout = timeoutMs ?: FTP_CONNECT_TIMEOUT_MS
        client.defaultTimeout = timeoutMs ?: FTP_SO_TIMEOUT_MS
        client.controlEncoding = "UTF-8"
        client.bufferSize = FTP_BUFFER_SIZE
        var connected = false
        try {
            client.connect(server.host.trim(), server.effectivePort())
            connected = true
            client.soTimeout = timeoutMs ?: FTP_SO_TIMEOUT_MS
            client.setDataTimeout(
                if (timeoutMs != null) {
                    Duration.ofMillis(timeoutMs.toLong())
                } else {
                    Duration.ofSeconds(FTP_DATA_TIMEOUT_SEC)
                },
            )
            authenticateFtp(client, server)
            return client
        } catch (e: IOException) {
            if (connected) disconnectQuietly(client)
            throw e
        }
    }

    private fun authenticateFtp(client: FTPClient, server: NetworkServer) {
        if (!FTPReply.isPositiveCompletion(client.replyCode)) {
            throw IOException("FTP server refused connection (${client.replyCode})")
        }
        val user = if (server.guest || server.username.isBlank()) "anonymous" else server.username
        val pass = if (server.guest || server.username.isBlank()) "anonymous@mpvnova" else server.password
        if (!client.login(user, pass)) {
            throw IOException("FTP login failed (${client.replyString?.trim().orEmpty()})")
        }
        if (client is FTPSClient) {
            client.execPBSZ(0)
            client.execPROT("P")
        }
        client.enterLocalPassiveMode()
        client.setFileType(FTP.BINARY_FILE_TYPE)
    }

    private fun listFilesWithFallback(client: FTPClient, remoteDir: String): Array<out FTPFile?> {
        val mlsd = runCatching {
            if (client.hasFeature("MLSD")) client.mlistDir(remoteDir) else null
        }.getOrNull()
        if (mlsd != null && mlsd.isNotEmpty()) return mlsd
        return client.listFiles(remoteDir) ?: emptyArray()
    }

    private fun isSymlinkDir(client: FTPClient, remoteDir: String, name: String): Boolean {
        val target = if (remoteDir == "/") "/$name" else "$remoteDir/$name"
        return runCatching {
            val prev = client.printWorkingDirectory()
            val changed = client.changeWorkingDirectory(target)
            if (changed && prev != null) client.changeWorkingDirectory(prev)
            changed
        }.getOrDefault(false)
    }

    private fun buildRemotePath(basePath: String, relativePath: String, isDir: Boolean): String {
        val joined = NetworkModels.joinRelativePath(basePath, relativePath)
        return when {
            joined.isEmpty() -> if (isDir) "/" else ""
            else -> "/$joined"
        }
    }

    private fun disconnectQuietly(client: FTPClient?) {
        if (client == null) return
        runCatching { if (client.isConnected) client.logout() }
        runCatching { if (client.isConnected) client.disconnect() }
    }

    private class FtpStreamHandle(
        private val server: NetworkServer,
        private val relativePath: String,
    ) : RandomAccessStreamHandle {
        private val lock = Any()
        private var closed = false
        private val remoteFilePath = buildRemotePath(server.basePath, relativePath, isDir = false)
        private var client: FTPClient? = null
        private var activeStream: InputStream? = null
        private var streamOffset: Long = -1L
        private var cachedLength: Long = -1L

        override fun fileLength(): Long = synchronized(lock) {
            if (closed) throw IOException("FTP stream handle closed")
            if (cachedLength >= 0L) return cachedLength
            val c = ensureConnectedLocked()
            val sizeStr = runCatching { c.getSize(remoteFilePath) }.getOrNull()
            val parsed = sizeStr?.trim()?.toLongOrNull()
            if (parsed != null && parsed >= 0L) {
                cachedLength = parsed
                return parsed
            }
            val listed = runCatching { c.listFiles(remoteFilePath)?.firstOrNull()?.size }.getOrNull()
            if (listed != null && listed >= 0L) {
                cachedLength = listed
                return listed
            }
            throw IOException("Could not determine FTP file size for $remoteFilePath")
        }

        override fun readAt(offset: Long, buffer: ByteArray, maxBytes: Int): Int = synchronized(lock) {
            if (closed) throw IOException("FTP stream handle closed")
            if (maxBytes <= 0) return 0
            try {
                readAtInternalLocked(offset, buffer, maxBytes)
            } catch (e: IOException) {
                if (closed) throw e
                resetConnectionLocked()
                readAtInternalLocked(offset, buffer, maxBytes)
            }
        }

        private fun readAtInternalLocked(offset: Long, buffer: ByteArray, maxBytes: Int): Int {
            val stream = ensureStreamAtOffsetLocked(offset)
            val read = stream.read(buffer, 0, maxBytes)
            if (read > 0) {
                streamOffset += read
                return read
            }
            closeActiveStreamLocked(completeCommand = true)
            return -1
        }

        private fun ensureStreamAtOffsetLocked(targetOffset: Long): InputStream {
            val current = activeStream
            if (current != null && streamOffset >= 0L) {
                if (targetOffset == streamOffset) return current
                val forwardDelta = targetOffset - streamOffset
                if (forwardDelta in 1L..MAX_SKIP_FORWARD_BYTES) {
                    var skippedTotal = 0L
                    while (skippedTotal < forwardDelta) {
                        val skipped = current.skip(forwardDelta - skippedTotal)
                        if (skipped <= 0L) break
                        skippedTotal += skipped
                    }
                    if (skippedTotal == forwardDelta) {
                        streamOffset = targetOffset
                        return current
                    }
                }
                // Seek backward or large jump: abort cleanly and reopen with REST offset.
                resetConnectionLocked()
            }
            val c = ensureConnectedLocked()
            c.restartOffset = targetOffset.coerceAtLeast(0L)
            val opened = c.retrieveFileStream(remoteFilePath)
                ?: throw IOException("FTP retrieve failed (${c.replyString?.trim().orEmpty()})")
            activeStream = opened
            streamOffset = targetOffset
            return opened
        }

        private fun ensureConnectedLocked(): FTPClient {
            if (closed) throw IOException("FTP stream handle closed")
            val existing = client
            if (existing != null && existing.isConnected) return existing
            return connectAndLogin(server, NetworkStreamProxy.configuredStreamTimeoutMsOrNull()).also { client = it }
        }

        private fun closeActiveStreamLocked(completeCommand: Boolean) {
            val stream = activeStream ?: return
            activeStream = null
            streamOffset = -1L
            runCatching { stream.close() }
            if (completeCommand) {
                val ok = runCatching { client?.completePendingCommand() == true }.getOrDefault(false)
                if (!ok) {
                    runCatching { client?.disconnect() }
                    client = null
                }
            }
        }

        private fun resetConnectionLocked() {
            closeActiveStreamLocked(completeCommand = false)
            runCatching { client?.disconnect() }
            client = null
        }

        override fun close() = synchronized(lock) {
            closed = true
            resetConnectionLocked()
        }
    }
}
