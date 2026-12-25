package app.mpvnova.player.network

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

private const val SMB_CHUNK_BYTES = 512 * 1024
private const val HTTP_CHUNK_BYTES = 256 * 1024
private const val MIN_PROXY_BUFFER_BYTES = 4 * 1024
private const val BUFFER_POOL_LIMIT = 4
internal const val HEADER_SNIFF_LIMIT_BYTES = 256 * 1024
private const val PROXY_HTTP_OK = 200
private const val PROXY_HTTP_BAD_REQUEST = 400

internal object ProxyTransferBuffers {
    private val lock = Any()
    private val smbPool = ArrayDeque<ByteArray>(BUFFER_POOL_LIMIT)
    private val httpPool = ArrayDeque<ByteArray>(BUFFER_POOL_LIMIT)

    fun borrowSmb(contentLength: Long): Pair<ByteArray, Boolean> =
        borrow(SMB_CHUNK_BYTES, smbPool, contentLength)

    fun returnSmb(buffer: ByteArray) = release(buffer, smbPool)

    fun borrowHttp(contentLength: Long): Pair<ByteArray, Boolean> =
        borrow(HTTP_CHUNK_BYTES, httpPool, contentLength)

    fun returnHttp(buffer: ByteArray) = release(buffer, httpPool)

    fun createPrefixCollector(existingBytes: Int, fromZero: Boolean, contentLength: Long): ByteArrayOutputStream? {
        if (!fromZero || existingBytes >= HEADER_SNIFF_LIMIT_BYTES) return null
        val initialCap = if (contentLength > 0L) {
            contentLength.coerceAtMost(HEADER_SNIFF_LIMIT_BYTES.toLong()).toInt()
        } else {
            MIN_PROXY_BUFFER_BYTES
        }
        return ByteArrayOutputStream(initialCap)
    }

    fun appendPrefix(
        prefixOut: ByteArrayOutputStream?,
        buf: ByteArray,
        read: Int,
        onComplete: (ByteArray) -> Unit,
    ): Boolean {
        if (prefixOut == null || prefixOut.size() >= HEADER_SNIFF_LIMIT_BYTES) return false
        val captureLen = read.coerceAtMost(HEADER_SNIFF_LIMIT_BYTES - prefixOut.size())
        prefixOut.write(buf, 0, captureLen)
        if (prefixOut.size() >= HEADER_SNIFF_LIMIT_BYTES) {
            onComplete(prefixOut.toByteArray())
            return true
        }
        return false
    }

    fun flushPrefix(prefixOut: ByteArrayOutputStream?, alreadyCompleted: Boolean, onComplete: (ByteArray) -> Unit) {
        if (!alreadyCompleted && prefixOut != null && prefixOut.size() > 0) {
            onComplete(prefixOut.toByteArray())
        }
    }

    fun isStartOfFileRange(rangeHeader: String?): Boolean {
        val trimmed = rangeHeader?.trim()?.lowercase(Locale.US) ?: return true
        return trimmed.startsWith("bytes=0-")
    }

    @Suppress("LongParameterList")
    fun streamRandomAccessBody(
        handle: RandomAccessStreamHandle,
        startOffset: Long,
        contentLength: Long,
        existingPrefixBytes: Int,
        output: OutputStream,
        onPrefixComplete: (ByteArray) -> Unit,
    ) {
        val (buffer, pooled) = borrowSmb(contentLength)
        val prefixOut = createPrefixCollector(existingPrefixBytes, startOffset == 0L, contentLength)
        var prefixCompleted = false
        try {
            var offset = startOffset
            var remaining = contentLength
            while (remaining > 0L) {
                val toRead = remaining.coerceAtMost(buffer.size.toLong()).toInt()
                val read = handle.readAt(offset, buffer, toRead)
                if (read <= 0) break
                if (appendPrefix(prefixOut, buffer, read, onPrefixComplete)) {
                    prefixCompleted = true
                }
                output.write(buffer, 0, read)
                offset += read
                remaining -= read
            }
            output.flush()
        } finally {
            flushPrefix(prefixOut, prefixCompleted, onPrefixComplete)
            if (pooled) returnSmb(buffer)
        }
    }

    @Suppress("LongParameterList")
    fun streamHttpBody(
        conn: java.net.HttpURLConnection,
        statusCode: Int,
        isGzip: Boolean,
        contentLength: Long,
        existingPrefixBytes: Int,
        capturePrefix: Boolean,
        output: OutputStream,
        onPrefixComplete: (ByteArray) -> Unit,
    ) {
        val isSuccess = statusCode in PROXY_HTTP_OK until PROXY_HTTP_BAD_REQUEST
        val rawStream = (if (isSuccess) conn.inputStream else conn.errorStream) ?: return
        val remoteStream = if (isGzip && isSuccess) GZIPInputStream(rawStream) else rawStream
        val (buf, pooled) = borrowHttp(contentLength)
        val prefixOut = if (isSuccess && capturePrefix) {
            createPrefixCollector(existingPrefixBytes, fromZero = true, contentLength = contentLength)
        } else {
            null
        }
        var prefixCompleted = false
        try {
            remoteStream.use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (appendPrefix(prefixOut, buf, read, onPrefixComplete)) {
                        prefixCompleted = true
                    }
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        } finally {
            flushPrefix(prefixOut, prefixCompleted, onPrefixComplete)
            if (pooled) returnHttp(buf)
        }
    }

    private fun borrow(
        defaultSize: Int,
        pool: ArrayDeque<ByteArray>,
        contentLength: Long,
    ): Pair<ByteArray, Boolean> {
        if (contentLength in 1L until defaultSize.toLong()) {
            return ByteArray(contentLength.toInt().coerceAtLeast(MIN_PROXY_BUFFER_BYTES)) to false
        }
        val reused = synchronized(lock) {
            if (pool.isEmpty()) null else pool.removeLast()
        }
        return (reused ?: ByteArray(defaultSize)) to true
    }

    private fun release(buffer: ByteArray, pool: ArrayDeque<ByteArray>) {
        synchronized(lock) {
            if (pool.size < BUFFER_POOL_LIMIT) {
                pool.addLast(buffer)
            }
        }
    }
}
