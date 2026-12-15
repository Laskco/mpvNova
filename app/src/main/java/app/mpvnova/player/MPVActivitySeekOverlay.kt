package app.mpvnova.player

import android.view.KeyEvent
import android.view.View

// ◀/▶ from the hidden state. Minimal-seekbar shows just the slim bar, hide-controls
// shows nothing, and the default opens the full controls.
internal fun MPVActivity.seekFromHiddenControls(ev: KeyEvent) {
    when {
        !playerUiCustomization.seekbarVisible || minimalSeekbarWhileSeeking -> {
            seekPlaybackFromDpad(seekDeltaFromDpadEvent(ev))
            showMinimalSeekOverlay()
        }
        hideControlsWhileSeeking -> seekPlaybackFromDpad(seekDeltaFromDpadEvent(ev))
        else -> {
            showControls()
            btnSelected = 0
            // No requestFocus — setDpadSelected drives the highlight; framework
            // focus would trigger window-wide traversal.
            updateSelectedDpadButton()
            seekPlaybackFromDpad(seekDeltaFromDpadEvent(ev))
        }
    }
}

internal fun MPVActivity.showMinimalSeekOverlay() {
    if (psc.duration <= 0L) return
    updateMinimalSeekOverlay(pendingDpadSeekPreviewMs ?: psc.position)
    fadeHandler.removeCallbacks(seekOverlayHideRunnable)
    val alreadyVisible = !seekOverlayFading &&
        binding.seekOverlay.visibility == View.VISIBLE &&
        binding.seekOverlay.alpha >= 1f
    if (!alreadyVisible) {
        seekOverlayFading = false
        binding.seekOverlay.animate().cancel()
        binding.seekOverlay.setVisibilityIfChanged(View.VISIBLE)
        syncTimelineOverlayVisible()
        if (binding.seekOverlay.alpha != 1f) binding.seekOverlay.alpha = 1f
        binding.seekOverlay.post { updatePlayerToastPlacement() }
    }
    fadeHandler.postDelayed(seekOverlayHideRunnable, SEEK_OVERLAY_VISIBLE_MS)
}

internal fun MPVActivity.updateMinimalSeekOverlay(positionMs: Long) {
    val durationMs = psc.duration.coerceAtLeast(0L)
    if (durationMs <= 0L)
        return
    val displayPositionMs = positionMs.coerceIn(0L, durationMs)
    binding.seekOverlayBar.setChapterGapMode(true)
    val nextProgress = (displayPositionMs * SEEK_OVERLAY_BAR_MAX / durationMs).toInt()
    if (seekbarPixelChanged(binding.seekOverlayBar, binding.seekOverlayBar.progress, nextProgress)) {
        binding.seekOverlayBar.progress = nextProgress
    }
    updatePlaybackBuffer()
    updateSeekOverlayReservedWidth(psc.durationSec)
    binding.seekOverlayTime.setTextIfChanged(
        "${Utils.prettyTime((displayPositionMs / MILLIS_PER_SECOND_LONG).toInt())} / " +
            Utils.prettyTime(psc.durationSec)
    )
}

internal fun MPVActivity.hideMinimalSeekOverlay() {
    fadeHandler.removeCallbacks(seekOverlayHideRunnable)
    seekOverlayFading = false
    if (binding.seekOverlay.visibility != View.GONE) {
        binding.seekOverlay.animate().cancel()
        binding.seekOverlay.visibility = View.GONE
        binding.seekOverlay.alpha = 0f
        updatePlayerToastPlacement()
        syncTimelineOverlayVisible()
    }
}
