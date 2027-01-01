package app.mpvnova.player.network

import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale

internal const val ACCEL_EDGE_CACHE_BYTES = 256 * 1024
private const val MIN_PARALLEL_CHUNKS_REQUIRED = 2L
private const val MIN_CHUNK_MIB = 2
private const val MAX_CHUNK_MIB = 16
private const val MAX_CACHED_CHUNKS_CAP = 6
private const val PARALLEL_RAM_CAP_BYTES = 48L * 1024L * 1024L
private const val PARALLEL_RAM_BUDGET_DIVISOR = 3L
private const val MIB_BYTES = 1024L * 1024L
internal const val ACCEL_HTTP_OK = 200
internal const val ACCEL_HTTP_PARTIAL = 206
internal const val ACCEL_HTTP_UNAUTHORIZED = 401
internal const val ACCEL_HTTP_RANGE_NOT_SATISFIABLE = 416
internal const val ACCEL_HTTP_BAD_GATEWAY = 502

internal data class HttpAcceleratorRuntimeConfig(
    val enabled: Boolean = true,
    val parallelConnections: Int = 1,
    val chunkSizeMiB: Int = 4,
    val maxRamBudgetMiB: Int = 128,
) {
    val chunkSizeBytes: Long
        get() = chunkSizeMiB.coerceIn(MIN_CHUNK_MIB, MAX_CHUNK_MIB).toLong() * MIB_BYTES

    val maxCachedChunks: Int
        get() {
            val budgetBytes = minOf(
                PARALLEL_RAM_CAP_BYTES,
                (maxRamBudgetMiB.toLong() * MIB_BYTES) / PARALLEL_RAM_BUDGET_DIVISOR,
            ).coerceAtLeast(chunkSizeBytes * MIN_PARALLEL_CHUNKS_REQUIRED)
            val byMemory = (budgetBytes / chunkSizeBytes).toInt().coerceAtLeast(MIN_CHUNK_MIB)
            val wanted = (parallelConnections + 2).coerceIn(MIN_CHUNK_MIB, MAX_CACHED_CHUNKS_CAP)
            return minOf(byMemory, wanted)
        }
}

internal data class HttpByteRange(
    val start: Long,
    val end: Long,
    val isPartial: Boolean,
)

internal data class HttpEndpoint(
    val url: String,
    val headers: Map<String, String>,
)

internal class TailCache(
    val startOffset: Long,
    val bytes: ByteArray,
) {
    val endExclusive: Long get() = startOffset + bytes.size.toLong()
}

internal class EdgeCaptureState(
    private val headerBuf: ByteArrayOutputStream?,
    private val tailBuf: ByteArrayOutputStream?,
    private val startOffset: Long,
    private val totalLen: Long,
) {
    private var headerFlushed = false

    fun appendHeaderAt(
        offset: Long,
        data: ByteArray,
        dataOffset: Int,
        len: Int,
        onHeader: (ByteArray) -> Unit,
    ) {
        val buf = headerBuf ?: return
        if (headerFlushed || offset != buf.size().toLong() || buf.size() >= ACCEL_EDGE_CACHE_BYTES) return
        val take = minOf(len, ACCEL_EDGE_CACHE_BYTES - buf.size())
        buf.write(data, dataOffset, take)
        if (buf.size() >= ACCEL_EDGE_CACHE_BYTES) {
            headerFlushed = true
            onHeader(buf.toByteArray())
        }
    }

    fun append(buffer: ByteArray, read: Int, onHeader: (ByteArray) -> Unit) {
        if (headerBuf != null && headerBuf.size() < ACCEL_EDGE_CACHE_BYTES) {
            headerBuf.write(buffer, 0, minOf(read, ACCEL_EDGE_CACHE_BYTES - headerBuf.size()))
            if (!headerFlushed && headerBuf.size() >= ACCEL_EDGE_CACHE_BYTES) {
                headerFlushed = true
                onHeader(headerBuf.toByteArray())
            }
        }
        if (tailBuf != null && tailBuf.size() < ACCEL_EDGE_CACHE_BYTES) {
            tailBuf.write(buffer, 0, minOf(read, ACCEL_EDGE_CACHE_BYTES - tailBuf.size()))
        }
    }

    fun finish(onHeader: (ByteArray) -> Unit, onTail: (Long, ByteArray) -> Unit) {
        if (!headerFlushed && headerBuf != null && headerBuf.size() > 0) {
            onHeader(headerBuf.toByteArray())
        }
        if (tailBuf != null && tailBuf.size() > 0 && startOffset + tailBuf.size().toLong() == totalLen) {
            onTail(startOffset, tailBuf.toByteArray())
        }
    }
}

internal fun parseByteRangeForLength(rangeHeader: String?, totalLength: Long): HttpByteRange? {
    if (totalLength <= 0L) return null
    if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
        return HttpByteRange(0L, totalLength - 1L, isPartial = false)
    }
    val spec = rangeHeader.substringAfter('=').substringBefore(',').trim()
    val dash = spec.indexOf('-')
    if (dash < 0) return null
    val startStr = spec.substring(0, dash).trim()
    val endStr = spec.substring(dash + 1).trim()
    val bounds: Pair<Long, Long>? = if (startStr.isEmpty()) {
        endStr.toLongOrNull()?.takeIf { it > 0L }?.let { suffix ->
            (totalLength - suffix).coerceAtLeast(0L) to (totalLength - 1L)
        }
    } else {
        val start = startStr.toLongOrNull()
        val end = if (endStr.isEmpty()) totalLength - 1L else endStr.toLongOrNull()?.coerceAtMost(totalLength - 1L)
        if (start != null && end != null) start to end else null
    }
    return bounds?.takeIf { (s, e) -> s in 0L until totalLength && e >= s }
        ?.let { (s, e) -> HttpByteRange(s, e, isPartial = true) }
}

internal fun isGzipEncoding(response: Response): Boolean {
    val encoding = response.header("Content-Encoding")?.trim()?.lowercase(Locale.US).orEmpty()
    return encoding == "gzip" || encoding == "x-gzip"
}

internal fun isDigestChallenge(response: Response): Boolean =
    response.headers("WWW-Authenticate").any { it.trim().startsWith("Digest", ignoreCase = true) }

internal fun extractContentRangeStart(response: Response): Long? {
    val contentRange = response.header("Content-Range")?.trim() ?: return null
    if (!contentRange.startsWith("bytes ", ignoreCase = true)) return null
    val spec = contentRange.substringAfter(' ')
    val dash = spec.indexOf('-')
    if (dash <= 0) return null
    return spec.substring(0, dash).trim().toLongOrNull()?.takeIf { it >= 0L }
}

internal fun extractContentRangeTotal(response: Response): Long? {
    val contentRange = response.header("Content-Range")?.trim() ?: return null
    return contentRange.substringAfter('/', "").trim().toLongOrNull()?.takeIf { it > 0L }
}

internal fun extractResponseStartOffset(
    response: Response,
    rangeHeader: String?,
    totalLength: Long,
    statusCode: Int,
): Long {
    if (statusCode == ACCEL_HTTP_OK) return 0L
    extractContentRangeStart(response)?.let { return it }
    return parseByteRangeForLength(rangeHeader, totalLength)?.start ?: -1L
}

internal fun writeAccelResponseHeadersFromUpstream(
    response: Response,
    fileName: String,
    isGzip: Boolean,
    acceptsRanges: Boolean,
    output: OutputStream,
): Long {
    val reason = response.message.takeIf { it.isNotBlank() } ?: "OK"
    val mime = response.header("Content-Type")?.takeIf { it.isNotBlank() } ?: guessAccelMime(fileName)
    val contentLength = if (isGzip) {
        -1L
    } else {
        response.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
    }
    val contentRange = if (isGzip) null else response.header("Content-Range")
    val acceptRanges = response.header("Accept-Ranges")?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (acceptsRanges) "bytes" else null
    val text = buildAccelHeadersText(response.code, reason, mime, contentLength, contentRange, acceptRanges)
    output.write(text.toByteArray(Charsets.US_ASCII))
    output.flush()
    return contentLength
}

internal fun writeAccelKnownRangeHeaders(
    range: HttpByteRange,
    totalLen: Long,
    mime: String,
    acceptsRanges: Boolean,
    output: OutputStream,
) {
    val count = (range.end - range.start + 1L).coerceAtLeast(0L)
    val status = if (range.isPartial) ACCEL_HTTP_PARTIAL else ACCEL_HTTP_OK
    val reason = if (range.isPartial) "Partial Content" else "OK"
    val contentRange = if (range.isPartial) "bytes ${range.start}-${range.end}/$totalLen" else null
    val acceptHeader = if (acceptsRanges) "bytes" else null
    val text = buildAccelHeadersText(status, reason, mime, count, contentRange, acceptHeader)
    output.write(text.toByteArray(Charsets.US_ASCII))
    output.flush()
}

@Suppress("LongParameterList")
internal fun buildAccelHeadersText(
    statusCode: Int,
    reason: String,
    contentType: String,
    contentLength: Long,
    contentRange: String?,
    acceptRanges: String?,
): String = buildString {
    append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
    if (!acceptRanges.isNullOrBlank()) {
        append("Accept-Ranges: ").append(acceptRanges).append("\r\n")
    }
    append("Content-Type: ").append(contentType).append("\r\n")
    if (contentLength >= 0L) {
        append("Content-Length: ").append(contentLength).append("\r\n")
    }
    if (!contentRange.isNullOrBlank()) {
        append("Content-Range: ").append(contentRange).append("\r\n")
    }
    append("Connection: close\r\n\r\n")
}

internal fun writeAccelError(output: OutputStream, code: Int, reason: String) {
    val text = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    output.write(text.toByteArray(Charsets.US_ASCII))
    output.flush()
}

internal fun writeAccelRangeNotSatisfiable(output: OutputStream, totalLen: Long) {
    val text = "HTTP/1.1 $ACCEL_HTTP_RANGE_NOT_SATISFIABLE Range Not Satisfiable\r\n" +
        "Content-Range: bytes */$totalLen\r\n" +
        "Content-Length: 0\r\n" +
        "Connection: close\r\n\r\n"
    output.write(text.toByteArray(Charsets.US_ASCII))
    output.flush()
}

internal fun guessAccelMime(name: String): String =
    when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "mkv" -> "video/x-matroska"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "ts", "m2ts" -> "video/mp2t"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "m4a", "aac" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }
