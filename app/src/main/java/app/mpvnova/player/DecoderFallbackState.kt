package app.mpvnova.player

import android.os.Handler
import java.util.concurrent.atomic.AtomicBoolean

internal class DecoderFallbackState(
    onResync: () -> Unit,
    onResumeTimeout: () -> Unit,
) {
    val pendingHi10pFallbackResync = AtomicBoolean(false)
    @Volatile
    var hi10pFallbackResumeAfter = false
    @Volatile
    var hi10pFallbackSkipResyncSeek = false
    @Volatile
    var playbackRestartCount = 0L
    val hi10pFallbackResumeTimeoutRunnable = Runnable { onResumeTimeout() }
    val hi10pFallbackResyncRunnable = Runnable { onResync() }
    var sessionDecoderMode: String? = null
    var autoDecoderFallback = true
    var hi10pFallbackEnabled = isNvidiaShieldDevice()
    var hi10pFallbackTuning = MPVView.SHIELD_DECODER_FALLBACK_COPY
    var mpeg2SoftwareFallbackEnabled = isNvidiaShieldDevice()
    var mpeg4SoftwareFallbackEnabled = isNvidiaShieldDevice()
    var interlacedSoftwareFallbackEnabled = isNvidiaShieldDevice()
    var preferredDecoderMode = ""
    val gpuNextFallbackState = GpuNextFallbackState()
    @Volatile
    var automaticHi10pFallbackPath: String? = null
    @Volatile
    var lastProbedHttpInterlacedPath: String? = null

    fun clearPendingResync(
        handler: Handler,
        resumePlayback: Boolean = false,
        unpause: () -> Unit = {},
    ) {
        pendingHi10pFallbackResync.set(false)
        hi10pFallbackSkipResyncSeek = false
        val shouldResume = hi10pFallbackResumeAfter
        hi10pFallbackResumeAfter = false
        handler.removeCallbacks(hi10pFallbackResyncRunnable)
        handler.removeCallbacks(hi10pFallbackResumeTimeoutRunnable)
        if (resumePlayback && shouldResume) {
            unpause()
        }
    }

    fun onPlaybackRestart(handler: Handler) {
        playbackRestartCount++
        if (pendingHi10pFallbackResync.compareAndSet(true, false)) {
            handler.post(hi10pFallbackResyncRunnable)
        }
    }

    fun onStartFile(path: String?, handler: Handler, player: MPVView): Boolean {
        player.invalidateHi10pH264Cache()
        player.decoderState.implicitHi10pDefaultSoftwareActive = false
        player.decoderState.videoInterlaced = false
        lastProbedHttpInterlacedPath = null
        if (automaticHi10pFallbackPath != path) {
            player.decoderState.interlacedSoftwareFallbackActive = false
        }
        clearPendingResync(handler)
        val restoreAfterFailure = gpuNextFallbackState.shouldRestoreForFile(
            path,
            sessionDecoderMode,
            automaticHi10pFallbackPath,
        )
        gpuNextFallbackState.reset()
        return restoreAfterFailure
    }

    fun onPause(handler: Handler, resumePlayback: Boolean, unpause: () -> Unit) {
        clearPendingResync(handler, resumePlayback, unpause)
    }

    fun onDestroy(handler: Handler) {
        clearPendingResync(handler, resumePlayback = false)
        gpuNextFallbackState.reset()
    }
}
