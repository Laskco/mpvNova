package app.mpvnova.player.autosync

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal interface ByteRangeSource : Closeable {
    val totalLength: Long?
    fun readRange(start: Long, length: Int): ByteArray?
    fun isCancelled(): Boolean
}

internal class LocalFileRangeSource(
    file: File,
    private val cancelled: AtomicBoolean,
) : ByteRangeSource {
    private val raf = RandomAccessFile(file, "r")
    override val totalLength: Long = raf.length()

    override fun isCancelled(): Boolean = cancelled.get()

    override fun readRange(start: Long, length: Int): ByteArray? {
        if (cancelled.get() || start < 0L || length <= 0 || start >= totalLength) return null
        val toRead = minOf(length.toLong(), totalLength - start).toInt()
        if (toRead <= 0) return null
        val buffer = ByteArray(toRead)
        raf.seek(start)
        var offset = 0
        while (offset < toRead) {
            if (cancelled.get()) return null
            val read = raf.read(buffer, offset, toRead - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == toRead) buffer else buffer.copyOf(offset)
    }

    override fun close() {
        try {
            raf.close()
        } catch (_: IOException) {
            // Best-effort close on read-only handle.
        }
    }
}

internal class HttpRangeSource(
    private val initialUrl: String,
    private val headers: Map<String, String>,
    private val cancelled: AtomicBoolean,
    private val deadlineMs: Long = monotonicNowMs() + HTTP_DEADLINE_MS,
) : ByteRangeSource {
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)
    private val initialOrigin: UrlOrigin? = parseUrlOrigin(initialUrl)
    private var resolvedUrl: String = initialUrl
    private var knownTotalLength: Long? = null
    private var bytesReadTotal: Long = 0L
    private var requestCount: Int = 0

    override val totalLength: Long? get() = knownTotalLength

    override fun isCancelled(): Boolean = cancelled.get() || monotonicNowMs() >= deadlineMs

    override fun readRange(start: Long, length: Int): ByteArray? {
        if (isCancelled() || start < 0L || length <= 0) return null
        if (requestCount >= MAX_HTTP_REQUESTS || bytesReadTotal >= MAX_HTTP_BYTES) return null
        val end = knownTotalLength?.let { minOf(start + length - 1L, it - 1L) } ?: (start + length - 1L)
        if (end < start) return null
        requestCount++
        val conn = openRangeConnection(start, end) ?: return null
        return readResponseBody(conn, (end - start + 1L).toInt())
    }

    private fun openRangeConnection(start: Long, end: Long): HttpURLConnection? {
        var currentUrl: String? = resolvedUrl
        var result: HttpURLConnection? = null
        var hops = 0
        while (currentUrl != null && hops <= MAX_REDIRECTS && result == null && !isCancelled()) {
            val step = attemptRangeHop(currentUrl, start, end)
            result = step.connection
            currentUrl = step.redirectUrl
            if (currentUrl != null) resolvedUrl = currentUrl
            hops++
        }
        return result
    }

    private fun attemptRangeHop(currentUrl: String, start: Long, end: Long): RangeHopResult {
        val conn = openSafeHttpConnection(
            url = currentUrl,
            headers = headersForTarget(currentUrl, initialOrigin, headers),
            timeoutMs = (deadlineMs - monotonicNowMs()).coerceIn(MIN_TIMEOUT_MS, HTTP_TIMEOUT_MS).toInt(),
            rangeHeader = "bytes=$start-$end",
        ) ?: return RangeHopResult()
        activeConnection.set(conn)
        return try {
            val code = conn.responseCode
            when {
                code in REDIRECT_CODES -> {
                    val redirect = resolveSafeRedirect(currentUrl, conn.getHeaderField("Location"))
                    activeConnection.compareAndSet(conn, null)
                    conn.disconnect()
                    RangeHopResult(redirectUrl = redirect)
                }
                code == HttpURLConnection.HTTP_PARTIAL || (code == HttpURLConnection.HTTP_OK && start == 0L) -> {
                    parseTotalLength(conn, code)?.let { knownTotalLength = it }
                    RangeHopResult(connection = conn)
                }
                else -> {
                    activeConnection.compareAndSet(conn, null)
                    conn.disconnect()
                    RangeHopResult()
                }
            }
        } catch (_: IOException) {
            activeConnection.compareAndSet(conn, null)
            conn.disconnect()
            RangeHopResult()
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, expectedMax: Int): ByteArray? {
        val cap = minOf(expectedMax.toLong(), MAX_HTTP_BYTES - bytesReadTotal).toInt()
        if (cap <= 0) {
            activeConnection.compareAndSet(conn, null)
            conn.disconnect()
            return null
        }
        return try {
            conn.inputStream.use { stream ->
                val out = ByteArray(cap)
                var offset = 0
                while (offset < cap) {
                    if (isCancelled()) return null
                    val read = stream.read(out, offset, cap - offset)
                    if (read <= 0) break
                    offset += read
                }
                bytesReadTotal += offset.toLong()
                if (offset == cap) out else out.copyOf(offset)
            }
        } catch (_: IOException) {
            null
        } finally {
            activeConnection.compareAndSet(conn, null)
            conn.disconnect()
        }
    }

    override fun close() {
        activeConnection.getAndSet(null)?.disconnect()
    }

    private fun parseTotalLength(conn: HttpURLConnection, code: Int): Long? {
        if (code == HttpURLConnection.HTTP_PARTIAL) {
            val contentRange = conn.getHeaderField("Content-Range") ?: return null
            val slash = contentRange.lastIndexOf('/')
            if (slash > 0) return contentRange.substring(slash + 1).trim().toLongOrNull()
        }
        val len = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull()
        return if (len != null && len > 0L) len else null
    }

    private data class RangeHopResult(
        val connection: HttpURLConnection? = null,
        val redirectUrl: String? = null,
    )
}

internal fun downloadSmallRemoteSubtitle(
    url: String,
    headers: Map<String, String>,
    cancelled: AtomicBoolean,
): ByteArray? {
    val initialOrigin = parseUrlOrigin(url) ?: return null
    val deadlineMs = monotonicNowMs() + HTTP_DEADLINE_MS
    var currentUrl: String? = url
    var result: ByteArray? = null
    var hops = 0
    while (currentUrl != null && result == null && hops <= MAX_REDIRECTS &&
        !isTimedOutOrCancelled(cancelled, deadlineMs)
    ) {
        val outcome = fetchRemoteSubtitleStep(currentUrl, initialOrigin, headers, cancelled)
        result = outcome.bytes
        currentUrl = outcome.redirectUrl
        hops++
    }
    return result
}

private data class RemoteSubStep(
    val bytes: ByteArray? = null,
    val redirectUrl: String? = null,
)

private data class UrlOrigin(
    val protocol: String,
    val host: String,
    val port: Int,
)

private fun fetchRemoteSubtitleStep(
    currentUrl: String,
    initialOrigin: UrlOrigin,
    headers: Map<String, String>,
    cancelled: AtomicBoolean,
): RemoteSubStep {
    val conn = openSafeHttpConnection(
        url = currentUrl,
        headers = headersForTarget(currentUrl, initialOrigin, headers),
        timeoutMs = HTTP_TIMEOUT_MS.toInt(),
        rangeHeader = null,
    ) ?: return RemoteSubStep()
    return try {
        val code = conn.responseCode
        when {
            code in REDIRECT_CODES -> {
                RemoteSubStep(redirectUrl = resolveSafeRedirect(currentUrl, conn.getHeaderField("Location")))
            }
            code in HTTP_OK_MIN..HTTP_OK_MAX -> RemoteSubStep(bytes = readBoundedBytes(conn, cancelled))
            else -> RemoteSubStep()
        }
    } catch (_: IOException) {
        RemoteSubStep()
    } finally {
        conn.disconnect()
    }
}

private fun openSafeHttpConnection(
    url: String,
    headers: Map<String, String>,
    timeoutMs: Int,
    rangeHeader: String?,
): HttpURLConnection? {
    return try {
        val parsed = URL(url)
        val proto = parsed.protocol.lowercase(Locale.ROOT)
        if (proto != "http" && proto != "https") return null
        val conn = parsed.openConnection() as? HttpURLConnection ?: return null
        conn.apply {
            instanceFollowRedirects = false
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "GET"
            headers.forEach { (key, value) ->
                if (key.lowercase(Locale.ROOT) !in RESERVED_TRANSPORT_HEADERS) {
                    setRequestProperty(key, value)
                }
            }
            setRequestProperty("Accept-Encoding", "identity")
            if (rangeHeader != null) setRequestProperty("Range", rangeHeader)
        }
    } catch (_: IOException) {
        null
    }
}

private fun resolveSafeRedirect(baseUrl: String, location: String?): String? {
    if (location.isNullOrBlank()) return null
    return try {
        val resolved = URL(URL(baseUrl), location)
        val proto = resolved.protocol.lowercase(Locale.ROOT)
        if (proto == "http" || proto == "https") resolved.toString() else null
    } catch (_: MalformedURLException) {
        null
    }
}

private fun parseUrlOrigin(rawUrl: String): UrlOrigin? {
    return try {
        val parsed = URL(rawUrl)
        val proto = parsed.protocol.lowercase(Locale.ROOT)
        val port = if (parsed.port > 0) parsed.port else parsed.defaultPort
        UrlOrigin(proto, parsed.host.lowercase(Locale.ROOT), port)
    } catch (_: MalformedURLException) {
        null
    }
}

private fun headersForTarget(
    targetUrl: String,
    initialOrigin: UrlOrigin?,
    headers: Map<String, String>,
): Map<String, String> {
    if (headers.isEmpty()) return headers
    val targetOrigin = parseUrlOrigin(targetUrl)
    if (initialOrigin != null && targetOrigin == initialOrigin) return headers
    return headers.filterKeys { it.lowercase(Locale.ROOT) !in SENSITIVE_REDIRECT_HEADERS }
}

private fun isTimedOutOrCancelled(cancelled: AtomicBoolean, deadlineMs: Long): Boolean {
    return cancelled.get() || monotonicNowMs() >= deadlineMs
}

private fun monotonicNowMs(): Long = System.nanoTime() / NANOS_PER_MS

private fun readBoundedBytes(conn: HttpURLConnection, cancelled: AtomicBoolean): ByteArray? {
    val buffer = ByteArray(SUB_READ_CHUNK_BYTES)
    val out = ByteArrayOutputStream()
    conn.inputStream.use { stream ->
        while (out.size() < MAX_REMOTE_SUBTITLE_BYTES) {
            if (cancelled.get()) return null
            val read = stream.read(buffer, 0, minOf(buffer.size, MAX_REMOTE_SUBTITLE_BYTES - out.size()))
            if (read <= 0) break
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

private val RESERVED_TRANSPORT_HEADERS = setOf("range", "accept-encoding")
private val SENSITIVE_REDIRECT_HEADERS = setOf("authorization", "cookie", "proxy-authorization")
private const val NANOS_PER_MS = 1_000_000L
private const val HTTP_DEADLINE_MS = 10_000L
private const val HTTP_TIMEOUT_MS = 5_000L
private const val MIN_TIMEOUT_MS = 500L
private const val MAX_REDIRECTS = 5
private const val MAX_HTTP_REQUESTS = 18
private const val MAX_HTTP_BYTES = 20L * 1024L * 1024L
private const val MAX_REMOTE_SUBTITLE_BYTES = 8 * 1024 * 1024
private const val SUB_READ_CHUNK_BYTES = 16_384
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private val REDIRECT_CODES = setOf(
    HttpURLConnection.HTTP_MOVED_PERM,
    HttpURLConnection.HTTP_MOVED_TEMP,
    HttpURLConnection.HTTP_SEE_OTHER,
    307,
    308,
)
