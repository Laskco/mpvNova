package app.mpvnova.player.network

import android.util.Log
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import java.io.Closeable
import java.io.IOException
import java.util.EnumSet
import java.util.concurrent.TimeUnit

private const val SMB_TAG = "SmbClientManager"
private const val SMB_BUFFER_BYTES = 1024 * 1024
private const val SMB_TIMEOUT_SECONDS = 15L
private const val SMB_SO_TIMEOUT_SECONDS = 30L
private const val MILLIS_PER_SECOND_LONG = 1_000L

internal object SmbClientManager {
    private val clientLock = Any()
    private var sharedClient: SMBClient? = null
    private var streamingClient: SMBClient? = null
    private var streamingClientTimeoutSec: Long = -1L

    private fun buildSmbClient(timeoutSeconds: Long, soTimeoutSeconds: Long): SMBClient = SMBClient(
        SmbConfig.builder()
            .withSecurityProvider(BCSecurityProvider())
            .withReadBufferSize(SMB_BUFFER_BYTES)
            .withTransactBufferSize(SMB_BUFFER_BYTES)
            .withWriteBufferSize(SMB_BUFFER_BYTES)
            .withDfsEnabled(true)
            .withTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .withSoTimeout(soTimeoutSeconds, TimeUnit.SECONDS)
            .build(),
    )

    private fun smbClient(): SMBClient = synchronized(clientLock) {
        sharedClient ?: buildSmbClient(SMB_TIMEOUT_SECONDS, SMB_SO_TIMEOUT_SECONDS).also { sharedClient = it }
    }

    private fun smbClientForStream(): SMBClient {
        val customMs = NetworkStreamProxy.configuredStreamTimeoutMsOrNull()
            ?: return smbClient()
        val timeoutSec = (customMs / MILLIS_PER_SECOND_LONG).coerceAtLeast(1L)
        return synchronized(clientLock) {
            if (streamingClient != null && streamingClientTimeoutSec == timeoutSec) {
                streamingClient!!
            } else {
                buildSmbClient(timeoutSec, timeoutSec).also {
                    streamingClient = it
                    streamingClientTimeoutSec = timeoutSec
                }
            }
        }
    }

    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val cleanPath = NetworkModels.normalizeRelativePath(relativePath)
        if (server.share.isBlank() && cleanPath.isEmpty()) {
            return listServerShares(server)
        }
        val resolved = resolveShareAndInnerPath(server, cleanPath)
        return withDiskShare(server, resolved.shareName) { diskShare ->
            val smbDir = toSmbPath(resolved.innerPath)
            val entries = ArrayList<NetworkEntry>()
            diskShare.list(smbDir).forEach { info ->
                val name = info.fileName
                if (name == "." || name == "..") return@forEach
                val isDir = EnumWithValue.EnumUtils.isSet(
                    info.fileAttributes,
                    FileAttributes.FILE_ATTRIBUTE_DIRECTORY,
                )
                val entryPath = NetworkModels.joinRelativePath(cleanPath, name)
                val modifiedMs = runCatching { info.lastWriteTime.toEpochMillis() }
                    .getOrDefault(0L)
                    .coerceAtLeast(0L)
                entries.add(
                    NetworkEntry(
                        name = name,
                        path = entryPath,
                        isDirectory = isDir,
                        sizeBytes = if (isDir) -1L else info.endOfFile,
                        modifiedAtMs = modifiedMs,
                    ),
                )
            }
            entries
        }
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val started = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsedMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val unit = if (server.share.isBlank()) "shares" else "items"
        return NetworkTestResult(
            success = true,
            message = "Connected (${entries.size} $unit, ${elapsedMs}ms)",
        )
    }

    fun openStreamHandle(server: NetworkServer, relativePath: String): SmbStreamHandle {
        val resolved = resolveShareAndInnerPath(server, NetworkModels.normalizeRelativePath(relativePath))
        return SmbStreamHandle(server, resolved.shareName, toSmbPath(resolved.innerPath))
    }

    private fun listServerShares(server: NetworkServer): List<NetworkEntry> {
        val conn = connect(server)
        try {
            val session = authenticate(conn, server)
            try {
                val shares = SmbShareEnumerator.listDiskShares(session, server.host)
                return shares.map { shareName ->
                    NetworkEntry(
                        name = shareName,
                        path = shareName,
                        isDirectory = true,
                        isShareRoot = true,
                    )
                }
            } finally {
                closeQuietly(session)
            }
        } catch (e: SMBApiException) {
            throw IOException(
                "Could not list shares automatically (${e.status}). Enter a share name or credentials.",
                e,
            )
        } catch (e: SMBRuntimeException) {
            throw IOException("SMB connection error: ${e.message ?: "unknown"}", e)
        } finally {
            closeQuietly(conn)
        }
    }

    private fun <T> withDiskShare(
        server: NetworkServer,
        shareName: String,
        block: (DiskShare) -> T,
    ): T {
        val conn = connect(server)
        try {
            val session = authenticate(conn, server)
            try {
                val share = connectDiskShare(session, shareName)
                try {
                    return block(share)
                } finally {
                    closeQuietly(share)
                }
            } finally {
                closeQuietly(session)
            }
        } catch (e: SMBApiException) {
            throw IOException("SMB error (${e.status}): ${e.message ?: shareName}", e)
        } catch (e: SMBRuntimeException) {
            throw IOException("SMB error: ${e.message ?: shareName}", e)
        } finally {
            closeQuietly(conn)
        }
    }

    internal fun connectDiskShare(session: Session, shareName: String): DiskShare =
        session.connectShare(shareName) as? DiskShare
            ?: throw IOException("SMB share '$shareName' is not a file share")

    internal fun connect(server: NetworkServer, client: SMBClient = smbClient()): Connection =
        client.connect(server.host, server.effectivePort())

    internal fun authenticate(connection: Connection, server: NetworkServer): Session {
        if (!server.guest && server.username.isNotBlank()) {
            val auth = AuthenticationContext(
                server.username,
                server.password.toCharArray(),
                server.domain.trim(),
            )
            return connection.authenticate(auth)
        }
        return try {
            connection.authenticate(AuthenticationContext.guest())
        } catch (guestError: SMBApiException) {
            Log.d(SMB_TAG, "SMB guest auth failed (${guestError.status}); retrying anonymous")
            if (!connection.isConnected) throw IOException("SMB connection closed after guest auth", guestError)
            connection.authenticate(AuthenticationContext.anonymous())
        } catch (guestError: SMBRuntimeException) {
            Log.d(SMB_TAG, "SMB guest auth runtime error; retrying anonymous")
            if (!connection.isConnected) throw IOException("SMB connection closed after guest auth", guestError)
            connection.authenticate(AuthenticationContext.anonymous())
        }
    }

    private data class ResolvedSmbPath(
        val shareName: String,
        val innerPath: String,
    )

    private fun resolveShareAndInnerPath(server: NetworkServer, cleanRelativePath: String): ResolvedSmbPath {
        val configuredShare = server.share.trim().trim('/', '\\')
        if (configuredShare.isNotEmpty()) {
            val combined = NetworkModels.joinRelativePath(server.basePath, cleanRelativePath)
            return ResolvedSmbPath(configuredShare, combined)
        }
        val slash = cleanRelativePath.indexOf('/')
        if (slash < 0) {
            if (cleanRelativePath.isEmpty()) throw IOException("SMB share name is required")
            return ResolvedSmbPath(cleanRelativePath, NetworkModels.normalizeRelativePath(server.basePath))
        }
        val shareName = cleanRelativePath.substring(0, slash)
        val inner = cleanRelativePath.substring(slash + 1)
        return ResolvedSmbPath(shareName, NetworkModels.joinRelativePath(server.basePath, inner))
    }

    private fun toSmbPath(normalizedSlashPath: String): String =
        normalizedSlashPath.replace('/', '\\')

    private fun closeQuietly(resource: AutoCloseable?) {
        if (resource == null) return
        try {
            resource.close()
        } catch (e: IOException) {
            Log.d(SMB_TAG, "Error closing SMB resource", e)
        } catch (e: SMBRuntimeException) {
            Log.d(SMB_TAG, "Runtime error closing SMB resource", e)
        } catch (e: IllegalStateException) {
            Log.d(SMB_TAG, "State error closing SMB resource", e)
        }
    }

    internal class SmbStreamHandle(
        private val server: NetworkServer,
        private val shareName: String,
        private val smbFilePath: String,
    ) : RandomAccessStreamHandle {
        private val ioLock = Any()
        private var closed = false
        private var connection: Connection? = null
        private var session: Session? = null
        private var diskShare: DiskShare? = null
        private var smbFile: SmbFile? = null
        private var cachedLength: Long = -1L

        override fun fileLength(): Long = synchronized(ioLock) {
            ensureOpenLocked()
            cachedLength
        }

        override fun readAt(offset: Long, buffer: ByteArray, maxBytes: Int): Int = synchronized(ioLock) {
            if (closed) throw IOException("SMB stream handle is closed")
            try {
                readInternalLocked(offset, buffer, maxBytes)
            } catch (e: IOException) {
                if (closed) throw e
                Log.w(SMB_TAG, "SMB read error; reconnecting (${e.javaClass.simpleName})")
                resetLocked()
                readInternalLocked(offset, buffer, maxBytes)
            }
        }

        override fun close() = synchronized(ioLock) {
            closed = true
            resetLocked()
        }

        private fun readInternalLocked(fileOffset: Long, dest: ByteArray, length: Int): Int {
            ensureOpenLocked()
            val file = smbFile ?: throw IOException("SMB file handle is closed")
            return try {
                file.read(dest, fileOffset, 0, length)
            } catch (e: SMBRuntimeException) {
                throw wrapSmbException("SMB read failed", e)
            }
        }

        private fun ensureOpenLocked() {
            if (closed) throw IOException("SMB stream handle is closed")
            if (smbFile != null && connection?.isConnected == true) return
            resetLocked()
            val conn = connect(server, smbClientForStream())
            var sess: Session? = null
            var share: DiskShare? = null
            var file: SmbFile? = null
            var opened = false
            try {
                sess = authenticate(conn, server)
                share = connectDiskShare(sess, shareName)
                file = share.openFile(
                    smbFilePath,
                    EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
                )
                cachedLength = file.fileInformation.standardInformation.endOfFile
                connection = conn
                session = sess
                diskShare = share
                smbFile = file
                opened = true
            } catch (e: SMBRuntimeException) {
                throw wrapSmbException("SMB open failed", e)
            } finally {
                if (!opened) {
                    closeQuietly(file)
                    closeQuietly(share)
                    closeQuietly(sess)
                    closeQuietly(conn)
                }
            }
        }

        private fun wrapSmbException(prefix: String, e: SMBRuntimeException): IOException {
            val detail = if (e is SMBApiException) " (${e.status})" else ": ${e.message}"
            return IOException("$prefix$detail", e)
        }

        private fun resetLocked() {
            closeQuietly(smbFile)
            closeQuietly(diskShare)
            closeQuietly(session)
            closeQuietly(connection)
            smbFile = null
            diskShare = null
            session = null
            connection = null
        }
    }
}
