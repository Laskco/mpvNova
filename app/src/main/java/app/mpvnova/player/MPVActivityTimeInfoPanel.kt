package app.mpvnova.player

import android.view.View

internal fun MPVActivity.markPlaybackEnded() {
    playbackSession.playbackEnded = true
    eventUiHandler.post {
        binding.timeInfoPanel.setVisibilityIfChanged(View.GONE)
        binding.playerTitleOverlay.setVisibilityIfChanged(View.GONE)
        syncPlayerTitleCombinedPanel()
        clockHandler.removeCallbacks(clockRunnable)
    }
}

internal fun MPVActivity.shouldShowClockWhileControlsHidden(): Boolean {
    return !playbackSession.playbackEnded &&
        !isStatsOverlayVisible() &&
        showClockOnPause &&
        psc.pause &&
        !decoderFallback.hi10pFallbackResumeAfter
}

internal fun MPVActivity.refreshTimeInfoPanelVisibility() {
    if (overlayChrome.hasOpenDialog && !playerTextStylePreviewActive) {
        binding.timeInfoPanel.setVisibilityIfChanged(View.GONE)
        syncPlayerTitleCombinedPanel()
        clockHandler.removeCallbacks(clockRunnable)
        return
    }
    val shouldShow = shouldShowTimeInfoPanel()
    val wasVisible = binding.timeInfoPanel.visibility == View.VISIBLE
    var alphaChanged = false
    if (shouldShow) {
        val timeAlphaChanged = cancelChromeFadeIfActive(binding.timeInfoPanel)
        val surfaceAlphaChanged = playerTitleCombinedSurface()?.let(::cancelChromeFadeIfActive) == true
        alphaChanged = timeAlphaChanged || surfaceAlphaChanged
        updateClockInfo(force = !wasVisible)
    }
    binding.timeInfoPanel.setVisibilityIfChanged(if (shouldShow) View.VISIBLE else View.GONE)
    if (shouldShow != wasVisible || alphaChanged) {
        syncPlayerTitleCombinedPanel()
    }
    if (shouldShow != wasVisible && hasActivePlayerToast()) {
        updatePlayerToastPlacement()
        if (shouldShow) {
            binding.timeInfoPanel.post { updatePlayerToastPlacement() }
        }
    }
    clockHandler.removeCallbacks(clockRunnable)
    if (shouldShow) {
        val now = System.currentTimeMillis()
        val delay = CLOCK_TICK_INTERVAL_MS - (now % CLOCK_TICK_INTERVAL_MS)
        clockHandler.postDelayed(clockRunnable, delay)
    }
}

private fun MPVActivity.shouldShowTimeInfoPanel(): Boolean {
    if (playbackSession.playbackEnded || inPictureInPicture() || isStatsOverlayVisible()) return false
    return (binding.controls.visibility == View.VISIBLE && showClockOverlay) ||
        shouldShowClockWhileControlsHidden()
}

internal fun MPVActivity.isStatsOverlayVisible(): Boolean =
    statsFPS || activeStatsPage in STATS_PAGE_FIRST..STATS_PAGE_LAST
