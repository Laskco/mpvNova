package app.mpvnova.player.network

import android.os.SystemClock
import android.util.Log
import okhttp3.Call
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

private const val CHUNK_STORE_TAG = "HttpParallelChunks"
private const val CHUNK_COPY_BUFFER_BYTES = 64 * 1024
private const val CHUNK_WAIT_POLL_MS = 250L
private const val HEDGE_MIN_OPEN_MS = 1_500L
private const val HEDGE_WINDOW_MS = 2_000L
private const val HEDGE_STALL_RATE_BPS = 256L * 1024L
private const val HEDGE_MAX_RESTARTS = 3
private const val DEFAULT_RETRY_AFTER_MS = 2_000L
private const val MAX_RATE_LIMIT_HITS_BEFORE_DOWNGRADE = 2
private const val HTTP_PARTIAL_CONTENT = 206
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVICE_UNAVAILABLE = 503
private const val MAX_CONCURRENT_CHUNK_WORKERS = 16
private const val MILLIS_PER_SECOND = 1_000L

internal typealias ParallelRangeOpener = (
    rangeHeader: String,
    onCallCreated: (Call) -> Unit,
    isCancelled: () -> Boolean,
) -> PlaybackHttpResult

internal class HttpParallelChunkStore(
    private val totalLength: Long,
    private val chunkSize: Long,
    private val parallelConnections: Int,
    private val maxCachedChunks: Int,
    private val openRange: ParallelRangeOpener,
    private val onDowngrade: (reason: String) -> Unit,
) {
    private val lock = ReentrantLock()
    private val condition = lock.newCondition()
    private val closed = AtomicBoolean(false)
    private val downgraded = AtomicBoolean(false)
    private val chunks = LinkedHashMap<Long, ChunkSlot>()
    private val rateLimitHits = AtomicInteger(0)
    private val rateLimitUntilMs = AtomicLong(0L)

    val isDowngraded: Boolean
        get() = downgraded.get()

    fun streamRange(
        startOffset: Long,
        endOffset: Long,
        output: OutputStream,
        onBeforeFirstWrite: (() -> Unit)? = null,
        onBytesStreamed: ((offset: Long, data: ByteArray, dataOffset: Int, len: Int) -> Unit)? = null,
    ) {
        var cursor = startOffset
        var firstWriteDone = false
        val prefetchDepth = parallelConnections.coerceAtLeast(1)
        while (cursor <= endOffset) {
            if (closed.get()) throw IOException("Parallel chunk store closed")
            val chunkIndex = cursor / chunkSize
            val slot = acquireChunkAndPrefetch(chunkIndex, prefetchDepth)
            try {
                val chunkStart = chunkIndex * chunkSize
                val offsetInChunk = (cursor - chunkStart).toInt()
                val bytesWanted = minOf(
                    endOffset - cursor + 1L,
                    slot.expectedLength.toLong() - offsetInChunk,
                ).toInt()
                firstWriteDone = streamFromSlot(
                    slot = slot,
                    chunkStart = chunkStart,
                    startInChunk = offsetInChunk,
                    lengthWanted = bytesWanted,
                    output = output,
                    firstWriteAlreadyDone = firstWriteDone,
                    onBeforeFirstWrite = onBeforeFirstWrite,
                    onBytesStreamed = onBytesStreamed,
                )
                cursor += bytesWanted
            } finally {
                lock.withLock { slot.activeReaders-- }
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val toCancel = lock.withLock {
            val snapshot = chunks.values.toList()
            chunks.clear()
            snapshot.forEach { it.cancelled.set(true) }
            condition.signalAll()
            snapshot
        }
        toCancel.forEach { it.cancelCall() }
    }

    private fun acquireChunkAndPrefetch(targetIndex: Long, prefetchDepth: Int): ChunkSlot {
        val totalChunks = (totalLength + chunkSize - 1L) / chunkSize
        val toStart = ArrayList<Pair<ChunkSlot, Int>>()
        val toCancel = ArrayList<ChunkSlot>()
        val targetSlot: ChunkSlot

        lock.withLock {
            if (closed.get()) throw IOException("Parallel chunk store closed")
            val windowEnd = minOf(totalChunks - 1L, targetIndex + prefetchDepth)
            evictOutsideWindowLocked(targetIndex, windowEnd, toCancel)
            if (targetIndex !in chunks && chunks.size >= maxCachedChunks) {
                evictOneFarthestLocked(targetIndex, windowEnd, toCancel)
            }
            targetSlot = getOrCreateSlotLocked(targetIndex, toStart)
            targetSlot.activeReaders++
            schedulePrefetchLocked(targetIndex, windowEnd, toStart, toCancel)
            if (toCancel.isNotEmpty()) {
                toCancel.forEach { it.cancelled.set(true) }
                condition.signalAll()
            }
        }

        toCancel.forEach { it.cancelCall() }
        toStart.forEach { (slot, gen) -> submitSlotWorker(slot, gen) }
        return targetSlot
    }

    private fun schedulePrefetchLocked(
        targetIndex: Long,
        windowEnd: Long,
        toStart: MutableList<Pair<ChunkSlot, Int>>,
        toCancel: MutableList<ChunkSlot>,
    ) {
        var activeWorkers = countRunningLocked()
        var nextIdx = targetIndex + 1L
        while (nextIdx <= windowEnd && activeWorkers < parallelConnections && !downgraded.get()) {
            val existing = chunks[nextIdx]
            if (existing == null) {
                if (chunks.size >= maxCachedChunks) {
                    evictOneFarthestLocked(targetIndex, windowEnd, toCancel)
                }
                if (chunks.size < maxCachedChunks) {
                    getOrCreateSlotLocked(nextIdx, toStart)
                    activeWorkers++
                }
            } else if (existing.state == ChunkState.FAILED && existing.activeReaders == 0) {
                chunks.remove(nextIdx)
            }
            nextIdx++
        }
    }

    private fun evictOutsideWindowLocked(
        targetIndex: Long,
        windowEnd: Long,
        toCancel: MutableList<ChunkSlot>,
    ) {
        val keepBack = (targetIndex - 1L).coerceAtLeast(0L)
        val iter = chunks.entries.iterator()
        while (iter.hasNext()) {
            val (idx, slot) = iter.next()
            val outsideWindow = idx < keepBack || idx > windowEnd
            if (outsideWindow && slot.activeReaders == 0 &&
                (slot.state == ChunkState.LOADING || chunks.size > maxCachedChunks)
            ) {
                iter.remove()
                toCancel.add(slot)
            }
        }
    }

    private fun evictOneFarthestLocked(
        targetIndex: Long,
        windowEnd: Long,
        toCancel: MutableList<ChunkSlot>,
    ) {
        val candidate = chunks.entries
            .filter { (idx, slot) ->
                slot.activeReaders == 0 && (idx < targetIndex || idx > windowEnd)
            }
            .maxByOrNull { (idx, _) -> abs(idx - targetIndex) }
            ?: return
        chunks.remove(candidate.key)
        toCancel.add(candidate.value)
    }

    private fun getOrCreateSlotLocked(
        chunkIndex: Long,
        toStart: MutableList<Pair<ChunkSlot, Int>>,
    ): ChunkSlot {
        val existing = chunks[chunkIndex]
        if (existing != null && !existing.cancelled.get() && existing.state != ChunkState.FAILED) {
            return existing
        }
        val start = chunkIndex * chunkSize
        val expected = minOf(chunkSize, totalLength - start).toInt()
        val fresh = ChunkSlot(chunkIndex = chunkIndex, startOffset = start, expectedLength = expected)
        chunks[chunkIndex] = fresh
        toStart.add(fresh to fresh.generation)
        return fresh
    }

    private fun countRunningLocked(): Int =
        chunks.values.count { it.state == ChunkState.LOADING && !it.cancelled.get() }

    @Suppress("LongParameterList")
    private fun streamFromSlot(
        slot: ChunkSlot,
        chunkStart: Long,
        startInChunk: Int,
        lengthWanted: Int,
        output: OutputStream,
        firstWriteAlreadyDone: Boolean,
        onBeforeFirstWrite: (() -> Unit)?,
        onBytesStreamed: ((offset: Long, data: ByteArray, dataOffset: Int, len: Int) -> Unit)?,
    ): Boolean {
        var pos = startInChunk
        var firstWriteDone = firstWriteAlreadyDone
        val targetEnd = startInChunk + lengthWanted
        val hedgeTracker = HedgeTracker(SystemClock.elapsedRealtime(), slot.downloadedBytes)

        while (pos < targetEnd) {
            val snapshot = waitForSlotBytes(slot, pos, hedgeTracker)
            val buf = snapshot.buffer
            if (snapshot.available > pos && buf != null) {
                val toWrite = minOf(snapshot.available - pos, targetEnd - pos)
                if (!firstWriteDone) {
                    onBeforeFirstWrite?.invoke()
                    firstWriteDone = true
                }
                output.write(buf, pos, toWrite)
                onBytesStreamed?.invoke(chunkStart + pos, buf, pos, toWrite)
                pos += toWrite
                hedgeTracker.reset(SystemClock.elapsedRealtime(), snapshot.available)
            } else {
                val failure = snapshot.failure ?: IOException(
                    if (snapshot.state == ChunkState.FAILED) {
                        "Chunk ${slot.chunkIndex} download failed"
                    } else {
                        "Unexpected EOF in chunk ${slot.chunkIndex} at $pos/$targetEnd"
                    },
                )
                throw failure
            }
        }
        return firstWriteDone
    }

    private fun waitForSlotBytes(slot: ChunkSlot, pos: Int, tracker: HedgeTracker): SlotSnapshot {
        while (true) {
            var hedgeCallToCancel: Call? = null
            var hedgeWorkerGen: Int? = null
            var result: SlotSnapshot? = null

            lock.withLock {
                if (closed.get() || slot.cancelled.get()) {
                    throw IOException("Parallel chunk ${slot.chunkIndex} cancelled")
                }
                val available = slot.downloadedBytes
                val state = slot.state
                if (available > pos || state != ChunkState.LOADING) {
                    result = SlotSnapshot(available, state, slot.buffer, slot.failure)
                } else {
                    try {
                        condition.await(CHUNK_WAIT_POLL_MS, TimeUnit.MILLISECONDS)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("Interrupted waiting for chunk ${slot.chunkIndex}")
                            .apply { initCause(interrupted) }
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (shouldHedgeStalledSlot(slot, now, tracker)) {
                        tracker.reset(now, slot.downloadedBytes)
                        slot.hedgeCount++
                        slot.generation++
                        hedgeWorkerGen = slot.generation
                        hedgeCallToCancel = slot.activeCall.getAndSet(null)
                        slot.startedAtMs = now
                    } else if (now - tracker.lastCheckTimeMs >= HEDGE_WINDOW_MS) {
                        tracker.reset(now, slot.downloadedBytes)
                    }
                }
            }

            val nextHedgeGen = hedgeWorkerGen
            if (nextHedgeGen != null) {
                hedgeCallToCancel?.cancel()
                Log.d(CHUNK_STORE_TAG, "Hedging stalled chunk ${slot.chunkIndex} (attempt ${slot.hedgeCount})")
                submitSlotWorker(slot, nextHedgeGen)
            }
            val readySnapshot = result
            if (readySnapshot != null) return readySnapshot
        }
    }

    private fun shouldHedgeStalledSlot(slot: ChunkSlot, nowMs: Long, tracker: HedgeTracker): Boolean {
        if (slot.state != ChunkState.LOADING || slot.cancelled.get() || slot.hedgeCount >= HEDGE_MAX_RESTARTS) {
            return false
        }
        if (nowMs < rateLimitUntilMs.get()) return false
        if (nowMs - slot.startedAtMs < HEDGE_MIN_OPEN_MS) return false
        val windowMs = nowMs - tracker.lastCheckTimeMs
        if (windowMs < HEDGE_WINDOW_MS) return false
        val deltaBytes = (slot.downloadedBytes - tracker.lastCheckBytes).coerceAtLeast(0).toLong()
        return (deltaBytes * MILLIS_PER_SECOND / windowMs) < HEDGE_STALL_RATE_BPS
    }

    private fun submitSlotWorker(slot: ChunkSlot, workerGen: Int) {
        HttpParallelExecutor.pool.execute {
            runSlotWorker(slot, workerGen)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runSlotWorker(slot: ChunkSlot, workerGen: Int) {
        var settled = false
        try {
            waitForRateLimitIfNeeded(slot, workerGen)
            if (isSlotStale(slot, workerGen)) {
                settled = true
                return
            }
            val resumeFrom = lock.withLock {
                slot.startedAtMs = SystemClock.elapsedRealtime()
                slot.downloadedBytes
            }
            if (resumeFrom >= slot.expectedLength) {
                markSlotComplete(slot, workerGen)
                settled = true
                return
            }
            fetchAndReadChunk(slot, workerGen, resumeFrom)
            settled = true
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            val wrapped = InterruptedIOException("Chunk worker interrupted").apply { initCause(interrupted) }
            markSlotFailed(slot, workerGen, wrapped)
            settled = true
        } catch (error: IOException) {
            if (!isSlotStale(slot, workerGen)) markSlotFailed(slot, workerGen, error)
            settled = true
        } catch (error: RuntimeException) {
            if (!isSlotStale(slot, workerGen)) {
                val msg = "Chunk worker error: ${error.javaClass.simpleName}"
                markSlotFailed(slot, workerGen, IOException(msg, error))
            }
            settled = true
        } finally {
            if (!settled && !isSlotStale(slot, workerGen)) {
                markSlotFailed(slot, workerGen, IOException("Chunk ${slot.chunkIndex} worker aborted"))
            }
        }
    }

    private fun fetchAndReadChunk(slot: ChunkSlot, workerGen: Int, resumeFrom: Int) {
        val rangeStart = slot.startOffset + resumeFrom
        val rangeEnd = slot.startOffset + slot.expectedLength - 1L
        val result = openRange(
            "bytes=$rangeStart-$rangeEnd",
            { call -> registerSlotCall(slot, workerGen, call) },
            { isSlotStale(slot, workerGen) },
        )
        result.response.use { response ->
            when {
                isSlotStale(slot, workerGen) -> Unit
                response.code == HTTP_TOO_MANY_REQUESTS || response.code == HTTP_SERVICE_UNAVAILABLE ->
                    handleRateLimit(slot, workerGen, response.header("Retry-After"))
                !isValidPartialRangeResponse(response, rangeStart) -> {
                    triggerDowngrade("Server returned invalid range HTTP ${response.code}")
                    markSlotFailed(slot, workerGen, IOException("Parallel range rejected (HTTP ${response.code})"))
                }
                else -> readChunkBody(slot, workerGen, response.body.byteStream(), resumeFrom)
            }
        }
    }

    private fun registerSlotCall(slot: ChunkSlot, workerGen: Int, call: Call) {
        val shouldCancel = lock.withLock {
            if (isSlotStaleLocked(slot, workerGen)) {
                true
            } else {
                slot.activeCall.set(call)
                false
            }
        }
        if (shouldCancel) call.cancel()
    }

    private fun isValidPartialRangeResponse(response: Response, expectedStart: Long): Boolean {
        if (response.code != HTTP_PARTIAL_CONTENT) return false
        val contentRange = response.header("Content-Range")?.trim() ?: return true
        return contentRange.startsWith("bytes $expectedStart-", ignoreCase = true)
    }

    private fun readChunkBody(
        slot: ChunkSlot,
        workerGen: Int,
        input: InputStream,
        initialOffset: Int,
    ) {
        var offset = initialOffset
        val temp = ByteArray(CHUNK_COPY_BUFFER_BYTES)
        var reachedEof = false
        while (!reachedEof && offset < slot.expectedLength && !isSlotStale(slot, workerGen)) {
            val maxRead = minOf(temp.size, slot.expectedLength - offset)
            val read = input.read(temp, 0, maxRead)
            if (read < 0) {
                reachedEof = true
            } else if (read > 0) {
                if (!commitChunkBytes(slot, workerGen, temp, offset, read)) return
                offset += read
            }
        }
        if (isSlotStale(slot, workerGen)) return
        if (offset >= slot.expectedLength) {
            markSlotComplete(slot, workerGen)
        } else {
            val msg = "Truncated chunk ${slot.chunkIndex} ($offset/${slot.expectedLength})"
            markSlotFailed(slot, workerGen, IOException(msg))
        }
    }

    private fun commitChunkBytes(
        slot: ChunkSlot,
        workerGen: Int,
        src: ByteArray,
        offset: Int,
        length: Int,
    ): Boolean {
        val targetBuffer = slot.buffer ?: ByteArray(slot.expectedLength)
        return lock.withLock {
            if (isSlotStaleLocked(slot, workerGen) || offset != slot.downloadedBytes) {
                false
            } else {
                val buf = slot.buffer ?: targetBuffer.also { slot.buffer = it }
                System.arraycopy(src, 0, buf, offset, length)
                slot.downloadedBytes = offset + length
                condition.signalAll()
                true
            }
        }
    }

    private fun handleRateLimit(slot: ChunkSlot, workerGen: Int, retryAfterHeader: String?) {
        val backoffMs = PlaybackHttpClient.parseRetryAfterMs(retryAfterHeader) ?: DEFAULT_RETRY_AFTER_MS
        val hits = rateLimitHits.incrementAndGet()
        val targetUntil = SystemClock.elapsedRealtime() + backoffMs
        rateLimitUntilMs.accumulateAndGet(targetUntil, ::maxOf)
        if (hits >= MAX_RATE_LIMIT_HITS_BEFORE_DOWNGRADE) {
            triggerDowngrade("Rate limited ($hits hits, Retry-After=${backoffMs}ms)")
            markSlotFailed(slot, workerGen, IOException("Rate limited in parallel range mode"))
            return
        }
        val nextGen = lock.withLock {
            if (isSlotStaleLocked(slot, workerGen)) {
                null
            } else {
                slot.generation++
                slot.generation
            }
        } ?: return
        submitSlotWorker(slot, nextGen)
    }

    private fun waitForRateLimitIfNeeded(slot: ChunkSlot, workerGen: Int) {
        while (!isSlotStale(slot, workerGen)) {
            val remaining = rateLimitUntilMs.get() - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return
            lock.withLock {
                if (!isSlotStaleLocked(slot, workerGen)) {
                    condition.await(minOf(remaining, CHUNK_WAIT_POLL_MS), TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    private fun triggerDowngrade(reason: String) {
        if (downgraded.compareAndSet(false, true)) {
            Log.w(CHUNK_STORE_TAG, "Downgrading parallel streaming to single connection: $reason")
            onDowngrade(reason)
        }
    }

    private fun isSlotStale(slot: ChunkSlot, workerGen: Int): Boolean =
        lock.withLock { isSlotStaleLocked(slot, workerGen) }

    private fun isSlotStaleLocked(slot: ChunkSlot, workerGen: Int): Boolean =
        closed.get() || slot.cancelled.get() || slot.generation != workerGen

    private fun markSlotComplete(slot: ChunkSlot, workerGen: Int) {
        lock.withLock {
            if (!isSlotStaleLocked(slot, workerGen)) {
                slot.state = ChunkState.COMPLETE
                slot.activeCall.set(null)
                condition.signalAll()
            }
        }
    }

    private fun markSlotFailed(slot: ChunkSlot, workerGen: Int, error: IOException) {
        lock.withLock {
            if (!isSlotStaleLocked(slot, workerGen)) {
                slot.failure = error
                slot.state = ChunkState.FAILED
                slot.activeCall.set(null)
                condition.signalAll()
            }
        }
    }

    private enum class ChunkState { LOADING, COMPLETE, FAILED }

    private class HedgeTracker(var lastCheckTimeMs: Long, var lastCheckBytes: Int) {
        fun reset(timeMs: Long, bytes: Int) {
            lastCheckTimeMs = timeMs
            lastCheckBytes = bytes
        }
    }

    private data class SlotSnapshot(
        val available: Int,
        val state: ChunkState,
        val buffer: ByteArray?,
        val failure: IOException?,
    )

    private class ChunkSlot(
        val chunkIndex: Long,
        val startOffset: Long,
        val expectedLength: Int,
    ) {
        val cancelled = AtomicBoolean(false)
        val activeCall = AtomicReference<Call?>(null)
        @Volatile var buffer: ByteArray? = null
        @Volatile var downloadedBytes: Int = 0
        @Volatile var state: ChunkState = ChunkState.LOADING
        @Volatile var failure: IOException? = null
        @Volatile var startedAtMs: Long = SystemClock.elapsedRealtime()
        var activeReaders: Int = 0
        var generation: Int = 0
        var hedgeCount: Int = 0

        fun cancelCall() {
            activeCall.getAndSet(null)?.cancel()
        }
    }
}

internal object HttpParallelExecutor {
    private val threadSeq = AtomicInteger(1)
    val pool: ExecutorService = Executors.newFixedThreadPool(MAX_CONCURRENT_CHUNK_WORKERS) { runnable ->
        Thread(runnable, "mpvNova-http-chunk-${threadSeq.getAndIncrement()}").apply {
            isDaemon = true
        }
    }
}
