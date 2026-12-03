package app.mpvnova.player

import android.annotation.SuppressLint
import android.app.Dialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

/**
 * Player-overlay toast: a single floating chip view ([PlayerBinding.playerToast]
 * or an unobstructed non-focusable overlay window above open dialogs) that fades in,
 * avoids colliding with visible panels/HUDs/dialogs in 2D, and fades out automatically.
 */

internal fun MPVActivity.showToast(msg: String, cancel: Boolean = false, durationMs: Long = TOAST_UNTITLED_BASE_MS) {
    showToastInternal(null, msg, cancel, durationMs)
}

internal fun MPVActivity.showToast(
    title: String,
    detail: String,
    cancel: Boolean = true,
    durationMs: Long = TOAST_UNTITLED_BASE_MS,
) {
    showToastInternal(title, detail, cancel, durationMs)
}

internal fun MPVActivity.showToastInternal(
    title: String?,
    detail: String,
    cancel: Boolean,
    durationMs: Long,
) {
    val effectiveDurationMs = resolvedToastDuration(title, detail, durationMs)
    val state = PlayerToastState(
        title = title,
        detail = detail,
        hideAtMs = currentToastUptimeMs() + effectiveDurationMs,
        token = ++overlayChrome.playerToastToken,
    )
    overlayChrome.playerToastState = state
    renderPlayerToast(state, cancel, animate = true)
    schedulePlayerToastHide(state)
}

internal fun MPVActivity.resolvedToastDuration(
    title: String?,
    detail: String,
    requestedDurationMs: Long,
): Long {
    val textLength = (title?.length ?: 0) + detail.length
    return if (!title.isNullOrBlank()) {
        val adaptiveDuration = TOAST_TITLED_BASE_MS +
            (textLength.coerceAtMost(TOAST_TITLED_MAX_CHARS) * TOAST_TITLED_PER_CHAR_MS)
        maxOf(requestedDurationMs, adaptiveDuration.coerceAtMost(TOAST_TITLED_MAX_MS))
    } else {
        val adaptiveDuration = TOAST_UNTITLED_BASE_MS +
            (textLength.coerceAtMost(TOAST_UNTITLED_MAX_CHARS) * TOAST_UNTITLED_PER_CHAR_MS)
        maxOf(requestedDurationMs, adaptiveDuration.coerceAtMost(TOAST_UNTITLED_MAX_MS))
    }
}

internal fun MPVActivity.updatePlayerToastPlacement(animateMove: Boolean = true) {
    if (activityIsDestroying || isFinishing || isDestroyed || !isBindingInitialized) return
    if (overlayChrome.playerToastState == null || overlayChrome.playerToastHiding) return
    if (overlayChrome.overlayToastDialog?.isShowing == true) {
        repositionOverlayToast()
        return
    }
    if (!binding.playerToast.isVisible) return
    positionActivityToast(animateMove = animateMove)
}

internal fun MPVActivity.positionActivityToast(animateMove: Boolean) {
    val placement = solveToastPlacement(binding.playerToast) ?: return
    val targetX = placement.x.toFloat()
    val targetY = placement.y.toFloat()
    val alreadyTargeting = overlayChrome.playerToastTargetX == targetX && overlayChrome.playerToastTargetY == targetY
    val atTarget = binding.playerToast.translationX == targetX && binding.playerToast.translationY == targetY
    if (alreadyTargeting && (animateMove || atTarget)) return

    overlayChrome.playerToastTargetX = targetX
    overlayChrome.playerToastTargetY = targetY
    if (animateMove && binding.playerToast.isVisible && binding.playerToast.alpha > 0f) {
        binding.playerToast.animate()
            .translationX(targetX)
            .translationY(targetY)
            .setDuration(TOAST_REPOSITION_DURATION_MS)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()
    } else {
        binding.playerToast.animate().cancel()
        if (binding.playerToast.isVisible) {
            binding.playerToast.alpha = 1f
        }
        binding.playerToast.translationX = targetX
        binding.playerToast.translationY = targetY
    }
}

internal fun MPVActivity.solveToastPlacement(toastView: View): ToastPlacement? {
    val root = binding.outside
    val viewportWidth = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    val viewportHeight = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    if (viewportWidth <= 0 || viewportHeight <= 0) return null

    val edgeMarginPx = Utils.convertDp(activityContext, TOAST_EDGE_MARGIN_DP)
    val preferredClearancePx = Utils.convertDp(activityContext, TOAST_CLEARANCE_DP)
    val snugClearancePx = Utils.convertDp(activityContext, TOAST_SNUG_CLEARANCE_DP)
    clampToastTextWidths(toastView, (viewportWidth - edgeMarginPx * 2).coerceAtLeast(1))
    val (toastW, toastH) = measureToastDimensions(
        toastView,
        (viewportWidth - edgeMarginPx * 2).coerceAtLeast(1),
        (viewportHeight - edgeMarginPx * 2).coerceAtLeast(1),
    )
    val obstacles = collectToastObstacles(root, viewportWidth, viewportHeight)
    return PlayerToastPlacement.solve(
        ToastPlacementRequest(
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toastWidth = toastW,
            toastHeight = toastH,
            obstacles = obstacles,
            edgeMarginPx = edgeMarginPx,
            preferredClearancePx = preferredClearancePx,
            snugClearancePx = snugClearancePx,
        ),
    )
}

internal fun MPVActivity.toastRootWindowOrigin(): Pair<Int, Int> {
    val loc = IntArray(2)
    binding.outside.getLocationInWindow(loc)
    return loc[0] to loc[1]
}

internal fun MPVActivity.toastRootScreenOrigin(): Pair<Int, Int> {
    val loc = IntArray(2)
    binding.outside.getLocationOnScreen(loc)
    // Ignore negative shifts caused by ViewRootImpl IME panning (SOFT_INPUT_ADJUST_PAN)
    // when comparing separate dialog windows in physical screen coordinates.
    return loc[0].coerceAtLeast(0) to loc[1].coerceAtLeast(0)
}

private fun MPVActivity.clampToastTextWidths(toastView: View, maxToastWidthPx: Int) {
    val maxTextPx = minOf(
        Utils.convertDp(activityContext, TOAST_MAX_TEXT_WIDTH_DP),
        (maxToastWidthPx - toastView.paddingLeft - toastView.paddingRight).coerceAtLeast(1),
    )
    listOf(
        R.id.playerToastTitle,
        R.id.playerToastMessage,
        R.id.overlayToastTitle,
        R.id.overlayToastMessage,
    ).forEach { viewId ->
        toastView.findViewById<TextView>(viewId)?.let { view ->
            if (view.maxWidth != maxTextPx) view.maxWidth = maxTextPx
        }
    }
}

private fun measureToastDimensions(toastView: View, maxWidthPx: Int, maxHeightPx: Int): Pair<Int, Int> {
    if (toastView.isLaidOut && !toastView.isLayoutRequested && toastView.width > 0 && toastView.height > 0) {
        return toastView.width to toastView.height
    }
    val widthSpec = View.MeasureSpec.makeMeasureSpec(maxWidthPx.coerceAtLeast(1), View.MeasureSpec.AT_MOST)
    val heightSpec = View.MeasureSpec.makeMeasureSpec(maxHeightPx.coerceAtLeast(1), View.MeasureSpec.AT_MOST)
    toastView.measure(widthSpec, heightSpec)
    return toastView.measuredWidth.coerceAtLeast(1) to toastView.measuredHeight.coerceAtLeast(1)
}

private fun MPVActivity.collectToastObstacles(
    root: View,
    viewportWidth: Int,
    viewportHeight: Int,
): List<ToastRect> {
    val obstacles = mutableListOf<ToastRect>()
    val scratch = IntArray(2)
    collectActivityViewObstacles(obstacles, viewportWidth, viewportHeight, scratch)
    collectDialogObstacles(obstacles, root.layoutDirection, viewportWidth, viewportHeight, scratch)
    return obstacles
}

private fun MPVActivity.collectActivityViewObstacles(
    obstacles: MutableList<ToastRect>,
    viewportWidth: Int,
    viewportHeight: Int,
    scratch: IntArray,
) {
    val (rootWindowX, rootWindowY) = toastRootWindowOrigin()

    fun addViewObstacle(view: View?, allowZeroAlpha: Boolean = false) {
        if (view == null || !view.isVisible || view.width <= 0 || view.height <= 0) return
        if (!allowZeroAlpha && view.alpha <= OBSTACLE_MIN_ALPHA) return
        view.getLocationInWindow(scratch)
        val left = scratch[0] - rootWindowX
        val top = scratch[1] - rootWindowY
        obstacles += ToastRect(left, top, left + view.width, top + view.height)
    }

    val combinedSurface = playerTitleCombinedSurface()
        ?.takeIf { it.isVisible && it.width > 0 && it.height > 0 }
    if (playerTitleStyle.combinedPanels && combinedSurface != null) {
        addViewObstacle(combinedSurface)
    } else {
        addViewObstacle(binding.playerTitleOverlay)
        addViewObstacle(binding.timeInfoPanel)
    }
    addViewObstacle(binding.topControls)
    addViewObstacle(binding.statsTextView)
    if (activeStatsPage in STATS_PAGE_FIRST..STATS_PAGE_LAST) {
        obstacles += ToastRect(
            left = 0,
            top = 0,
            right = (viewportWidth * LUA_STATS_OBSTACLE_WIDTH_FRACTION).toInt(),
            bottom = (viewportHeight * LUA_STATS_OBSTACLE_HEIGHT_FRACTION).toInt(),
        )
    }
    addViewObstacle(binding.controls)
    addViewObstacle(binding.seekOverlay)
    addViewObstacle(binding.skipSegmentBtn)
    val loadingActive = playbackSession.streamOpenLoading || playbackSession.streamCacheLoading
    addViewObstacle(binding.loadingOverlay, allowZeroAlpha = loadingActive)
}

private fun MPVActivity.collectDialogObstacles(
    obstacles: MutableList<ToastRect>,
    layoutDirection: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    scratch: IntArray,
) {
    val (rootScreenX, rootScreenY) = toastRootScreenOrigin()
    overlayChrome.pruneDismissedDialogs()
    overlayChrome.playerDialogStack.forEach { dialog ->
        if (dialog.isShowing && !StackedDialogManager.isHidden(this, dialog)) {
            dialogObstacleRect(
                dialog,
                rootScreenX,
                rootScreenY,
                viewportWidth,
                viewportHeight,
                layoutDirection,
                scratch,
            )?.let(obstacles::add)
        }
    }
}

private fun dialogObstacleRect(
    dialog: Dialog,
    rootScreenX: Int,
    rootScreenY: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    layoutDirection: Int,
    scratch: IntArray,
): ToastRect? {
    val window = dialog.window ?: return null
    if (!window.decorView.isVisible || window.attributes.alpha <= OBSTACLE_MIN_ALPHA) return null
    val customRoot = dialog.findViewById<ViewGroup>(androidx.appcompat.R.id.custom)?.getChildAt(0)
    if (customRoot != null && (!customRoot.isVisible || customRoot.alpha <= OBSTACLE_MIN_ALPHA)) {
        return null
    }
    val targetView = customRoot?.takeIf { it.width > 0 && it.height > 0 }
        ?: window.decorView.takeIf { it.width > 0 && it.height > 0 && it.alpha > OBSTACLE_MIN_ALPHA }
    if (targetView != null) {
        targetView.getLocationOnScreen(scratch)
        val left = scratch[0] - rootScreenX
        val top = scratch[1] - rootScreenY
        return ToastRect(left, top, left + targetView.width, top + targetView.height)
    }
    return estimateDialogRectFromWindowAttrs(dialog, viewportWidth, viewportHeight, layoutDirection)
}

@SuppressLint("RtlHardcoded")
private fun estimateDialogRectFromWindowAttrs(
    dialog: Dialog,
    viewportWidth: Int,
    viewportHeight: Int,
    layoutDirection: Int,
): ToastRect? {
    val attrs = dialog.window?.attributes ?: return null
    val width = when {
        attrs.width > 0 -> attrs.width
        attrs.width == ViewGroup.LayoutParams.MATCH_PARENT -> viewportWidth
        else -> (viewportWidth * FALLBACK_DIALOG_WIDTH_FRACTION).toInt()
    }.coerceIn(1, viewportWidth)
    val height = when {
        attrs.height > 0 -> attrs.height
        attrs.height == ViewGroup.LayoutParams.MATCH_PARENT -> viewportHeight
        else -> (viewportHeight * FALLBACK_DIALOG_HEIGHT_FRACTION).toInt()
    }.coerceIn(1, viewportHeight)

    val absGravity = Gravity.getAbsoluteGravity(attrs.gravity, layoutDirection)
    val hGravity = absGravity and Gravity.HORIZONTAL_GRAVITY_MASK
    val left = when (hGravity) {
        Gravity.LEFT -> attrs.x
        Gravity.RIGHT -> viewportWidth - width - attrs.x
        else -> (viewportWidth - width) / 2 + attrs.x
    }.coerceIn(0, (viewportWidth - width).coerceAtLeast(0))

    val vGravity = attrs.gravity and Gravity.VERTICAL_GRAVITY_MASK
    val top = when (vGravity) {
        Gravity.TOP -> attrs.y
        Gravity.BOTTOM -> viewportHeight - height - attrs.y
        else -> (viewportHeight - height) / 2 + attrs.y
    }.coerceIn(0, (viewportHeight - height).coerceAtLeast(0))

    return ToastRect(left, top, left + width, top + height)
}

private const val OBSTACLE_MIN_ALPHA = 0.01f
private const val TOAST_MAX_TEXT_WIDTH_DP = 420f
private const val FALLBACK_DIALOG_WIDTH_FRACTION = 0.6f
private const val FALLBACK_DIALOG_HEIGHT_FRACTION = 0.5f
private const val LUA_STATS_OBSTACLE_WIDTH_FRACTION = 0.56f
private const val LUA_STATS_OBSTACLE_HEIGHT_FRACTION = 0.62f
