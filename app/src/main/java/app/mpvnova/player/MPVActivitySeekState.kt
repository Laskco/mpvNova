package app.mpvnova.player

private const val MANUAL_SEEK_EOF_GUARD_MS = 500L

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
    skipSegments.cancelOutroEofFinish(eventUiHandler)
    val durationMs = psc.duration.coerceAtLeast(0L)
    when {
        positionMs <= 0L -> {
            // Exact zero can leave some files parked before their first decodable frame.
            // Let mpv resolve the playable start boundary through its normal keyframe seek path.
            mpvCommandFireAndForget("no-osd", "seek", "0", "absolute+keyframes")
        }
        durationMs > MANUAL_SEEK_EOF_GUARD_MS && positionMs >= durationMs - MANUAL_SEEK_EOF_GUARD_MS -> {
            // Clamp slightly inside duration so scrubbing to the end never seeks past EOF,
            // and never jump backwards if playback is already inside the final 500ms.
            val safePositionMs = durationMs - MANUAL_SEEK_EOF_GUARD_MS
            if (psc.position < safePositionMs) {
                mpvSetPropertyAsync("time-pos", safePositionMs / MPV_MILLIS_PER_SECOND_DOUBLE)
            }
        }
        else -> {
            mpvSetPropertyAsync("time-pos", positionMs / MPV_MILLIS_PER_SECOND_DOUBLE)
        }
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
