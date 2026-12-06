package app.mpvnova.player

internal fun MPVActivity.initTouchGestures() {
    touchController = PlayerTouchController(this)
}

internal fun MPVActivity.currentPlaybackPositionForTouch(): Long {
    return (pendingDpadSeekPreviewMs ?: pendingSeekbarSeekMs ?: psc.position).coerceAtLeast(0L)
}

internal fun MPVActivity.seekByTouch(deltaMs: Long) {
    val durationMs = psc.duration.coerceAtLeast(0L)
    if (durationMs <= 0L) return
    val target = (currentPlaybackPositionForTouch() + deltaMs).coerceIn(0L, durationMs)
    commitTouchSeek(target)
    showMinimalSeekOverlay()
}

internal fun MPVActivity.previewSeekTo(positionMs: Long) {
    val durationMs = psc.duration.coerceAtLeast(0L)
    if (durationMs <= 0L) return
    val target = positionMs.coerceIn(0L, durationMs)
    pendingDpadSeekPreviewMs = target
    pendingSeekbarSeekMs = target
    updatePlaybackTimeline(target, forceTextUpdate = true)
    showMinimalSeekOverlay()
}

internal fun MPVActivity.commitTouchSeek(positionMs: Long) {
    val durationMs = psc.duration.coerceAtLeast(0L)
    if (durationMs <= 0L) return
    val target = positionMs.coerceIn(0L, durationMs)
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    pendingSeekbarSeekMs = null
    pendingDpadSeekPreviewMs = null
    lastDpadSeekApplyMs = 0L
    lastAppliedSeekMs = target
    applyPlaybackSeek(target)
    updatePlaybackTimeline(target, forceTextUpdate = true)
    showMinimalSeekOverlay()
}
