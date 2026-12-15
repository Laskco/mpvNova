package app.mpvnova.player

private const val OUTRO_EOF_SCRUB_CANCEL_GUARD_MS = 1_000L

internal fun MPVActivity.synchronizeSegmentSeek(positionMs: Long) {
    // Replace any queued scrub with the skip destination; the native exact seek is already issued.
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    pendingSeekbarSeekMs = positionMs
    pendingDpadSeekPreviewMs = positionMs
    lastAppliedSeekMs = positionMs
    eventUiHandler.postDelayed(commitSeekbarSeekRunnable, DPAD_SEEK_DEBOUNCE_MS)
    setPlaybackSeekbarProgress(seekbarProgressFromMillis(positionMs))
    updatePlaybackTimeline(positionMs, forceTextUpdate = true)
    updateMinimalSeekOverlay(positionMs)
}

internal fun MPVActivity.previewSegmentSkipToEnd(durationMs: Long) {
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    pendingSeekbarSeekMs = null
    pendingDpadSeekPreviewMs = durationMs
    setPlaybackSeekbarProgress(seekbarProgressFromMillis(durationMs))
    updatePlaybackTimeline(durationMs, forceTextUpdate = true)
    updateMinimalSeekOverlay(durationMs)
}

internal fun MPVActivity.applyPlaybackSeek(positionMs: Long) {
    val durationMs = psc.duration.coerceAtLeast(0L)
    if (skipSegments.hasPendingOutroEofFinish()) {
        val nearEnd = durationMs > 0L && positionMs >= durationMs - OUTRO_EOF_SCRUB_CANCEL_GUARD_MS
        if (nearEnd) {
            // Keep an armed outro-EOF finish running when scrubbing forward to the end.
            previewSegmentSkipToEnd(durationMs)
            return
        }
        skipSegments.cancelOutroEofFinish(eventUiHandler)?.let { canceledKey ->
            skipSegments.autoSkippedKeys.remove(canceledKey)
        }
    }
    if (positionMs == 0L) {
        // Exact zero can leave some files parked before their first decodable frame.
        // Let mpv resolve the playable start boundary through its normal keyframe seek path.
        mpvCommand(arrayOf("seek", "0", "absolute+keyframes"))
    } else {
        player.timePos = positionMs / MPV_MILLIS_PER_SECOND_DOUBLE
    }
}

internal fun MPVActivity.resetPlaybackSeekState() {
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    skipSegments.cancelOutroEofFinish(eventUiHandler)
    userIsOperatingSeekbar = false
    pendingSeekbarSeekMs = null
    pendingDpadSeekPreviewMs = null
    lastDpadSeekApplyMs = 0L
    lastAppliedSeekMs = Long.MIN_VALUE
    firstPlaybackRestartMs = 0L
}
