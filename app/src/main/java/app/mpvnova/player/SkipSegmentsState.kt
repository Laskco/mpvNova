package app.mpvnova.player

import android.os.Handler

internal class SkipSegmentsState(
    onAutoHideSkipButton: () -> Unit,
) {
    @Volatile
    var hasActiveSegments = false
    @Volatile
    var playbackReady = false
    var hasExternalSegments = false
    var introDbEnabled = true

    // Intro/outro skip segments passed by the launching app (e.g. Nuvio), plus handled and
    // rewind-rearmed state so replaying a segment offers the button instead of auto-skipping again.
    var segments: List<SkipSegment> = emptyList()
    val autoSkippedKeys = HashSet<String>()
    val rewoundKeys = HashSet<String>()
    val dismissedKeys = HashSet<String>()
    val autoHiddenKeys = HashSet<String>()
    var lastPlaybackPositionSec = Double.NaN

    var modes = readSegmentSkipModes(emptyMap<String, Any>())
    var buttonDisplayMode = SkipButtonDisplayMode.SEGMENT
    // The segment the Skip button is currently prompting for (null = button hidden).
    var currentButtonSegment: SkipSegment? = null

    val autoHideRunnable = Runnable { onAutoHideSkipButton() }
    var autoHideDelayMs: Long? = null
    private var pendingOutroEofFinish: Runnable? = null
    private var pendingOutroEofSegmentKey: String? = null

    fun resetForNewFile() {
        playbackReady = false
        hasExternalSegments = false
        resetDynamicSegments()
    }

    fun resetDynamicSegments() {
        segments = emptyList()
        hasActiveSegments = false
        autoSkippedKeys.clear()
        rewoundKeys.clear()
        dismissedKeys.clear()
        autoHiddenKeys.clear()
        lastPlaybackPositionSec = Double.NaN
    }

    fun syncHasActiveSegments() {
        hasActiveSegments = segments.any { it.mode(modes) != SkipSegmentsMode.OFF }
    }

    fun isHandledWithoutRewind(key: String): Boolean =
        key in autoSkippedKeys && key !in rewoundKeys

    fun shouldShowButtonFor(key: String, controlsVisible: Boolean): Boolean =
        !isHandledWithoutRewind(key) &&
            (controlsVisible || (key !in dismissedKeys && key !in autoHiddenKeys))

    fun markSkipped(key: String) {
        autoSkippedKeys.add(key)
        rewoundKeys.remove(key)
    }

    fun markRewound(key: String) {
        rewoundKeys.add(key)
        dismissedKeys.remove(key)
        autoHiddenKeys.remove(key)
    }

    fun clearPromptDismissals(key: String) {
        dismissedKeys.remove(key)
        autoHiddenKeys.remove(key)
    }

    fun scheduleAutoHide(handler: Handler, delayMs: Long, hideAtMs: Long) {
        cancelAutoHide(handler)
        autoHideDelayMs = delayMs
        handler.postAtTime(autoHideRunnable, hideAtMs)
    }

    fun cancelAutoHide(handler: Handler) {
        handler.removeCallbacks(autoHideRunnable)
        autoHideDelayMs = null
    }

    @Synchronized
    fun hasPendingOutroEofFinish(): Boolean = pendingOutroEofFinish != null

    @Synchronized
    fun scheduleOutroEofFinish(
        handler: Handler,
        segmentKey: String,
        delayMs: Long,
        action: () -> Unit,
    ) {
        cancelOutroEofFinish(handler)
        val runnable = object : Runnable {
            override fun run() {
                val active = synchronized(this@SkipSegmentsState) {
                    if (pendingOutroEofFinish === this) {
                        pendingOutroEofFinish = null
                        pendingOutroEofSegmentKey = null
                        true
                    } else {
                        false
                    }
                }
                if (active) action()
            }
        }
        pendingOutroEofFinish = runnable
        pendingOutroEofSegmentKey = segmentKey
        handler.postDelayed(runnable, delayMs)
    }

    @Synchronized
    fun cancelOutroEofFinish(handler: Handler): String? {
        pendingOutroEofFinish?.let(handler::removeCallbacks)
        pendingOutroEofFinish = null
        val canceledKey = pendingOutroEofSegmentKey
        pendingOutroEofSegmentKey = null
        return canceledKey
    }

    fun onDestroy(handler: Handler) {
        cancelAutoHide(handler)
        cancelOutroEofFinish(handler)
        currentButtonSegment = null
        hasActiveSegments = false
        playbackReady = false
    }
}
