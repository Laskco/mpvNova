package app.mpvnova.player

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.FocusFinder
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

open class TvSmoothHorizontalScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : HorizontalScrollView(context, attrs, defStyleAttr) {
    private val tempRect = Rect()
    private val focusEdgePaddingPx = (FOCUS_EDGE_PADDING_DP * resources.displayMetrics.density).roundToInt()
    private val edgeSnapPx = (EDGE_SNAP_DP * resources.displayMetrics.density).roundToInt()

    private val spring = TvScrollSpring()
    private var targetScrollX = 0
    private var frameScheduled = false
    private var isSpringStepping = false
    private var suppressSuperScroll = false
    private var hasCompletedLayout = false

    private val springFrameRunnable = Runnable { stepSpring() }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        hasCompletedLayout = true
        val maxScrollX = computeMaxScrollX()
        targetScrollX = if (spring.isRunning) {
            targetScrollX.coerceIn(0, maxScrollX)
        } else {
            scrollX.coerceIn(0, maxScrollX)
        }
    }

    override fun arrowScroll(direction: Int): Boolean {
        if (direction != View.FOCUS_LEFT && direction != View.FOCUS_RIGHT) {
            return super.arrowScroll(direction)
        }
        val currentFocused = findFocus()?.takeIf { it !== this }
        val nextFocused = FocusFinder.getInstance().findNextFocus(this, currentFocused, direction)
        val maxJump = maxScrollAmount
        if (nextFocused != null && isWithinScrollReach(nextFocused, maxJump)) {
            nextFocused.requestFocus(direction)
            return true
        }
        val maxScrollX = computeMaxScrollX()
        val anchorX = currentAnchorX(maxScrollX)
        val remaining = if (direction == View.FOCUS_RIGHT) maxScrollX - anchorX else anchorX
        val step = min(maxJump, remaining)
        if (step <= 0) return false
        val targetX = if (direction == View.FOCUS_RIGHT) anchorX + step else anchorX - step
        animateSpringTo(targetX.coerceIn(0, maxScrollX))
        return true
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        val focusedTarget = if (hasCompletedLayout && isLaidOut) focused else null
        val prevReveal = if (focusedTarget != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusedTarget.revealOnFocusHint.also { focusedTarget.revealOnFocusHint = false }
        } else {
            null
        }
        suppressSuperScroll = focusedTarget != null
        try {
            super.requestChildFocus(child, focused)
        } finally {
            suppressSuperScroll = false
            if (prevReveal != null && focusedTarget != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusedTarget.revealOnFocusHint = prevReveal
            }
        }
        if (focusedTarget != null) {
            scrollViewIntoView(focusedTarget, explicitRect = null, immediate = false)
        }
    }

    override fun requestChildRectangleOnScreen(
        child: View,
        rectangle: Rect,
        immediate: Boolean,
    ): Boolean {
        val focused = findFocus()?.takeIf { it !== this && it !== getChildAt(0) }
        val targetView = focused ?: child
        val explicitRect = if (focused != null) null else rectangle
        return scrollViewIntoView(targetView, explicitRect, immediate = immediate || !hasCompletedLayout)
    }

    override fun scrollTo(x: Int, y: Int) {
        if (suppressSuperScroll) return
        if (!isSpringStepping && (x != scrollX || y != scrollY)) {
            stopSpring()
            targetScrollX = x
        }
        super.scrollTo(x, y)
    }

    override fun computeScroll() {
        if (spring.isRunning) return
        super.computeScroll()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            stopSpring()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun fling(velocityX: Int) {
        stopSpring()
        super.fling(velocityX)
    }

    override fun onDetachedFromWindow() {
        stopSpring()
        hasCompletedLayout = false
        super.onDetachedFromWindow()
    }

    private fun scrollViewIntoView(targetView: View, explicitRect: Rect?, immediate: Boolean): Boolean {
        val contentRoot = getChildAt(0) ?: return false
        val maxScrollX = computeMaxScrollX()
        if (maxScrollX <= 0) return false

        if (explicitRect != null) {
            tempRect.set(explicitRect)
        } else {
            tempRect.set(0, 0, targetView.width, targetView.height)
        }
        offsetDescendantRectToMyCoords(targetView, tempRect)

        val contentSpan = contentRoot.width + paddingLeft + paddingRight
        val viewportWidth = width - paddingLeft - paddingRight
        if (tempRect.width() <= viewportWidth - focusEdgePaddingPx * 2) {
            tempRect.left = max(0, tempRect.left - focusEdgePaddingPx)
            tempRect.right = min(contentSpan, tempRect.right + focusEdgePaddingPx)
        }

        val anchorX = currentAnchorX(maxScrollX)
        val targetX = resolveTargetScrollX(targetView, anchorX, maxScrollX)
        if (targetX == anchorX && (!spring.isRunning || targetX == scrollX)) return false

        if (immediate) {
            stopSpring()
            targetScrollX = targetX
            super.scrollTo(targetX, scrollY)
            awakenScrollBars()
        } else {
            animateSpringTo(targetX)
        }
        return true
    }

    private fun resolveTargetScrollX(focusedView: View, anchorX: Int, maxScrollX: Int): Int {
        val viewLeft = anchorX + paddingLeft
        val viewRight = anchorX + width - paddingRight
        var targetX = when {
            tempRect.left < viewLeft -> tempRect.left - paddingLeft
            tempRect.right > viewRight -> tempRect.right - (width - paddingRight)
            else -> anchorX
        }.coerceIn(0, maxScrollX)

        val fitsAtStart = tempRect.right <= width - paddingRight
        val fitsAtEnd = tempRect.left >= maxScrollX + paddingLeft
        val movingLeft = targetX < anchorX
        val movingRight = targetX > anchorX
        val isLeftmost = fitsAtStart &&
            FocusFinder.getInstance().findNextFocus(this, focusedView, View.FOCUS_LEFT) == null
        val isRightmost = fitsAtEnd &&
            FocusFinder.getInstance().findNextFocus(this, focusedView, View.FOCUS_RIGHT) == null

        when {
            isLeftmost && (movingLeft || targetX <= edgeSnapPx) -> targetX = 0
            isRightmost && (movingRight || maxScrollX - targetX <= edgeSnapPx) -> targetX = maxScrollX
            movingLeft && fitsAtStart && targetX <= edgeSnapPx -> targetX = 0
            movingRight && fitsAtEnd && maxScrollX - targetX <= edgeSnapPx -> targetX = maxScrollX
        }
        return targetX
    }

    private fun animateSpringTo(targetX: Int) {
        targetScrollX = targetX
        val delta = (targetX - scrollX).toFloat()
        if (!spring.retarget(delta, SystemClock.uptimeMillis())) return
        scheduleNextFrame()
    }

    private fun scheduleNextFrame() {
        if (!frameScheduled) {
            frameScheduled = true
            postOnAnimation(springFrameRunnable)
        }
    }

    private fun stepSpring() {
        frameScheduled = false
        if (!spring.isRunning) return

        val maxScrollX = computeMaxScrollX()
        targetScrollX = targetScrollX.coerceIn(0, maxScrollX)
        val nowMs = SystemClock.uptimeMillis()
        val stepPx = spring.step(nowMs)
        val desiredX = if (spring.isRunning) {
            (scrollX + stepPx).coerceIn(0, maxScrollX)
        } else {
            targetScrollX
        }

        val hitStartEdge = desiredX == 0 && stepPx < 0
        val hitEndEdge = desiredX == maxScrollX && stepPx > 0
        if (desiredX != scrollX) {
            applySpringScrollX(desiredX)
        }
        if (hitStartEdge || hitEndEdge) {
            spring.stop()
        } else if (spring.isRunning) {
            scheduleNextFrame()
        }
    }

    private fun applySpringScrollX(x: Int) {
        isSpringStepping = true
        try {
            super.scrollTo(x, scrollY)
            awakenScrollBars()
        } finally {
            isSpringStepping = false
        }
    }

    private fun stopSpring() {
        if (frameScheduled) {
            removeCallbacks(springFrameRunnable)
            frameScheduled = false
        }
        spring.stop()
    }

    private fun isWithinScrollReach(view: View, delta: Int): Boolean {
        view.getDrawingRect(tempRect)
        offsetDescendantRectToMyCoords(view, tempRect)
        val targetInt = if (spring.isRunning) targetScrollX else scrollX
        val minX = min(scrollX, targetInt)
        val maxX = max(scrollX, targetInt)
        return tempRect.right + delta >= minX && tempRect.left - delta <= maxX + width
    }

    private fun computeMaxScrollX(): Int {
        val contentRoot = getChildAt(0) ?: return 0
        return max(0, contentRoot.width + paddingLeft + paddingRight - width)
    }

    private fun currentAnchorX(maxScrollX: Int): Int {
        val raw = if (spring.isRunning) targetScrollX else scrollX
        return raw.coerceIn(0, maxScrollX)
    }

    private companion object {
        const val FOCUS_EDGE_PADDING_DP = 16f
        const val EDGE_SNAP_DP = 40f
    }
}
