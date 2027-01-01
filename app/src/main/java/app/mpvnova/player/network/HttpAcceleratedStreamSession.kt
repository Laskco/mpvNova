package app.mpvnova.player.network

import android.util.Log
import okhttp3.Call
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

private const val ACCEL_TAG = "HttpAccelSession"
private const val STREAM_COPY_BUFFER_BYTES = 64 * 1024
private const val MIN_PARALLEL_CHUNKS_REQUIRED = 2L
private const val PREWARM_JOIN_WAIT_MS = 1_500L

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
    private val prewarmStarted = AtomicBoolean(false)
    private val prewarmDone = CountDownLatch(1)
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

    private val reconnector = HttpMidStreamReconnector(
        closed = closed,
        digestAuthRequired = digestAuthRequired,
        totalLengthProvider = { totalLength },
        onClearPinnedUrl = { if (requestSigner == null) pinnedUrl.set(null) },
        openRange = { rangeHeader, activeCall ->
            openUpstream(
                method = "GET",
                rangeHeader = rangeHeader,
                onCallCreated = { call -> trackSingleCall(activeCall, call) },
                isCancelled = { closed.get() },
            )
        },
        onHeaderCaptured = ::recordHeaderCacheIfLonger,
    )

    fun prewarmAsync() {
        if (closed.get() || digestAuthRequired.get() || totalLength > 0L) {
            prewarmDone.countDown()
            return
        }
        if (!prewarmStarted.compareAndSet(false, true)) return
        HttpParallelExecutor.pool.execute { runPrewarm() }
    }

    fun serveRequest(
        method: String,
        rangeHeader: String?,
        config: HttpAcceleratorRuntimeConfig,
        output: OutputStream,
    ): Boolean {
        if (digestAuthRequired.get()) return false
        awaitPrewarmBrieflyIfNeeded(method)
        if (digestAuthRequired.get()) return false
        return serveAfterPrewarm(method, rangeHeader, config, output)
    }

    private fun serveAfterPrewarm(
        method: String,
        rangeHeader: String?,
        config: HttpAcceleratorRuntimeConfig,
        output: OutputStream,
    ): Boolean {
        if (closed.get()) {
            writeAccelError(output, ACCEL_HTTP_BAD_GATEWAY, "Session Closed")
            return true
        }
        val effectiveRange = parseByteRangeForLength(rangeHeader, totalLength)
        if (rangeHeader != null && totalLength > 0L && effectiveRange == null) {
            writeAccelRangeNotSatisfiable(output, totalLength)
            return true
        }
        val handledFast = tryServeFastPaths(method, effectiveRange, config, output)
        return handledFast || serveSingleAccelerated(method, rangeHeader, output)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        prewarmDone.countDown()
        reconnector.signalClosed()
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

    private fun awaitPrewarmBrieflyIfNeeded(method: String) {
        if (!prewarmStarted.get() || closed.get() || digestAuthRequired.get()) return
        if (method == "HEAD" && totalLength > 0L) return
        try {
            prewarmDone.await(PREWARM_JOIN_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted waiting for HTTP prewarm").apply { initCause(interrupted) }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runPrewarm() {
        val activeCall = AtomicReference<Call?>(null)
        try {
            if (closed.get() || digestAuthRequired.get() || totalLength > 0L) return
            val rangeHeader = "bytes=0-${ACCEL_EDGE_CACHE_BYTES - 1}"
            val result = openUpstream(
                method = "GET",
                rangeHeader = rangeHeader,
                onCallCreated = { call -> trackSingleCall(activeCall, call) },
                isCancelled = { closed.get() },
            )
            result.response.use { response ->
                if (handleDigestIfPresent(response)) return@use
                val isGzip = isGzipEncoding(response)
                recordProbedMetadata(response, isGzip, sentRangeHeader = true)
                if (!isGzip) {
                    capturePrewarmHeaderBytes(response, activeCall)
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.d(ACCEL_TAG, "HTTP prewarm interrupted (${interrupted.javaClass.simpleName})")
        } catch (error: Exception) {
            Log.d(ACCEL_TAG, "HTTP prewarm skipped (${error.javaClass.simpleName})")
        } finally {
            activeCall.getAndSet(null)?.let(activeSingleCalls::remove)
            prewarmDone.countDown()
        }
    }

    private fun capturePrewarmHeaderBytes(response: Response, activeCall: AtomicReference<Call?>) {
        val isPartialFromZero = response.code == ACCEL_HTTP_PARTIAL &&
            (extractContentRangeStart(response) ?: 0L) == 0L
        val isFullOk = response.code == ACCEL_HTTP_OK
        if (!isPartialFromZero && !isFullOk) return
        val out = ByteArrayOutputStream(ACCEL_EDGE_CACHE_BYTES)
        val buf = ByteArray(STREAM_COPY_BUFFER_BYTES)
        val input = response.body.byteStream()
        var reachedEof = false
        while (!reachedEof && out.size() < ACCEL_EDGE_CACHE_BYTES && !closed.get()) {
            val maxRead = minOf(buf.size, ACCEL_EDGE_CACHE_BYTES - out.size())
            val read = input.read(buf, 0, maxRead)
            if (read < 0) reachedEof = true else if (read > 0) out.write(buf, 0, read)
        }
        if (isFullOk && !reachedEof) {
            activeCall.get()?.cancel()
        }
        if (out.size() > 0 && !closed.get()) {
            recordHeaderCacheIfLonger(out.toByteArray())
        }
    }

    private fun tryServeFastPaths(
        method: String,
        effectiveRange: HttpByteRange?,
        config: HttpAcceleratorRuntimeConfig,
        output: OutputStream,
    ): Boolean = when {
        method == "HEAD" && totalLength > 0L -> {
            val range = if (acceptsRanges && effectiveRange != null) {
                effectiveRange
            } else {
                HttpByteRange(0L, totalLength - 1L, isPartial = false)
            }
            val mime = contentType ?: guessAccelMime(fileName)
            writeAccelKnownRangeHeaders(range, totalLength, mime, acceptsRanges, output)
            true
        }
        method == "GET" && effectiveRange != null && tryServeFromEdgeCache(effectiveRange, output) -> true
        method == "GET" && shouldUseParallel(config, effectiveRange) ->
            tryServeParallel(effectiveRange!!, config, output)
        method == "GET" && effectiveRange != null && tryServeHeaderPrefixAndContinue(effectiveRange, output) -> true
        else -> false
    }

    private fun tryServeFromEdgeCache(range: HttpByteRange, output: OutputStream): Boolean {
        if (range.isPartial && !acceptsRanges) return false
        val header = headerCache
        val len = totalLength
        val mime = contentType ?: guessAccelMime(fileName)
        if (header != null && range.start >= 0L && range.end < header.size.toLong()) {
            val count = (range.end - range.start + 1L).toInt()
            writeAccelKnownRangeHeaders(range, len, mime, acceptsRanges, output)
            output.write(header, range.start.toInt(), count)
            output.flush()
            return true
        }
        val tail = tailCache
        if (tail != null && range.start >= tail.startOffset && range.end < tail.endExclusive) {
            val offset = (range.start - tail.startOffset).toInt()
            val count = (range.end - range.start + 1L).toInt()
            writeAccelKnownRangeHeaders(range, len, mime, acceptsRanges, output)
            output.write(tail.bytes, offset, count)
            output.flush()
            return true
        }
        return false
    }

    private fun tryServeHeaderPrefixAndContinue(range: HttpByteRange, output: OutputStream): Boolean {
        val header = headerCache ?: return false
        val len = totalLength
        val eligible = acceptsRanges &&
            len > 0L &&
            range.start == 0L &&
            header.isNotEmpty() &&
            range.end >= header.size.toLong()
        if (!eligible) return false
        val mime = contentType ?: guessAccelMime(fileName)
        val prefixCount = minOf(header.size.toLong(), range.end - range.start + 1L).toInt()
        writeAccelKnownRangeHeaders(range, len, mime, acceptsRanges, output)
        output.write(header, 0, prefixCount)
        output.flush()
        val resumeOffset = prefixCount.toLong()
        val remaining = range.end - resumeOffset + 1L
        if (remaining <= 0L) return true
        val activeCall = AtomicReference<Call?>(null)
        try {
            reconnector.streamRemainderWithReconnect(
                initialOffset = resumeOffset,
                initialRemaining = remaining,
                requestedEnd = range.end,
                activeCall = activeCall,
                output = output,
            )
        } catch (clientError: HttpMidStreamReconnector.ClientWriteException) {
            activeCall.get()?.cancel()
            throw clientError.ioCause
        } finally {
            activeCall.getAndSet(null)?.let(activeSingleCalls::remove)
        }
        return true
    }

    private fun shouldUseParallel(
        config: HttpAcceleratorRuntimeConfig,
        range: HttpByteRange?,
    ): Boolean {
        if (!config.enabled || config.parallelConnections < 2 || parallelDisabledForSession.get()) return false
        if (!acceptsRanges || totalLength < config.chunkSizeBytes * MIN_PARALLEL_CHUNKS_REQUIRED) return false
        if (range == null) return false
        return (range.end - range.start + 1L) > ACCEL_EDGE_CACHE_BYTES.toLong()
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
                    val mime = contentType ?: guessAccelMime(fileName)
                    writeAccelKnownRangeHeaders(range, totalLength, mime, acceptsRanges, output)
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
                onCallCreated = { call -> trackSingleCall(activeCall, call) },
                isCancelled = { closed.get() },
            )
            result.response.use { response ->
                handled = handleSingleUpstreamResponse(response, method, rangeHeader, activeCall, output) {
                    headersWritten = true
                }
            }
        } catch (clientError: HttpMidStreamReconnector.ClientWriteException) {
            activeCall.get()?.cancel()
            throw clientError.ioCause
        } catch (error: IOException) {
            activeCall.get()?.cancel()
            when {
                !headersWritten && digestAuthRequired.get() -> handled = false
                !headersWritten -> {
                    Log.w(ACCEL_TAG, "Accelerated HTTP error: ${error.javaClass.simpleName}")
                    writeAccelError(output, ACCEL_HTTP_BAD_GATEWAY, "Bad Gateway")
                }
                else -> throw error
            }
        } finally {
            activeCall.getAndSet(null)?.let(activeSingleCalls::remove)
        }
        return handled
    }

    @Suppress("LongParameterList")
    private fun handleSingleUpstreamResponse(
        response: Response,
        method: String,
        rangeHeader: String?,
        activeCall: AtomicReference<Call?>,
        output: OutputStream,
        onHeadersWritten: () -> Unit,
    ): Boolean {
        if (handleDigestIfPresent(response)) return false
        val isGzip = isGzipEncoding(response)
        recordProbedMetadata(response, isGzip, sentRangeHeader = !rangeHeader.isNullOrBlank())
        val bodyLength = writeAccelResponseHeadersFromUpstream(
            response = response,
            fileName = fileName,
            isGzip = isGzip,
            acceptsRanges = acceptsRanges,
            output = output,
        )
        onHeadersWritten()
        if (method == "HEAD") return true
        val statusCode = response.code
        val cacheable = !isGzip && (statusCode == ACCEL_HTTP_OK || statusCode == ACCEL_HTTP_PARTIAL)
        val startOffset = if (cacheable) {
            extractResponseStartOffset(response, rangeHeader, totalLength, statusCode)
        } else {
            -1L
        }
        streamInitialAndResumeOnDrop(response, bodyLength, startOffset, isGzip, cacheable, activeCall, output)
        return true
    }

    @Suppress("LongParameterList")
    private fun streamInitialAndResumeOnDrop(
        response: Response,
        bodyLength: Long,
        startOffset: Long,
        isGzip: Boolean,
        cacheable: Boolean,
        activeCall: AtomicReference<Call?>,
        output: OutputStream,
    ) {
        val rawStream = response.body.byteStream()
        val stream: InputStream = if (isGzip) GZIPInputStream(rawStream) else rawStream
        val capture = createEdgeCaptureState(startOffset, cacheable, includeTail = true)
        val requestedEnd = if (startOffset >= 0L && bodyLength > 0L) startOffset + bodyLength - 1L else -1L
        val progress = HttpMidStreamReconnector.StreamProgress(currentOffset = startOffset, remaining = bodyLength)
        try {
            val dropError = reconnector.copyUpstreamToOutput(stream, progress, capture, activeCall, output)
            val truncated = bodyLength > 0L && progress.remaining > 0L
            if (dropError != null || truncated) {
                val canResume = !isGzip && acceptsRanges && progress.currentOffset > 0L && !closed.get()
                if (!canResume) {
                    if (dropError != null) throw dropError
                    return
                }
                activeCall.get()?.cancel()
                reconnector.streamRemainderWithReconnect(
                    initialOffset = progress.currentOffset,
                    initialRemaining = progress.remaining,
                    requestedEnd = requestedEnd,
                    activeCall = activeCall,
                    output = output,
                    capture = capture,
                    initialAttemptIsRetry = true,
                )
            }
            reconnector.flushOrThrowClient(output, activeCall)
        } finally {
            finishEdgeCapture(capture)
        }
    }

    private fun trackSingleCall(activeCall: AtomicReference<Call?>, call: Call) {
        activeCall.getAndSet(call)?.let(activeSingleCalls::remove)
        activeSingleCalls.add(call)
        if (closed.get()) call.cancel()
    }

    private fun handleDigestIfPresent(response: Response): Boolean {
        if (response.code == ACCEL_HTTP_UNAUTHORIZED &&
            onDigestAuthDetected != null &&
            isDigestChallenge(response)
        ) {
            digestAuthRequired.set(true)
            onDigestAuthDetected.invoke()
            return true
        }
        return false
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
        if (first.response.code != ACCEL_HTTP_UNAUTHORIZED || onUnauthorizedRetry == null || requestSigner != null) {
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

    private fun recordProbedMetadata(response: Response, isGzip: Boolean, sentRangeHeader: Boolean) {
        if (isGzip || (response.code != ACCEL_HTTP_OK && response.code != ACCEL_HTTP_PARTIAL)) return
        response.header("Content-Type")?.trim()?.takeIf { it.isNotEmpty() }?.let { contentType = it }

        val parsedTotal = extractContentRangeTotal(response)
        if (parsedTotal != null) {
            totalLength = parsedTotal
            acceptsRanges = true
            return
        }
        if (response.code == ACCEL_HTTP_OK) {
            response.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { totalLength = it }
            if (!sentRangeHeader && response.header("Accept-Ranges")?.trim().equals("bytes", ignoreCase = true)) {
                acceptsRanges = true
            }
        }
    }

    private fun createEdgeCaptureState(
        startOffset: Long,
        cacheable: Boolean,
        includeTail: Boolean,
    ): EdgeCaptureState {
        val len = totalLength
        val needHeader = cacheable && startOffset == 0L && (headerCache?.size ?: 0) < ACCEL_EDGE_CACHE_BYTES
        val needTail = includeTail && cacheable && len > ACCEL_EDGE_CACHE_BYTES.toLong() &&
            startOffset >= len - ACCEL_EDGE_CACHE_BYTES.toLong() && tailCache == null
        return EdgeCaptureState(
            headerBuf = if (needHeader) ByteArrayOutputStream() else null,
            tailBuf = if (needTail) ByteArrayOutputStream() else null,
            startOffset = startOffset,
            totalLen = len,
        )
    }

    private fun finishEdgeCapture(capture: EdgeCaptureState) {
        capture.finish(::recordHeaderCacheIfLonger) { start, bytes ->
            synchronized(stateLock) {
                if (tailCache == null) tailCache = TailCache(start, bytes)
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
}
