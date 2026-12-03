package app.mpvnova.player

import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

internal fun currentToastUptimeMs(): Long = SystemClock.uptimeMillis()

internal fun MPVActivity.rehostActivePlayerToast() {
    if (activityIsDestroying || !isBindingInitialized) return
    val state = overlayChrome.playerToastState ?: return
    if (state.remainingMs() <= 0L) {
        clearPlayerToastState(state)
        return
    }
    renderPlayerToast(state, cancel = true, animate = false)
    schedulePlayerToastHide(state)
}

internal fun MPVActivity.clearActivePlayerToast() {
    overlayChrome.playerToastState?.let(::clearPlayerToastState)
}

internal fun MPVActivity.hidePlayerToast() {
    val hidingState = overlayChrome.playerToastState
    binding.playerToast.animate()
        .alpha(0f)
        .setDuration(PLAYER_TOAST_FADE_OUT_MS)
        .withLayer()
        .withEndAction {
            binding.playerToast.visibility = View.GONE
            if (overlayChrome.playerToastState === hidingState && overlayChrome.overlayToastView == null) {
                overlayChrome.playerToastState = null
            }
        }
}

internal fun MPVActivity.renderPlayerToast(state: PlayerToastState, cancel: Boolean, animate: Boolean) {
    // The in-player toast lives in the activity window, so open panels (drawer,
    // subtitle style, etc.) render on top of it. While a centered/side dialog is up,
    // host the chip inside that dialog's window. For top-docked HUDs (like subtitle delay),
    // render in the activity window below the HUD so the toast never covers HUD controls.
    val dialogHost = if (isTopDockedDialogActive()) null else overlayChrome.currentDialogHost()
    if (dialogHost != null) {
        showToastInDialog(dialogHost, state, animate)
        return
    }
    showToastInActivity(state, cancel, animate)
}

internal fun MPVActivity.isTopDockedDialogActive(): Boolean {
    val dialog = overlayChrome.topPlayerDialog?.takeIf { it.isShowing } ?: return false
    val attrs = dialog.window?.attributes ?: return false
    val isTop = (attrs.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP
    val isNonDimmingHud = (attrs.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) == 0
    return isTop && isNonDimmingHud
}

internal fun MPVActivity.schedulePlayerToastHide(state: PlayerToastState) {
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    overlayChrome.overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
    overlayChrome.overlayToastHideRunnable = null
    val delayMs = state.remainingMs()
    if (delayMs <= 0L) {
        clearPlayerToastState(state)
        return
    }
    if (overlayChrome.overlayToastView != null) {
        val hideRunnable = Runnable { hideOverlayToast(state) }
        overlayChrome.overlayToastHideRunnable = hideRunnable
        fadeHandler.postDelayed(hideRunnable, delayMs)
    } else {
        fadeHandler.postDelayed(overlayChrome.playerToastHideRunnable, delayMs)
    }
}

private fun MPVActivity.showToastInActivity(state: PlayerToastState, cancel: Boolean, animate: Boolean) {
    removeOverlayToast()
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    binding.playerToast.animate().cancel()
    if (cancel) {
        binding.playerToast.alpha = 1f
    }

    binding.playerToastTitle.setVisibilityIfChanged(
        if (!state.title.isNullOrBlank()) View.VISIBLE else View.GONE,
    )
    binding.playerToastTitle.setTextIfChanged(state.title ?: "")
    binding.playerToastMessage.setTextIfChanged(state.detail)
    updatePlayerToastPlacement()
    binding.playerToast.setVisibilityIfChanged(View.VISIBLE)

    if (animate && binding.playerToast.alpha < 1f) {
        binding.playerToast.alpha = 0f
        binding.playerToast.animate().alpha(1f).setDuration(PLAYER_TOAST_FADE_IN_MS).withLayer()
    } else {
        binding.playerToast.alpha = 1f
    }
}

private fun MPVActivity.showToastInDialog(
    host: ViewGroup,
    state: PlayerToastState,
    animate: Boolean,
) {
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    binding.playerToast.animate().cancel()
    binding.playerToast.setVisibilityIfChanged(View.GONE)
    overlayChrome.overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
    overlayChrome.overlayToastHideRunnable = null
    val overlayHost = host.findViewById<ViewGroup>(android.R.id.content) ?: host
    val existing = overlayChrome.overlayToastView
    val reused = existing != null && existing.parent === overlayHost
    val view = if (existing != null && existing.parent === overlayHost) {
        existing.animate().cancel()
        existing
    } else {
        removeOverlayToast()
        LayoutInflater.from(this).inflate(R.layout.view_overlay_toast, overlayHost, false).also { inflated ->
            val params = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = Utils.convertDp(activityContext, TOAST_OVERLAY_TOP_DP) }
            overlayHost.addView(inflated, params)
            overlayChrome.overlayToastView = inflated
        }
    }
    val titleView = view.findViewById<TextView>(R.id.overlayToastTitle)
    titleView.setVisibilityIfChanged(if (!state.title.isNullOrBlank()) View.VISIBLE else View.GONE)
    titleView.setTextIfChanged(state.title ?: "")
    view.findViewById<TextView>(R.id.overlayToastMessage).setTextIfChanged(state.detail)
    if (!reused) view.bringToFront()
    if (animate && (!reused || view.alpha < 1f)) {
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(PLAYER_TOAST_FADE_IN_MS).withLayer()
    } else {
        view.alpha = 1f
    }
}

private fun MPVActivity.hideOverlayToast(state: PlayerToastState) {
    if (overlayChrome.playerToastState?.token != state.token) return
    val view = overlayChrome.overlayToastView ?: return
    overlayChrome.overlayToastHideRunnable = null
    view.animate()
        .alpha(0f)
        .setDuration(PLAYER_TOAST_FADE_OUT_MS)
        .withLayer()
        .withEndAction {
            (view.parent as? ViewGroup)?.removeView(view)
            if (overlayChrome.overlayToastView === view) {
                overlayChrome.overlayToastView = null
            }
            if (overlayChrome.playerToastState?.token == state.token) {
                overlayChrome.playerToastState = null
            }
        }
}

private fun MPVActivity.removeOverlayToast() {
    overlayChrome.overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
    overlayChrome.overlayToastHideRunnable = null
    overlayChrome.overlayToastView?.let { view ->
        view.animate().cancel()
        (view.parent as? ViewGroup)?.removeView(view)
    }
    overlayChrome.overlayToastView = null
}

private fun MPVActivity.clearPlayerToastState(state: PlayerToastState) {
    if (overlayChrome.playerToastState?.token != state.token) return
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    removeOverlayToast()
    binding.playerToast.animate().cancel()
    binding.playerToast.visibility = View.GONE
    overlayChrome.playerToastState = null
}

private fun PlayerToastState.remainingMs(): Long =
    (hideAtMs - currentToastUptimeMs()).coerceAtLeast(0L)
