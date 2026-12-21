package app.mpvnova.player

import android.graphics.Color
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

// A translucent grey scrim so the paused frame stays faintly visible underneath.
private const val SCREENSAVER_DIM_SCRIM_COLOR = 0xE6101010.toInt()
private const val SCREENSAVER_CLOCK_Z_DP = 8f

// Subtle CRT brightness flicker on the scanline pass.
private const val CRT_FLICKER_BASE_ALPHA = 0.85f
private const val CRT_FLICKER_AMPLITUDE = 0.06f
private const val CRT_FLICKER_HZ = 1.6f
private const val CRT_FLICKER_ALPHA_EPSILON = 0.004f

// Gentle sine flicker on the scanline layer so the CRT look "breathes" a little.
internal fun MPVActivity.flickerScreensaverCrt(frameTimeNanos: Long) {
    val scanlines = screensaver.overlayBinding?.screensaverScanlines ?: return
    val t = frameTimeNanos / 1_000_000_000.0
    val wobble = sin(t * 2.0 * PI * CRT_FLICKER_HZ).toFloat() * CRT_FLICKER_AMPLITUDE
    val newAlpha = (CRT_FLICKER_BASE_ALPHA + wobble).coerceIn(0f, 1f)
    if (abs(scanlines.alpha - newAlpha) >= CRT_FLICKER_ALPHA_EPSILON) {
        scanlines.alpha = newAlpha
    }
}

internal fun MPVActivity.startDimScreensaver() {
    val screensaverUi = ensureScreensaverOverlayBinding()
    val overlay = screensaverUi.screensaverOverlay
    screensaverUi.screensaverLogo.setVisibilityIfChanged(View.GONE)
    screensaverUi.screensaverScanlines.setVisibilityIfChanged(View.GONE)
    screensaverUi.screensaverVignette.setVisibilityIfChanged(View.GONE)
    overlay.setBackgroundColor(SCREENSAVER_DIM_SCRIM_COLOR)
    raiseDimClock()
    overlay.alpha = 0f
    overlay.setVisibilityIfChanged(View.VISIBLE)
    overlay.animate().alpha(1f).setDuration(SCREENSAVER_FADE_MS).start()
}

// Lift the clock panel above the scrim and keep it ticking, if the user shows the clock on pause.
private fun MPVActivity.raiseDimClock() {
    val canShowDimClock = !playbackSession.playbackEnded &&
        !isStatsOverlayVisible() &&
        showClockOnPause &&
        (psc.pause || screensaver.active) &&
        !decoderFallback.hi10pFallbackResumeAfter
    if (!canShowDimClock) return
    val panel = binding.timeInfoPanel
    panel.translationZ = Utils.convertDp(this, SCREENSAVER_CLOCK_Z_DP).toFloat()
    panel.animate().cancel()
    panel.alpha = 1f
    updateClockInfo(force = true)
    panel.setVisibilityIfChanged(View.VISIBLE)
    clockHandler.removeCallbacks(clockRunnable)
    clockHandler.post(clockRunnable)
}

// Undo the dim-mode overlay/clock changes so the next activation (any mode) is clean.
internal fun MPVActivity.teardownDimScreensaver() {
    binding.timeInfoPanel.translationZ = 0f
    val screensaverUi = screensaver.overlayBinding
    if (screensaverUi != null) {
        screensaverUi.screensaverLogo.setVisibilityIfChanged(View.VISIBLE)
        screensaverUi.screensaverScanlines.setVisibilityIfChanged(View.VISIBLE)
        screensaverUi.screensaverVignette.setVisibilityIfChanged(View.VISIBLE)
        screensaverUi.screensaverOverlay.setBackgroundColor(Color.BLACK)
    }
    refreshTimeInfoPanelVisibility()
}

internal fun MPVActivity.setScreensaverMode(mode: ScreensaverMode) {
    screensaver.mode = mode
    androidx.preference.PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
        .putString("screensaver_mode", mode.pref).apply()
    refreshDrawerRowsIfVisible(DrawerTab.INTERFACE)
    if (screensaver.active) wakeFromScreensaver() else noteScreensaverActivity()
}
