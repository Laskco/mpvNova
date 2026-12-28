package app.mpvnova.player

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import kotlin.math.roundToInt

private const val TOAST_SOLID_ALPHA = 255

internal fun currentToastUptimeMs(): Long = SystemClock.uptimeMillis()

internal fun MPVActivity.rehostActivePlayerToast() {
    if (activityIsDestroying || isFinishing || isDestroyed || !isBindingInitialized) return
    val state = overlayChrome.playerToastState ?: return
    if (state.remainingMs() <= 0L) {
        clearPlayerToastState(state)
        return
    }
    renderPlayerToast(state, cancel = true, animate = false)
    schedulePlayerToastHide(state)
}

internal fun MPVActivity.clearActivePlayerToast() {
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    removeOverlayToast()
    if (isBindingInitialized) {
        binding.playerToast.animate().cancel()
        binding.playerToast.visibility = View.GONE
    }
    overlayChrome.playerToastState = null
    overlayChrome.playerToastHiding = false
    overlayChrome.playerToastTargetX = null
    overlayChrome.playerToastTargetY = null
}

internal fun MPVActivity.hidePlayerToast() {
    val hidingState = overlayChrome.playerToastState
    overlayChrome.playerToastHiding = true
    binding.playerToast.animate()
        .alpha(0f)
        .setDuration(PLAYER_TOAST_FADE_OUT_MS)
        .withLayer()
        .withEndAction {
            binding.playerToast.visibility = View.GONE
            if (overlayChrome.playerToastState === hidingState && overlayChrome.overlayToastDialog == null) {
                overlayChrome.playerToastState = null
                overlayChrome.playerToastHiding = false
                overlayChrome.playerToastTargetX = null
                overlayChrome.playerToastTargetY = null
            }
        }
}

internal fun MPVActivity.renderPlayerToast(state: PlayerToastState, cancel: Boolean, animate: Boolean) {
    if (inPictureInPicture() || activityIsDestroying || isFinishing || isDestroyed) {
        clearPlayerToastState(state)
        return
    }
    overlayChrome.pruneDismissedDialogs()
    syncStackedPlayerDialogVisibility()
    val anchorDialog = overlayChrome.topPlayerDialog?.takeIf {
        it.isShowing && !StackedDialogManager.isHidden(this, it)
    }
    if (anchorDialog != null) {
        showToastInOverlayDialog(anchorDialog, state, animate)
        return
    }
    showToastInActivity(state, cancel, animate)
}

internal fun MPVActivity.repositionOverlayToast() {
    if (activityIsDestroying || isFinishing || isDestroyed || !isBindingInitialized) return
    if (overlayChrome.playerToastHiding) return
    val dialog = overlayChrome.overlayToastDialog?.takeIf { it.isShowing } ?: return
    val toastView = overlayChrome.overlayToastView ?: return
    val placement = solveToastPlacement(toastView) ?: return
    applyOverlayToastBackground(toastView, solid = placement.collided)
    val (rootWindowX, rootWindowY) = toastRootWindowOrigin()
    val targetX = rootWindowX + placement.x
    val targetY = rootWindowY + placement.y
    dialog.window?.let { window ->
        val attrs = window.attributes
        if (attrs.x != targetX || attrs.y != targetY) {
            attrs.x = targetX
            attrs.y = targetY
            runCatching { window.attributes = attrs }
        }
    }
}

internal fun MPVActivity.refreshOverlayToastTheme() {
    val toastView = overlayChrome.overlayToastView ?: return
    applyOverlayToastBackground(toastView, solid = overlayChrome.overlayToastSolid == true, force = true)
    toastView.findViewById<TextView>(R.id.overlayToastTitle)
        ?.setTextColor(themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
    AppearanceTheme.applyTextPaletteToViewTree(toastView)
}

internal fun MPVActivity.applyPlayerToastBackground(solid: Boolean, force: Boolean = false) {
    if (!force && overlayChrome.playerToastSolid == solid) return
    overlayChrome.playerToastSolid = solid
    binding.playerToast.background = createToastBackground(solid)
}

internal fun MPVActivity.applyOverlayToastBackground(toastView: View, solid: Boolean, force: Boolean = false) {
    if (!force && overlayChrome.overlayToastSolid == solid) return
    overlayChrome.overlayToastSolid = solid
    toastView.background = createToastBackground(solid)
}

private fun MPVActivity.createToastBackground(solid: Boolean): Drawable? {
    if (!solid) {
        return ResourcesCompat.getDrawable(resources, R.drawable.bg_glass_panel, theme)
    }
    val start = themedColor(R.attr.mpvSurfaceAltStart, R.color.tv_surface_alt)
    val end = themedColor(R.attr.mpvSurfaceAltEnd, R.color.tv_surface_alt)
    val stroke = themedColor(R.attr.mpvStrokeStrong, R.color.tv_stroke_strong)
    val density = resources.displayMetrics.density
    val toastRadiusDp = AppearanceTheme.currentCustomization(this).cornerStyle.panelRadiusDp
    return GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(
            Color.argb(TOAST_SOLID_ALPHA, Color.red(start), Color.green(start), Color.blue(start)),
            Color.argb(TOAST_SOLID_ALPHA, Color.red(end), Color.green(end), Color.blue(end)),
        ),
    ).apply {
        cornerRadius = toastRadiusDp * density
        if (Color.alpha(stroke) > 0) {
            setStroke(density.roundToInt().coerceAtLeast(1), stroke)
        }
    }
}

internal fun MPVActivity.refreshOverlayToastFont() {
    val toastView = overlayChrome.overlayToastView ?: return
    UiFont.applyToViewTree(toastView)
    repositionOverlayToast()
}

internal fun MPVActivity.schedulePlayerToastHide(state: PlayerToastState) {
    if (overlayChrome.playerToastState?.token != state.token) return
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    overlayChrome.overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
    overlayChrome.overlayToastHideRunnable = null
    val delayMs = state.remainingMs()
    if (delayMs <= 0L) {
        clearPlayerToastState(state)
        return
    }
    if (overlayChrome.overlayToastDialog?.isShowing == true) {
        val hideRunnable = Runnable { hideOverlayToast(state) }
        overlayChrome.overlayToastHideRunnable = hideRunnable
        fadeHandler.postDelayed(hideRunnable, delayMs)
    } else {
        fadeHandler.postDelayed(overlayChrome.playerToastHideRunnable, delayMs)
    }
}

private fun MPVActivity.showToastInActivity(state: PlayerToastState, cancel: Boolean, animate: Boolean) {
    removeOverlayToast()
    overlayChrome.playerToastHiding = false
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    val wasVisible = binding.playerToast.visibility == View.VISIBLE && binding.playerToast.alpha > 0f
    binding.playerToast.animate().cancel()
    if (cancel) {
        binding.playerToast.alpha = 1f
    }

    binding.playerToastTitle.setVisibilityIfChanged(
        if (!state.title.isNullOrBlank()) View.VISIBLE else View.GONE,
    )
    binding.playerToastTitle.setTextIfChanged(state.title ?: "")
    binding.playerToastMessage.setTextIfChanged(state.detail)
    positionActivityToast(animateMove = wasVisible && !cancel)
    binding.playerToast.setVisibilityIfChanged(View.VISIBLE)
    if (binding.outside.isLayoutRequested || !binding.outside.isLaidOut) {
        binding.outside.post { updatePlayerToastPlacement(animateMove = false) }
    }

    if (animate && binding.playerToast.alpha < 1f) {
        binding.playerToast.alpha = 0f
        binding.playerToast.animate().alpha(1f).setDuration(PLAYER_TOAST_FADE_IN_MS).withLayer()
    } else {
        binding.playerToast.alpha = 1f
    }
}

private fun MPVActivity.showToastInOverlayDialog(
    anchorDialog: Dialog,
    state: PlayerToastState,
    animate: Boolean,
) {
    if (activityIsDestroying || isFinishing || isDestroyed) {
        clearPlayerToastState(state)
        return
    }
    overlayChrome.playerToastHiding = false
    fadeHandler.removeCallbacks(overlayChrome.playerToastHideRunnable)
    binding.playerToast.animate().cancel()
    binding.playerToast.setVisibilityIfChanged(View.GONE)
    overlayChrome.playerToastTargetX = null
    overlayChrome.playerToastTargetY = null
    overlayChrome.overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
    overlayChrome.overlayToastHideRunnable = null

    val existingView = overlayChrome.overlayToastView
    val canReuse = overlayChrome.overlayToastDialog?.isShowing == true &&
        overlayChrome.overlayToastAnchorDialog === anchorDialog &&
        existingView != null
    val toastView = if (canReuse) {
        existingView.also { it.animate().cancel() }
    } else {
        removeOverlayToast()
        LayoutInflater.from(this).inflate(R.layout.view_overlay_toast, FrameLayout(this), false)
    }

    bindOverlayToastContent(toastView, state)
    val placement = solveToastPlacement(toastView)
    applyOverlayToastBackground(toastView, solid = placement?.collided == true, force = !canReuse)
    val (windowX, windowY) = resolveOverlayToastWindowOrigin(placement)
    if (!presentOverlayToastDialog(anchorDialog, toastView, canReuse, windowX, windowY)) {
        clearPlayerToastState(state)
        return
    }
    animateOverlayToastIn(toastView, canReuse, animate)
}

private fun MPVActivity.resolveOverlayToastWindowOrigin(placement: ToastPlacement?): Pair<Int, Int> {
    val (rootWindowX, rootWindowY) = toastRootWindowOrigin()
    val fallback = Utils.convertDp(activityContext, TOAST_EDGE_MARGIN_DP)
    return (rootWindowX + (placement?.x ?: fallback)) to (rootWindowY + (placement?.y ?: fallback))
}

private fun MPVActivity.presentOverlayToastDialog(
    anchorDialog: Dialog,
    toastView: View,
    canReuse: Boolean,
    windowX: Int,
    windowY: Int,
): Boolean {
    if (canReuse) {
        val window = overlayChrome.overlayToastDialog?.window ?: return false
        val attrs = window.attributes
        if (attrs.x != windowX || attrs.y != windowY) {
            attrs.x = windowX
            attrs.y = windowY
            if (runCatching { window.attributes = attrs }.isFailure) {
                overlayChrome.dismissOverlayToastDialog()
                return false
            }
        }
        return true
    }
    val toastDialog = createOverlayToastDialog(toastView, windowX, windowY)
    overlayChrome.overlayToastDialog = toastDialog
    overlayChrome.overlayToastView = toastView
    overlayChrome.overlayToastAnchorDialog = anchorDialog
    val shown = runCatching { toastDialog.show() }.isSuccess
    if (!shown) {
        overlayChrome.dismissOverlayToastDialog()
        return false
    }
    observeAnchorDialogLayout(anchorDialog)
    return true
}

private fun animateOverlayToastIn(toastView: View, canReuse: Boolean, animate: Boolean) {
    if (animate && (!canReuse || toastView.alpha < 1f)) {
        toastView.alpha = 0f
        toastView.animate().alpha(1f).setDuration(PLAYER_TOAST_FADE_IN_MS).withLayer()
    } else {
        toastView.alpha = 1f
    }
}

private fun MPVActivity.bindOverlayToastContent(toastView: View, state: PlayerToastState) {
    val titleView = toastView.findViewById<TextView>(R.id.overlayToastTitle)
    titleView.setVisibilityIfChanged(if (!state.title.isNullOrBlank()) View.VISIBLE else View.GONE)
    titleView.setTextIfChanged(state.title ?: "")
    toastView.findViewById<TextView>(R.id.overlayToastMessage).setTextIfChanged(state.detail)
}

@SuppressLint("RtlHardcoded")
private fun MPVActivity.createOverlayToastDialog(toastView: View, windowX: Int, windowY: Int): Dialog =
    Dialog(this, R.style.MpvTv_ToastOverlayDialog).apply {
        setCancelable(false)
        setCanceledOnTouchOutside(false)
        setContentView(
            toastView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        window?.apply {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            )
            setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.TOP or Gravity.LEFT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            attributes = attributes.apply {
                x = windowX
                y = windowY
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    fitInsetsTypes = 0
                }
            }
        }
    }

private fun MPVActivity.observeAnchorDialogLayout(anchorDialog: Dialog) {
    overlayChrome.detachOverlayToastObserver()
    val decor = anchorDialog.window?.decorView ?: return
    val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        repositionOverlayToast()
    }
    decor.addOnLayoutChangeListener(listener)
    overlayChrome.overlayToastObservedDecor = decor
    overlayChrome.overlayToastLayoutListener = listener
    decor.post { repositionOverlayToast() }
}

private fun MPVActivity.hideOverlayToast(state: PlayerToastState) {
    if (overlayChrome.playerToastState?.token != state.token) return
    val view = overlayChrome.overlayToastView ?: return
    overlayChrome.overlayToastHideRunnable = null
    overlayChrome.playerToastHiding = true
    view.animate()
        .alpha(0f)
        .setDuration(PLAYER_TOAST_FADE_OUT_MS)
        .withLayer()
        .withEndAction {
            if (overlayChrome.overlayToastView === view) {
                overlayChrome.dismissOverlayToastDialog()
            }
            if (overlayChrome.playerToastState?.token == state.token) {
                overlayChrome.playerToastState = null
                overlayChrome.playerToastHiding = false
            }
        }
}

private fun MPVActivity.removeOverlayToast() {
    overlayChrome.overlayToastHideRunnable?.let(fadeHandler::removeCallbacks)
    overlayChrome.overlayToastHideRunnable = null
    overlayChrome.dismissOverlayToastDialog()
}

private fun MPVActivity.clearPlayerToastState(state: PlayerToastState) {
    if (overlayChrome.playerToastState?.token != state.token) return
    clearActivePlayerToast()
}

private fun PlayerToastState.remainingMs(): Long =
    (hideAtMs - currentToastUptimeMs()).coerceAtLeast(0L)
