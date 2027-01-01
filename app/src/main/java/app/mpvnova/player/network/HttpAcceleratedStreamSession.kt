package app.mpvnova.player.network

import android.util.Log
import okhttp3.Call
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

private const val ACCEL_TAG = "HttpAccelSession"
private const val EDGE_CACHE_BYTES = 256 * 1024
private const val STREAM_COPY_BUFFER_BYTES = 64 * 1024
private const val MIN_PARALLEL_CHUNKS_REQUIRED = 2L
private const val MIN_CHUNK_MIB = 2
private const val MAX_CHUNK_MIB = 16
private const val MAX_CACHED_CHUNKS_CAP = 6
private const val PARALLEL_RAM_CAP_BYTES = 48L * 1024L * 1024L
private const val PARALLEL_RAM_BUDGET_DIVISOR = 3L
private const val MIB_BYTES = 1024L * 1024L
private const val HTTP_OK = 200
private const val HTTP_PARTIAL = 206
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_BAD_GATEWAY = 502
private const val HTTP_RANGE_NOT_SATISFIABLE = 416

internal class HttpAcceleratedStreamSession(
    initialUrl: String,
    initialHeaders: Map<String, String>,
    private val fileName: String,
    private val requestSigner: ((method: String) -> Pair<String, Map<String, String>>)? = null,
    private val onUnauthorizedRetry: (() -> Pair<String, Map<String, String>>)? = null,
    private val onDigestAuthDetected: (() -> Unit)? = null,
    private val onHeaderPrefixCaptured: ((ByteArray) -> Unit)? = null,
) {
    private val stateLock = Any()
    private val authRefreshLock = Any()
    private val endpoint = AtomicReference(HttpEndpoint(initialUrl, initialHeaders))
    private val pinnedUrl = AtomicReference<String?>(null)
    private val parallelDisabledForSession = AtomicBoolean(false)
    private val digestAuthRequired = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val activeSingleCalls: MutableSet<Call> =
        Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())

    @Volatile private var totalLength: Long = -1L
    @Volatile private var acceptsRanges: Boolean = false
    @Volatile private var contentType: String? = null
    @Volatile private var headerCache: ByteArray? = null
    @Volatile private var tailCache: TailCache? = null
    @Volatile private var chunkStore: HttpParallelChunkStore? = null
    @Volatile private var chunkStoreConfigKey: Pair<Int, Long>? = null

    fun serveRequest(
        method: String,
        rangeHeader: String?,
        config: HttpAcceleratorRuntimeConfig,
        output: OutputStream,
    ): Boolean {
        if (digestAuthRequired.get()) return false
        if (closed.get()) {
            writeError(output, HTTP_BAD_GATEWAY, "Session Closed")
            return true
        }
        val effectiveRange = parseRangeForKnownLength(rangeHeader)
        if (rangeHeader != null && totalLength > 0L && effectiveRange == null) {
            writeRangeNotSatisfiable(output, totalLength)
            return true
        }
        val handledFast = tryServeFastPaths(method, effectiveRange, config, output)
        return handledFast || serveSingleAccelerated(method, rangeHeader, output)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val store = synchronized(stateLock) {
            val existing = chunkStore
            chunkStore = null
            headerCache = null
            tailCache = null
            existing
        }
        activeSingleCalls.forEach { it.cancel() }
        activeSingleCalls.clear()
        store?.close()
    }

    private fun tryServeFastPaths(
        method: String,
        effectiveRange: HttpByteRange?,
        config: HttpAcceleratorRuntimeConfig,
        output: OutputStream,
    ): Boolean {
        if (method == "HEAD" && totalLength > 0L) {
            val range = effectiveRange ?: HttpByteRange(0L, totalLength - 1L, isPartial = false)
            writeKnownRangeHeaders(range, totalLength, contentType ?: guessMime(fileName), output)
            return true
        }
        if (method == "GET" && effectiveRange != null && tryServeFromEdgeCache(effectiveRange, output)) {
            return true
        }
        if (method == "GET" && shouldUseParallel(config, effectiveRange)) {
            return tryServeParallel(effectiveRange!!, config, output)
        }
        return false
    }

    private fun parseRangeForKnownLength(rangeHeader: String?): HttpByteRange? {
        val len = totalLength
        if (len <= 0L) return null
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return HttpByteRange(0L, len - 1L, isPartial = false)
        }
        return parseByteRangeSpec(rangeHeader.substringAfter('=').substringBefore(',').trim(), len)
    }

    private fun parseByteRangeSpec(spec: String, len: Long): HttpByteRange? {
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()
        val bounds: Pair<Long, Long>? = if (startStr.isEmpty()) {
            endStr.toLongOrNull()?.takeIf { it > 0L }?.let { suffix ->
                (len - suffix).coerceAtLeast(0L) to (len - 1L)
            }
        } else {
            val start = startStr.toLongOrNull()
            val end = if (endStr.isEmpty()) len - 1L else endStr.toLongOrNull()?.coerceAtMost(len - 1L)
            if (start != null && end != null) start to end else null
        }
        return bounds?.takeIf { (s, e) -> s in 0L until len && e >= s }
            ?.let { (s, e) -> HttpByteRange(s, e, isPartial = true) }
    }

    private fun tryServeFromEdgeCache(range: HttpByteRange, output: OutputStream): Boolean {
        val header = headerCache
        val len = totalLength
        if (header != null && range.start >= 0L && range.end < header.size.toLong()) {
            val count = (range.end - range.start + 1L).toInt()
            writeKnownRangeHeaders(range, len, contentType ?: guessMime(fileName), output)
            output.write(header, range.start.toInt(), count)
            output.flush()
            return true
        }
        val tail = tailCache
        if (tail != null && range.start >= tail.startOffset && range.end < tail.endExclusive) {
            val offset = (range.start - tail.startOffset).toInt()
            val count = (range.end - range.start + 1L).toInt()
            writeKnownRangeHeaders(range, len, contentType ?: guessMime(fileName), output)
            output.write(tail.bytes, offset, count)
            output.flush()
            return true
        }
        return false
    }

    private fun shouldUseParallel(
        config: HttpAcceleratorRuntimeConfig,
        range: HttpByteRange?,
    ): Boolean {
        if (!config.enabled || config.parallelConnections < 2 || parallelDisabledForSession.get()) return false
        if (!acceptsRanges || totalLength < config.chunkSizeBytes * MIN_PARALLEL_CHUNKS_REQUIRED) return false
        if (range == null) return false
        return (range.end - range.start + 1L) > EDGE_CACHE_BYTES.toLong()
    }

    private fun tryServeParallel(
        range: HttpByteRange,
        config: HttpAcceleratorRuntimeConfig,
        output: OutputStream,
    ): Boolean {
        val store = getOrCreateChunkStore(config) ?: return false
        var headersWritten = false
        val capture = createEdgeCaptureState(
            startOffset = range.start,
            cacheable = range.start == 0L,
            includeTail = false,
        )
        return try {
            store.streamRange(
                startOffset = range.start,
                endOffset = range.end,
                output = output,
                onBeforeFirstWrite = {
                    writeKnownRangeHeaders(range, totalLength, contentType ?: guessMime(fileName), output)
                    headersWritten = true
                },
                onBytesStreamed = { offset, data, dataOffset, len ->
                    capture.appendHeaderAt(offset, data, dataOffset, len, ::recordHeaderCacheIfLonger)
                },
            )
            output.flush()
            true
        } catch (error: IOException) {
            if (headersWritten) throw error
            Log.d(ACCEL_TAG, "Parallel range failed before headers (${error.javaClass.simpleName}); falling back")
            false
        } finally {
            capture.finish(::recordHeaderCacheIfLonger) { _, _ -> }
        }
    }

    private fun getOrCreateChunkStore(config: HttpAcceleratorRuntimeConfig): HttpParallelChunkStore? {
        if (parallelDisabledForSession.get() || closed.get()) return null
        val key = config.parallelConnections to config.chunkSizeBytes
        synchronized(stateLock) {
            if (chunkStore != null && chunkStoreConfigKey == key && chunkStore?.isDowngraded != true) {
                return chunkStore
            }
            chunkStore?.close()
            val store = HttpParallelChunkStore(
                totalLength = totalLength,
                chunkSize = config.chunkSizeBytes,
                parallelConnections = config.parallelConnections,
                maxCachedChunks = config.maxCachedChunks,
                openRange = { rangeHeader, onCallCreated, isCancelled ->
                    openUpstream("GET", rangeHeader, onCallCreated, isCancelled)
                },
                onDowngrade = { downgradeParallelAndReleaseStore() },
            )
            chunkStore = store
            chunkStoreConfigKey = key
            return store
        }
    }

    private fun downgradeParallelAndReleaseStore() {
        parallelDisabledForSession.set(true)
        val existing = synchronized(stateLock) {
            val prev = chunkStore
            chunkStore = null
            prev
        }
        if (existing != null) {
            HttpParallelExecutor.pool.execute { existing.close() }
        }
    }

    private fun serveSingleAccelerated(
        method: String,
        rangeHeader: String?,
        output: OutputStream,
    ): Boolean {
        val activeCall = AtomicReference<Call?>(null)
        var headersWritten = false
        var handled = true
        try {
            val result = openUpstream(
                method = method,
                rangeHeader = rangeHeader,
                onCallCreated = { call ->
                    activeCall.getAndSet(call)?.let(activeSingleCalls::remove)
                    activeSingleCalls.add(call)
                    if (closed.get()) call.cancel()
                },
                isCancelled = { closed.get() },
            )
            result.response.use { response ->
                val statusCode = response.code
                if (statusCode == HTTP_UNAUTHORIZED &&
                    onDigestAuthDetected != null &&
                    isDigestChallenge(response)
                ) {
                    digestAuthRequired.set(true)
                    onDigestAuthDetected.invoke()
                    handled = false
                    return@use
                }
                val encoding = response.header("Content-Encoding")?.trim()?.lowercase(Locale.US).orEmpty()
                val isGzip = encoding == "gzip" || encoding == "x-gzip"
                recordProbedMetadata(response, isGzip)
                val bodyLength = writeResponseHeadersFromUpstream(response, isGzip, output)
                headersWritten = true
                if (method == "HEAD") return@use

                val rawStream = response.body.byteStream()
                val stream: InputStream = if (isGzip) GZIPInputStream(rawStream) else rawStream
                val cacheable = !isGzip && (statusCode == HTTP_OK || statusCode == HTTP_PARTIAL)
                val startOffset = if (cacheable) extractResponseStartOffset(response, rangeHeader, statusCode) else -1L
                streamBodyAndPopulateEdgeCaches(stream, bodyLength, startOffset, cacheable, activeCall, output)
            }
        } catch (error: IOException) {
            activeCall.get()?.cancel()
            when {
                !headersWritten && digestAuthRequired.get() -> handled = false
                !headersWritten -> {
                    Log.w(ACCEL_TAG, "Accelerated HTTP error: ${error.javaClass.simpleName}")
                    writeError(output, HTTP_BAD_GATEWAY, "Bad Gateway")
                }
                else -> throw error
            }
        } finally {
            activeCall.getAndSet(null)?.let(activeSingleCalls::remove)
        }
        return handled
    }

    private fun openUpstream(
        method: String,
        rangeHeader: String?,
        onCallCreated: (Call) -> Unit,
        isCancelled: () -> Boolean,
    ): PlaybackHttpResult {
        val timeoutMs = NetworkStreamProxy.configuredStreamTimeoutMsOrNull()
        val snap = if (requestSigner != null) {
            val (signedUrl, signedHeaders) = requestSigner.invoke(method)
            HttpEndpoint(signedUrl, signedHeaders)
        } else {
            endpoint.get()
        }
        val pinRef = if (requestSigner != null) null else pinnedUrl
        val first = PlaybackHttpClient.openWithRedirectPinning(
            initialUrl = snap.url,
            pinnedUrlRef = pinRef,
            method = method,
            headers = snap.headers,
            rangeHeader = rangeHeader,
            timeoutMs = timeoutMs,
            onCallCreated = onCallCreated,
            isCancelled = isCancelled,
        )
        if (first.response.code != HTTP_UNAUTHORIZED || onUnauthorizedRetry == null || requestSigner != null) {
            return first
        }
        first.response.close()
        val refreshed = refreshEndpointCoalesced(snap)
        return PlaybackHttpClient.openWithRedirectPinning(
            initialUrl = refreshed.url,
            pinnedUrlRef = pinnedUrl,
            method = method,
            headers = refreshed.headers,
            rangeHeader = rangeHeader,
            timeoutMs = timeoutMs,
            onCallCreated = onCallCreated,
            isCancelled = isCancelled,
        )
    }

    private fun refreshEndpointCoalesced(stale: HttpEndpoint): HttpEndpoint = synchronized(authRefreshLock) {
        val current = endpoint.get()
        if (current !== stale) return current
        pinnedUrl.set(null)
        val (newUrl, newHeaders) = onUnauthorizedRetry!!.invoke()
        HttpEndpoint(newUrl, newHeaders).also(endpoint::set)
    }

    private fun recordProbedMetadata(response: Response, isGzip: Boolean) {
        if (isGzip || (response.code != HTTP_OK && response.code != HTTP_PARTIAL)) return
        response.header("Content-Type")?.trim()?.takeIf { it.isNotEmpty() }?.let { contentType = it }

        val contentRange = response.header("Content-Range")
        if (!contentRange.isNullOrBlank()) {
            val parsedTotal = contentRange.substringAfter('/', "").trim().toLongOrNull()
            if (parsedTotal != null && parsedTotal > 0L) {
                totalLength = parsedTotal
                acceptsRanges = true
                return
            }
        }
        if (response.code == HTTP_OK) {
            response.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { totalLength = it }
            if (response.header("Accept-Ranges")?.trim().equals("bytes", ignoreCase = true)) {
                acceptsRanges = true
            }
        }
    }

    private fun extractResponseStartOffset(
        response: Response,
        rangeHeader: String?,
        statusCode: Int,
    ): Long {
        if (statusCode == HTTP_OK) return 0L
        val contentRange = response.header("Content-Range")
        if (!contentRange.isNullOrBlank() && contentRange.startsWith("bytes ", ignoreCase = true)) {
            val start = contentRange.substringAfter(' ').substringBefore('-').trim().toLongOrNull()
            if (start != null && start >= 0L) return start
        }
        return parseRangeForKnownLength(rangeHeader)?.start ?: -1L
    }

    private fun isDigestChallenge(response: Response): Boolean =
        response.headers("WWW-Authenticate").any { it.trim().startsWith("Digest", ignoreCase = true) }

    @Suppress("LongParameterList")
    private fun streamBodyAndPopulateEdgeCaches(
        input: InputStream,
        expectedLength: Long,
        startOffset: Long,
        cacheable: Boolean,
        activeCall: AtomicReference<Call?>,
        output: OutputStream,
    ) {
        val capture = createEdgeCaptureState(startOffset, cacheable, includeTail = true)
        val buffer = ByteArray(STREAM_COPY_BUFFER_BYTES)
        var remaining = expectedLength
        var done = false
        try {
            while (!done) {
                val maxRead = if (remaining >= 0L) minOf(buffer.size.toLong(), remaining).toInt() else buffer.size
                val read = if (maxRead > 0) input.read(buffer, 0, maxRead) else -1
                if (read < 0) {
                    done = true
                } else if (read > 0) {
                    capture.append(buffer, read, ::recordHeaderCacheIfLonger)
                    writeOrCancelUpstream(output, buffer, read, activeCall)
                    if (remaining > 0L) remaining -= read
                }
            }
            output.flush()
        } finally {
            capture.finish(::recordHeaderCacheIfLonger) { start, bytes ->
                synchronized(stateLock) {
                    if (tailCache == null) tailCache = TailCache(start, bytes)
                }
            }
        }
    }

    private fun createEdgeCaptureState(
        startOffset: Long,
        cacheable: Boolean,
        includeTail: Boolean,
    ): EdgeCaptureState {
        val len = totalLength
        val needHeader = cacheable && startOffset == 0L && (headerCache?.size ?: 0) < EDGE_CACHE_BYTES
        val needTail = includeTail && cacheable && len > EDGE_CACHE_BYTES.toLong() &&
            startOffset >= len - EDGE_CACHE_BYTES.toLong() && tailCache == null
        return EdgeCaptureState(
            headerBuf = if (needHeader) ByteArrayOutputStream() else null,
            tailBuf = if (needTail) ByteArrayOutputStream() else null,
            startOffset = startOffset,
            totalLen = len,
        )
    }

    private fun writeOrCancelUpstream(
        output: OutputStream,
        buffer: ByteArray,
        read: Int,
        activeCall: AtomicReference<Call?>,
    ) {
        try {
            output.write(buffer, 0, read)
        } catch (writeError: IOException) {
            // Cancel upstream call immediately before response.use drains the socket.
            activeCall.get()?.cancel()
            throw writeError
        }
    }

    private class EdgeCaptureState(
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
            if (headerFlushed || offset != buf.size().toLong() || buf.size() >= EDGE_CACHE_BYTES) return
            val take = minOf(len, EDGE_CACHE_BYTES - buf.size())
            buf.write(data, dataOffset, take)
            if (buf.size() >= EDGE_CACHE_BYTES) {
                headerFlushed = true
                onHeader(buf.toByteArray())
            }
        }

        fun append(buffer: ByteArray, read: Int, onHeader: (ByteArray) -> Unit) {
            if (headerBuf != null && headerBuf.size() < EDGE_CACHE_BYTES) {
                headerBuf.write(buffer, 0, minOf(read, EDGE_CACHE_BYTES - headerBuf.size()))
                if (!headerFlushed && headerBuf.size() >= EDGE_CACHE_BYTES) {
                    headerFlushed = true
                    onHeader(headerBuf.toByteArray())
                }
            }
            if (tailBuf != null && tailBuf.size() < EDGE_CACHE_BYTES) {
                tailBuf.write(buffer, 0, minOf(read, EDGE_CACHE_BYTES - tailBuf.size()))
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

    private fun recordHeaderCacheIfLonger(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(stateLock) {
            if (bytes.size > (headerCache?.size ?: 0)) {
                headerCache = bytes
            }
        }
        onHeaderPrefixCaptured?.invoke(bytes)
    }

    private fun writeResponseHeadersFromUpstream(
        response: Response,
        isGzip: Boolean,
        output: OutputStream,
    ): Long {
        val reason = response.message.takeIf { it.isNotBlank() } ?: "OK"
        val mime = response.header("Content-Type")?.takeIf { it.isNotBlank() } ?: guessMime(fileName)
        val contentLength = if (isGzip) {
            -1L
        } else {
            response.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
        }
        val contentRange = if (isGzip) null else response.header("Content-Range")
        val acceptRanges = response.header("Accept-Ranges")?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (acceptsRanges) "bytes" else null
        val text = buildHeadersText(response.code, reason, mime, contentLength, contentRange, acceptRanges)
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
        return contentLength
    }

    private fun writeKnownRangeHeaders(
        range: HttpByteRange,
        totalLen: Long,
        mime: String,
        output: OutputStream,
    ) {
        val count = (range.end - range.start + 1L).coerceAtLeast(0L)
        val status = if (range.isPartial) HTTP_PARTIAL else HTTP_OK
        val reason = if (range.isPartial) "Partial Content" else "OK"
        val contentRange = if (range.isPartial) "bytes ${range.start}-${range.end}/$totalLen" else null
        val acceptHeader = if (acceptsRanges) "bytes" else null
        val text = buildHeadersText(status, reason, mime, count, contentRange, acceptHeader)
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    @Suppress("LongParameterList")
    private fun buildHeadersText(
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

    private fun writeError(output: OutputStream, code: Int, reason: String) {
        val text = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun writeRangeNotSatisfiable(output: OutputStream, totalLen: Long) {
        val text = "HTTP/1.1 $HTTP_RANGE_NOT_SATISFIABLE Range Not Satisfiable\r\n" +
            "Content-Range: bytes */$totalLen\r\n" +
            "Content-Length: 0\r\n" +
            "Connection: close\r\n\r\n"
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun guessMime(name: String): String =
        when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mkv" -> "video/x-matroska"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "ts", "m2ts" -> "video/mp2t"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            else -> "application/octet-stream"
        }

    private data class HttpEndpoint(
        val url: String,
        val headers: Map<String, String>,
    )

    private class TailCache(
        val startOffset: Long,
        val bytes: ByteArray,
    ) {
        val endExclusive: Long get() = startOffset + bytes.size.toLong()
    }
}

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
