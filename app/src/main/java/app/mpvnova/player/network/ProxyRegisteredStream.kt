package app.mpvnova.player.network

import android.util.Log
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val STREAM_HANDLE_TAG = "ProxyRegisteredStream"

internal class ProxyRegisteredStream(
    val server: NetworkServer,
    val relativePath: String,
    val fileName: String,
    @Volatile var sidecarSubUrls: List<String> = emptyList(),
    @Volatile var cachedHeaderPrefix: ByteArray? = null,
) {
    private val handleLock = Any()
    private var streamHandle: RandomAccessStreamHandle? = null
    private var httpSession: HttpAcceleratedStreamSession? = null
    private var exclusiveBorrowed = false
    private val activeReaders = AtomicInteger(0)
    private val lastAccessAtMs = AtomicLong(System.currentTimeMillis())
    val requiresDigestFallback = AtomicBoolean(false)

    fun recordHeaderPrefixIfLonger(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(handleLock) {
            val currentSize = cachedHeaderPrefix?.size ?: 0
            if (bytes.size > currentSize) {
                cachedHeaderPrefix = bytes
            }
        }
    }

    fun touch() {
        lastAccessAtMs.set(System.currentTimeMillis())
    }

    fun beginRead() {
        activeReaders.incrementAndGet()
        touch()
    }

    fun endRead() {
        touch()
        activeReaders.decrementAndGet()
    }

    fun activeReaderCount(): Int = activeReaders.get()

    fun isIdleFor(nowMs: Long, minIdleMs: Long): Boolean =
        activeReaders.get() <= 0 && (nowMs - lastAccessAtMs.get()) >= minIdleMs

    fun acquireStreamHandle(): AcquiredStreamHandle = synchronized(handleLock) {
        touch()
        if (server.protocol == NetworkProtocol.FTP) {
            if (!exclusiveBorrowed) {
                exclusiveBorrowed = true
                val shared = streamHandle ?: openHandleForServer().also { streamHandle = it }
                return AcquiredStreamHandle(shared, dedicated = false)
            }
            return AcquiredStreamHandle(openHandleForServer(), dedicated = true)
        }
        val shared = streamHandle ?: openHandleForServer().also { streamHandle = it }
        AcquiredStreamHandle(shared, dedicated = false)
    }

    fun releaseStreamHandle(acquired: AcquiredStreamHandle) {
        if (acquired.dedicated) {
            try {
                acquired.handle.close()
            } catch (error: IOException) {
                Log.v(STREAM_HANDLE_TAG, "Error closing dedicated stream handle: ${error.message}")
            }
            return
        }
        if (server.protocol == NetworkProtocol.FTP) {
            synchronized(handleLock) {
                exclusiveBorrowed = false
            }
        }
    }

    fun getOrCreateHttpSession(
        factory: () -> HttpAcceleratedStreamSession,
    ): HttpAcceleratedStreamSession = synchronized(handleLock) {
        touch()
        httpSession ?: factory().also { httpSession = it }
    }

    fun closeHttpSessionIfIdle() {
        val existing = synchronized(handleLock) {
            if (activeReaders.get() > 0) return
            val prev = httpSession
            httpSession = null
            prev
        }
        existing?.close()
    }

    fun closeHttpSession() {
        val existing = synchronized(handleLock) {
            val prev = httpSession
            httpSession = null
            prev
        }
        existing?.close()
    }

    fun closeHandleIfIdle(nowMs: Long, minIdleMs: Long) {
        val sessionToClose = synchronized(handleLock) {
            if (!isIdleFor(nowMs, minIdleMs)) return
            if (streamHandle != null) {
                streamHandle?.close()
                streamHandle = null
            }
            val prev = httpSession
            httpSession = null
            prev
        }
        sessionToClose?.close()
    }

    fun closeHandle() {
        val sessionToClose = synchronized(handleLock) {
            streamHandle?.close()
            streamHandle = null
            val prev = httpSession
            httpSession = null
            prev
        }
        sessionToClose?.close()
    }

    private fun openHandleForServer(): RandomAccessStreamHandle = when (server.protocol) {
        NetworkProtocol.SMB -> SmbClientManager.openStreamHandle(server, relativePath)
        NetworkProtocol.FTP -> FtpClientManager.openStreamHandle(server, relativePath)
        NetworkProtocol.SFTP -> SftpClientManager.openStreamHandle(server, relativePath)
        NetworkProtocol.NFS -> NfsClientManager.openStreamHandle(server, relativePath)
        NetworkProtocol.WEBDAV,
        NetworkProtocol.HTTP,
        NetworkProtocol.DLNA,
        NetworkProtocol.JELLYFIN,
        NetworkProtocol.S3,
        -> throw IOException("Unsupported random-access protocol ${server.protocol}")
    }
}

internal data class AcquiredStreamHandle(
    val handle: RandomAccessStreamHandle,
    val dedicated: Boolean,
)
