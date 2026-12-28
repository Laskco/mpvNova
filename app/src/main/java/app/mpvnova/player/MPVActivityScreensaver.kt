package app.mpvnova.player

import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.updateLayoutParams
import app.mpvnova.player.databinding.PlayerScreensaverOverlayBinding
import kotlin.random.Random

// A DVD-screensaver style bouncing logo shown over a black overlay after the video
// has been paused and idle for the configured timeout. Paused-only, so the (idle)
// decoder is never starved by the animation. A faint scanline + vignette pass over
// the overlay gives it an old-CRT look.

private const val DVD_LOGO_WIDTH_FRACTION = 0.14f
private const val DVD_SPEED_DP_PER_SEC = 90f
private const val DVD_CORNER_HIT_CHANCE = 0.01f
internal const val SCREENSAVER_FADE_MS = 900L
private const val MAX_FRAME_DELTA_SEC = 0.05f

internal const val PREF_SCREENSAVER_LOGO_URI = "screensaver_logo_uri"
internal const val PREF_SCREENSAVER_TINT = "screensaver_tint"

private val DVD_TINTS = intArrayOf(
    0xFFFF4136.toInt(), 0xFFFF851B.toInt(), 0xFFFFDC00.toInt(), 0xFF2ECC40.toInt(),
    0xFF0074D9.toInt(), 0xFF7FDBFF.toInt(), 0xFFB10DC9.toInt(), 0xFFFFFFFF.toInt(),
)
private val DVD_TINT_LISTS = Array(DVD_TINTS.size) { ColorStateList.valueOf(DVD_TINTS[it]) }

internal fun MPVActivity.onScreensaverPauseChanged(paused: Boolean) {
    if (paused) scheduleScreensaver() else cancelScreensaver()
}

internal fun MPVActivity.scheduleScreensaver() {
    screensaver.cancelIdleTimer(eventUiHandler)
    if (screensaver.active || screensaver.mode == ScreensaverMode.OFF || !psc.pause) return
    if (inPictureInPicture()) return
    screensaver.scheduleIdleTimer(eventUiHandler)
}

// Reset the idle timer on user input (only matters while paused and not yet active).
internal fun MPVActivity.noteScreensaverActivity() {
    if (screensaver.active) return
    if (psc.pause) {
        scheduleScreensaver()
    } else {
        screensaver.cancelIdleTimer(eventUiHandler)
    }
}

// Consumes the key that wakes the screensaver so it only dismisses (like a real screensaver).
internal fun MPVActivity.consumeScreensaverKey(ev: KeyEvent): Boolean {
    if (!screensaver.active && !screensaver.waking) return false
    when (ev.action) {
        KeyEvent.ACTION_DOWN -> {
            screensaver.waking = true
            wakeFromScreensaver()
        }
        KeyEvent.ACTION_UP -> screensaver.waking = false
    }
    return true
}

internal fun MPVActivity.startScreensaver() {
    screensaver.callbackScheduled = false
    if (screensaver.active || !psc.pause || screensaver.mode == ScreensaverMode.OFF) return
    if (inPictureInPicture()) return
    activateScreensaverOverlay(screensaver.mode)
}

internal fun MPVActivity.triggerScreensaverNow() {
    if (screensaver.active || inPictureInPicture()) return
    screensaver.cancelIdleTimer(eventUiHandler)
    if (!psc.pause) {
        player.paused = true
    }
    val mode = screensaver.mode.takeUnless { it == ScreensaverMode.OFF } ?: ScreensaverMode.DIM
    activateScreensaverOverlay(mode)
}

private fun MPVActivity.activateScreensaverOverlay(mode: ScreensaverMode) {
    screensaver.active = true
    // Being idle inside a menu/panel still triggers it: close any open player dialogs (without
    // bouncing the drawer back) so the overlay sits on top of everything.
    clearActivePlayerToast()
    overlayChrome.dismissAllForScreensaver()
    cancelAllDialogChromeFades()
    StackedDialogManager.clear(this)
    if (updateManagerDelegate.isInitialized()) {
        inPlayerUpdateManager.clearHostedDialogs()
    }
    hideControls()
    if (mode == ScreensaverMode.DIM) startDimScreensaver() else startLogoScreensaver()
}

internal fun MPVActivity.ensureScreensaverOverlayBinding(): PlayerScreensaverOverlayBinding =
    screensaver.overlayBinding ?: PlayerScreensaverOverlayBinding.bind(
        binding.screensaverOverlayStub.inflate(),
    ).also { screensaver.overlayBinding = it }

private fun MPVActivity.startLogoScreensaver() {
    val screensaverUi = ensureScreensaverOverlayBinding()
    val overlay = screensaverUi.screensaverOverlay
    val logo = screensaverUi.screensaverLogo
    logo.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    screensaverUi.screensaverScanlines.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    applyScreensaverLogo(logo)
    val screenW = overlay.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    val screenH = overlay.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

    fitScreensaverLogoBounds(logo, screenW)
    val logoW = logo.layoutParams.width.coerceAtLeast(1)
    val logoH = logo.layoutParams.height.coerceAtLeast(1)

    val speed = Utils.convertDp(this, DVD_SPEED_DP_PER_SEC).toFloat().coerceAtLeast(1f)
    screensaver.resetDvdBounce(
        x = Random.nextInt(0, (screenW - logoW).coerceAtLeast(1)).toFloat(),
        y = Random.nextInt(0, (screenH - logoH).coerceAtLeast(1)).toFloat(),
        vx = if (Random.nextBoolean()) speed else -speed,
        vy = if (Random.nextBoolean()) speed else -speed,
    )
    logo.x = screensaver.dvdX
    logo.y = screensaver.dvdY
    if (screensaver.tintEnabled) tintScreensaverLogo()

    overlay.alpha = 0f
    overlay.setVisibilityIfChanged(View.VISIBLE)
    overlay.animate().alpha(1f).setDuration(SCREENSAVER_FADE_MS).start()

    screensaver.postNextFrame()
}

internal fun MPVActivity.stepScreensaver(frameTimeNanos: Long) {
    if (!screensaver.active) return
    val screensaverUi = screensaver.overlayBinding ?: return
    val overlay = screensaverUi.screensaverOverlay
    val logo = screensaverUi.screensaverLogo
    val maxX = (overlay.width - logo.width).toFloat()
    val maxY = (overlay.height - logo.height).toFloat()
    if (maxX <= 0f || maxY <= 0f) {
        screensaver.postNextFrame()
        return
    }

    val bounced = screensaver.stepDvdBounce(frameTimeNanos, maxX, maxY, MAX_FRAME_DELTA_SEC)
    if (bounced) {
        if (screensaver.tintEnabled) tintScreensaverLogo()
        if (Random.nextFloat() < DVD_CORNER_HIT_CHANCE) screensaver.aimForCorner(maxX, maxY)
    }

    logo.x = screensaver.dvdX
    logo.y = screensaver.dvdY
    flickerScreensaverCrt(frameTimeNanos)
    screensaver.postNextFrame()
}

private fun MPVActivity.tintScreensaverLogo() {
    screensaver.overlayBinding?.screensaverLogo?.imageTintList =
        DVD_TINT_LISTS[screensaver.nextTintIndex(DVD_TINTS.size)]
}

internal fun MPVActivity.fitScreensaverLogoBounds(logo: android.widget.ImageView, containerWidthPx: Int = 0) {
    val screenW = containerWidthPx.takeIf { it > 0 }
        ?: screensaver.overlayBinding?.screensaverOverlay?.width?.takeIf { it > 0 }
        ?: resources.displayMetrics.widthPixels
    val logoW = (screenW * DVD_LOGO_WIDTH_FRACTION).toInt().coerceAtLeast(1)
    val drawable = logo.drawable
    val ratio = if (drawable != null && drawable.intrinsicWidth > 0) {
        drawable.intrinsicHeight.toFloat() / drawable.intrinsicWidth
    } else {
        0.5f
    }
    val logoH = (logoW * ratio).toInt().coerceAtLeast(1)
    if (logo.layoutParams.width != logoW || logo.layoutParams.height != logoH) {
        logo.updateLayoutParams<FrameLayout.LayoutParams> {
            width = logoW
            height = logoH
        }
    }
}

internal fun MPVActivity.wakeFromScreensaver() {
    if (!screensaver.active) return
    stopScreensaverOverlay()
    scheduleScreensaver()
}

internal fun MPVActivity.cancelScreensaver() {
    screensaver.cancelIdleTimer(eventUiHandler)
    screensaver.waking = false
    screensaver.removeFrameCallback()
    if (!screensaver.active) return
    stopScreensaverOverlay()
}

private fun MPVActivity.stopScreensaverOverlay() {
    screensaver.active = false
    screensaver.removeFrameCallback()
    val screensaverUi = screensaver.overlayBinding
    if (screensaverUi != null) {
        val overlay = screensaverUi.screensaverOverlay
        overlay.animate().cancel()
        overlay.setVisibilityIfChanged(View.GONE)
        screensaverUi.screensaverLogo.setLayerType(View.LAYER_TYPE_NONE, null)
        screensaverUi.screensaverScanlines.setLayerType(View.LAYER_TYPE_NONE, null)
    }
    teardownDimScreensaver()
}
