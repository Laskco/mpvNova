package app.mpvnova.player.network

import android.util.Log
import okhttp3.Call
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val RECONNECT_TAG = "HttpAccelReconnect"
private const val RECONNECT_COPY_BUFFER_BYTES = 64 * 1024
private const val MAX_MIDSTREAM_RECONNECTS = 3
private const val MAX_CONSECUTIVE_CAPPED_CHUNKS = 4096
private const val RECONNECT_RESET_BYTES = 1024L * 1024L
private const val HTTP_NOT_FOUND = 404
private const val HTTP_GONE = 410
private val RECONNECT_BACKOFF_MS = longArrayOf(200L, 500L, 1_000L)

internal class HttpMidStreamReconnector(
    private val closed: AtomicBoolean,
    private val digestAuthRequired: AtomicBoolean,
    private val totalLengthProvider: () -> Long,
    private val onClearPinnedUrl: () -> Unit,
    private val openRange: (rangeHeader: String, activeCall: AtomicReference<Call?>) -> PlaybackHttpResult,
    private val onHeaderCaptured: (ByteArray) -> Unit,
) {
    private val lock = ReentrantLock()
    private val condition = lock.newCondition()

    fun signalClosed() {
        lock.withLock { condition.signalAll() }
    }

    fun copyUpstreamToOutput(
        input: InputStream,
        progress: StreamProgress,
        capture: EdgeCaptureState?,
        activeCall: AtomicReference<Call?>,
        output: OutputStream,
    ): IOException? {
        val buffer = ByteArray(RECONNECT_COPY_BUFFER_BYTES)
        var done = false
        while (!done) {
            val maxRead = if (progress.remaining >= 0L) {
                minOf(buffer.size.toLong(), progress.remaining).toInt()
            } else {
                buffer.size
            }
            val read = try {
                if (maxRead > 0) input.read(buffer, 0, maxRead) else -1
            } catch (upstreamError: IOException) {
                return upstreamError
            }
            if (read < 0) {
                done = true
            } else if (read > 0) {
                capture?.append(buffer, read, onHeaderCaptured)
                writeOrThrowClient(output, buffer, read, activeCall)
                progress.advance(read)
            }
        }
        return null
    }

    fun flushOrThrowClient(output: OutputStream, activeCall: AtomicReference<Call?>) {
        try {
            output.flush()
        } catch (writeError: IOException) {
            activeCall.get()?.cancel()
            throw ClientWriteException(writeError)
        }
    }

    @Suppress("LongParameterList")
    fun streamRemainderWithReconnect(
        initialOffset: Long,
        initialRemaining: Long,
        requestedEnd: Long,
        activeCall: AtomicReference<Call?>,
        output: OutputStream,
        capture: EdgeCaptureState? = null,
        initialAttemptIsRetry: Boolean = false,
    ) {
        val progress = StreamProgress(currentOffset = initialOffset, remaining = initialRemaining)
        var consecutiveRetries = if (initialAttemptIsRetry) 1 else 0
        var cappedChunks = 0
        var lastError: IOException? = null
        while (!closed.get() && !digestAuthRequired.get()) {
            if (consecutiveRetries > MAX_MIDSTREAM_RECONNECTS) {
                val msg = "Exceeded mid-stream reconnect retries at offset ${progress.currentOffset}"
                throw lastError ?: IOException(msg)
            }
            prepareRetryIfNeeded(consecutiveRetries, progress.currentOffset)
            val attempt = attemptResumeStream(progress, requestedEnd, capture, activeCall, output)
            if (attempt.error == null && progress.remaining <= 0L) {
                flushOrThrowClient(output, activeCall)
                return
            }
            if (attempt.cleanCappedChunk && cappedChunks < MAX_CONSECUTIVE_CAPPED_CHUNKS) {
                cappedChunks++
                consecutiveRetries = 0
                lastError = null
            } else {
                cappedChunks = 0
                consecutiveRetries = if (attempt.streamedBytes >= RECONNECT_RESET_BYTES) 1 else consecutiveRetries + 1
                lastError = attempt.error ?: IOException("Truncated resumed stream at offset ${progress.currentOffset}")
            }
        }
        throw lastError ?: IOException("Session closed during mid-stream reconnect")
    }

    private fun prepareRetryIfNeeded(consecutiveRetries: Int, currentOffset: Long) {
        if (consecutiveRetries <= 0) return
        val backoffIdx = (consecutiveRetries - 1).coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)
        val delayMs = RECONNECT_BACKOFF_MS[backoffIdx]
        Log.w(RECONNECT_TAG, "Mid-stream reconnect #$consecutiveRetries at $currentOffset (backoff=${delayMs}ms)")
        awaitBackoff(delayMs)
        if (closed.get()) throw IOException("Session closed during mid-stream reconnect")
        onClearPinnedUrl()
    }

    private fun attemptResumeStream(
        progress: StreamProgress,
        requestedEnd: Long,
        capture: EdgeCaptureState?,
        activeCall: AtomicReference<Call?>,
        output: OutputStream,
    ): ResumeAttemptResult {
        val rangeHeader = if (requestedEnd >= progress.currentOffset) {
            "bytes=${progress.currentOffset}-$requestedEnd"
        } else {
            "bytes=${progress.currentOffset}-"
        }
        val bytesBefore = progress.totalStreamed
        return try {
            val result = openRange(rangeHeader, activeCall)
            result.response.use { resumed ->
                validateResumedResponse(resumed, progress.currentOffset)
                val advertisedLen = resumed.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                val err = copyUpstreamToOutput(resumed.body.byteStream(), progress, capture, activeCall, output)
                val streamedNow = progress.totalStreamed - bytesBefore
                val cleanCapped = err == null &&
                    streamedNow > 0L &&
                    advertisedLen > 0L &&
                    streamedNow == advertisedLen &&
                    progress.remaining > 0L
                ResumeAttemptResult(err, streamedNow, cleanCapped)
            }
        } catch (clientError: ClientWriteException) {
            throw clientError
        } catch (terminal: TerminalResumeException) {
            activeCall.get()?.cancel()
            throw terminal.ioCause
        } catch (upstreamError: IOException) {
            activeCall.get()?.cancel()
            ResumeAttemptResult(upstreamError, progress.totalStreamed - bytesBefore, cleanCappedChunk = false)
        }
    }

    private fun validateResumedResponse(response: Response, expectedOffset: Long) {
        val isTerminal = response.code == ACCEL_HTTP_RANGE_NOT_SATISFIABLE ||
            response.code == HTTP_NOT_FOUND ||
            response.code == HTTP_GONE
        if (isTerminal) {
            throw TerminalResumeException(IOException("Terminal resume HTTP ${response.code} at $expectedOffset"))
        }
        if (!isValidResumeResponse(response, expectedOffset)) {
            throw IOException("Invalid resume HTTP ${response.code} for offset $expectedOffset")
        }
    }

    private fun isValidResumeResponse(response: Response, expectedOffset: Long): Boolean {
        if (response.code != ACCEL_HTTP_PARTIAL || isGzipEncoding(response)) return false
        val actualStart = extractContentRangeStart(response) ?: return false
        if (actualStart != expectedOffset) return false
        val expectedTotal = totalLengthProvider()
        val actualTotal = extractContentRangeTotal(response)
        return expectedTotal <= 0L || actualTotal == null || actualTotal == expectedTotal
    }

    private fun awaitBackoff(delayMs: Long) {
        lock.withLock {
            if (closed.get()) return
            try {
                condition.await(delayMs, TimeUnit.MILLISECONDS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted during mid-stream reconnect").apply { initCause(interrupted) }
            }
        }
    }

    private fun writeOrThrowClient(
        output: OutputStream,
        buffer: ByteArray,
        read: Int,
        activeCall: AtomicReference<Call?>,
    ) {
        try {
            output.write(buffer, 0, read)
        } catch (writeError: IOException) {
            activeCall.get()?.cancel()
            throw ClientWriteException(writeError)
        }
    }

    private data class ResumeAttemptResult(
        val error: IOException?,
        val streamedBytes: Long,
        val cleanCappedChunk: Boolean,
    )

    private class TerminalResumeException(val ioCause: IOException) : IOException(ioCause)

    internal class StreamProgress(
        var currentOffset: Long,
        var remaining: Long,
    ) {
        var totalStreamed: Long = 0L
            private set

        fun advance(bytes: Int) {
            totalStreamed += bytes
            if (currentOffset >= 0L) currentOffset += bytes
            if (remaining > 0L) remaining = (remaining - bytes).coerceAtLeast(0L)
        }
    }

    internal class ClientWriteException(val ioCause: IOException) : IOException(ioCause)
}
