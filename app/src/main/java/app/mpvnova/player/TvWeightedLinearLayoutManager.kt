package app.mpvnova.player

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * LinearLayoutManager driven by the exact same critically-damped [TvScrollSpring] physics as
 * [TvSmoothScrollView], so every RecyclerView list across the app shares identical TV scroll
 * weight and momentum while routing through standard [RecyclerView.scrollBy] for scrollbars.
 */
class TvWeightedLinearLayoutManager : LinearLayoutManager {
    private val edgeBufferPx: Int
    private val topHeaderEstimatePx: Int
    private val spring = TvScrollSpring()
    private var attachedRecyclerView: RecyclerView? = null
    private var frameScheduled = false
    private var isSpringStepping = false
    private var lastConsumedDy = 0
    var revealNonFocusableTopHeader: Boolean = false
    private var revealTopHeaderOnAttach = false
    private var scrollTopToZero = false

    private val springFrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        stepSpring(frameTimeNanos / NANOS_PER_MS)
    }
    private val dragCancelListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                stopSpring()
            }
        }
    }

    constructor(context: Context) : super(context) {
        val density = context.resources.displayMetrics.density
        edgeBufferPx = (FOCUS_EDGE_BUFFER_DP * density).roundToInt()
        topHeaderEstimatePx = (TOP_HEADER_ESTIMATE_DP * density).roundToInt()
    }

    constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyleAttr: Int,
        defStyleRes: Int,
    ) : super(context, attrs, defStyleAttr, defStyleRes) {
        val density = context.resources.displayMetrics.density
        edgeBufferPx = (FOCUS_EDGE_BUFFER_DP * density).roundToInt()
        topHeaderEstimatePx = (TOP_HEADER_ESTIMATE_DP * density).roundToInt()
    }

    override fun onAttachedToWindow(view: RecyclerView) {
        super.onAttachedToWindow(view)
        attachedRecyclerView = view
        view.addOnScrollListener(dragCancelListener)
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        stopSpring()
        view.removeOnScrollListener(dragCancelListener)
        if (attachedRecyclerView === view) {
            attachedRecyclerView = null
        }
        super.onDetachedFromWindow(view, recycler)
    }

    fun smoothScrollToTop(): Boolean {
        val rv = attachedRecyclerView ?: return false
        if (!canScrollVertically()) return false
        val firstView = findViewByPosition(0)
        val dy = if (firstView != null) {
            revealTopHeaderOnAttach = false
            scrollTopToZero = false
            getDecoratedTop(firstView) - paddingTop
        } else {
            revealTopHeaderOnAttach = true
            scrollTopToZero = true
            -(rv.computeVerticalScrollOffset().coerceAtLeast(topHeaderEstimatePx))
        }
        if (dy >= 0) {
            revealTopHeaderOnAttach = false
            return false
        }
        rv.stopScroll()
        if (spring.retarget(dy.toFloat(), System.nanoTime() / NANOS_PER_MS)) {
            scheduleNextFrame()
            return true
        }
        return false
    }

    fun smoothScrollBySpring(dy: Int, maxDelta: Int): Boolean {
        val rv = attachedRecyclerView ?: return false
        if (!canScrollVertically() || dy == 0) return false
        if (dy > 0 && !rv.canScrollVertically(1)) return false
        if (dy < 0 && !rv.canScrollVertically(-1)) return false
        rv.stopScroll()
        val sameDirection = spring.isRunning && ((spring.remainingDistance > 0f) == (dy > 0))
        val desired = if (sameDirection) spring.remainingDistance + dy else dy.toFloat()
        val clamped = if (dy > 0) {
            desired.coerceIn(0f, maxDelta.coerceAtLeast(0).toFloat())
        } else {
            desired.coerceIn((-maxDelta.coerceAtLeast(0)).toFloat(), 0f)
        }
        if (spring.retarget(clamped, System.nanoTime() / NANOS_PER_MS)) {
            scheduleNextFrame()
            return true
        }
        return false
    }

    override fun scrollToPosition(position: Int) {
        stopSpring()
        super.scrollToPosition(position)
    }

    override fun scrollToPositionWithOffset(position: Int, offset: Int) {
        stopSpring()
        super.scrollToPositionWithOffset(position, offset)
    }

    override fun scrollVerticallyBy(
        dy: Int,
        recycler: RecyclerView.Recycler,
        state: RecyclerView.State,
    ): Int {
        val consumed = super.scrollVerticallyBy(dy, recycler, state)
        if (isSpringStepping) {
            lastConsumedDy = consumed
        }
        return consumed
    }

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean,
    ): Boolean {
        if (!canScrollVertically()) {
            return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
        }
        val bounds = computeTargetBounds(child, rect) ?: return false
        val dy = computeScrollDelta(bounds.top, bounds.bottom)
        if (dy == 0) {
            clampActiveSpringForVisibleChild(bounds.top, bounds.bottom)
            return false
        }
        if (focusedChildVisible && !isFocusedChildVisibleAfterScrolling(parent, dy)) return false

        if (immediate) {
            stopSpring()
            parent.scrollBy(0, dy)
        } else {
            parent.stopScroll()
            if (spring.retarget(dy.toFloat(), System.nanoTime() / NANOS_PER_MS)) {
                scheduleNextFrame()
            }
        }
        return true
    }

    private fun clampActiveSpringForVisibleChild(targetTop: Int, targetBottom: Int) {
        if (!spring.isRunning) return
        val remaining = spring.remainingDistance
        val nowMs = System.nanoTime() / NANOS_PER_MS
        if (remaining > 0f) {
            val maxDown = max(0, targetTop - paddingTop).toFloat()
            if (remaining > maxDown) {
                spring.retarget(maxDown, nowMs)
            }
        } else if (remaining < 0f) {
            val maxUp = min(0, targetBottom - (height - paddingBottom)).toFloat()
            if (remaining < maxUp) {
                spring.retarget(maxUp, nowMs)
            }
        }
    }

    private fun scheduleNextFrame() {
        if (!frameScheduled) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(springFrameCallback)
        }
    }

    private fun stepSpring(frameTimeMs: Long) {
        frameScheduled = false
        val rv = attachedRecyclerView ?: run {
            spring.stop()
            return
        }
        if (!spring.isRunning || !rv.isAttachedToWindow) {
            spring.stop()
            return
        }

        val stepPx = spring.step(frameTimeMs)
        if (stepPx != 0) {
            isSpringStepping = true
            lastConsumedDy = 0
            try {
                rv.scrollBy(0, stepPx)
            } finally {
                isSpringStepping = false
            }
            if (lastConsumedDy != stepPx) {
                revealTopHeaderOnAttach = false
                spring.stop()
                return
            }
            if (revealTopHeaderOnAttach) {
                retargetForAttachedTopHeader(frameTimeMs)
            }
        }
        if (spring.isRunning) {
            scheduleNextFrame()
        }
    }

    private fun retargetForAttachedTopHeader(frameTimeMs: Long) {
        val header = findViewByPosition(0) ?: return
        val forceZero = scrollTopToZero
        revealTopHeaderOnAttach = false
        scrollTopToZero = false
        val dy = if (forceZero || !header.isFocusable) {
            getDecoratedTop(header) - paddingTop
        } else {
            val row = findViewByPosition(1) ?: header
            getDecoratedTop(row) - paddingTop - edgeBufferPx
        }
        if (dy < 0) {
            spring.retarget(dy.toFloat(), frameTimeMs)
        } else if (spring.remainingDistance < 0f) {
            stopSpring()
        }
    }

    private fun stopSpring() {
        revealTopHeaderOnAttach = false
        scrollTopToZero = false
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(springFrameCallback)
            frameScheduled = false
        }
        spring.stop()
    }

    private fun computeTargetBounds(child: View, rect: Rect): VerticalBounds? {
        val parentTop = paddingTop
        val parentBottom = height - paddingBottom
        val viewportHeight = parentBottom - parentTop
        if (viewportHeight <= 0) return null

        val decoratedTop = getDecoratedTop(child)
        val decoratedBottom = getDecoratedBottom(child)
        val decoratedHeight = decoratedBottom - decoratedTop
        val useWholeRow = decoratedHeight <= viewportHeight / 2

        var targetTop = if (useWholeRow) decoratedTop else child.top + rect.top - child.scrollY
        var targetBottom = if (useWholeRow) decoratedBottom else targetTop + rect.height()

        val pos = getPosition(child)
        val lastPos = itemCount - 1
        val adjustedTop = adjustTargetTopForHeader(pos, targetTop, targetBottom, viewportHeight)
        val includesTopHeader = adjustedTop != targetTop
        targetTop = adjustedTop

        val fitsWithBuffer = targetBottom - targetTop + edgeBufferPx * 2 <= viewportHeight
        if (pos > 0 && !includesTopHeader && fitsWithBuffer) targetTop -= edgeBufferPx
        if (pos < lastPos && fitsWithBuffer) targetBottom += edgeBufferPx
        return VerticalBounds(targetTop, targetBottom)
    }

    // Reveal a non-focusable section header sitting directly above the first focusable row
    // (only in lists that opt in, such as Settings preference screens).
    private fun adjustTargetTopForHeader(
        pos: Int,
        targetTop: Int,
        targetBottom: Int,
        viewportHeight: Int,
    ): Int {
        if (pos != 1 || !revealNonFocusableTopHeader) {
            revealTopHeaderOnAttach = false
            return targetTop
        }
        val header = findViewByPosition(0)
        if (header != null) {
            revealTopHeaderOnAttach = false
            if (!header.isFocusable) {
                val headerTop = getDecoratedTop(header)
                if (targetBottom - headerTop <= viewportHeight) return min(targetTop, headerTop)
            }
            return targetTop
        }
        revealTopHeaderOnAttach = true
        val estimatedTop = targetTop - topHeaderEstimatePx
        return if (targetBottom - estimatedTop <= viewportHeight) estimatedTop else targetTop
    }

    private fun computeScrollDelta(targetTop: Int, targetBottom: Int): Int {
        val offScreenTop = targetTop - paddingTop
        val offScreenBottom = targetBottom - (height - paddingBottom)
        return when {
            offScreenTop < 0 -> offScreenTop
            offScreenBottom > 0 -> min(offScreenBottom, offScreenTop)
            else -> 0
        }
    }

    private fun isFocusedChildVisibleAfterScrolling(parent: RecyclerView, dy: Int): Boolean {
        val focused = parent.focusedChild ?: return false
        val parentTop = paddingTop
        val parentBottom = height - paddingBottom
        val childTop = getDecoratedTop(focused) - dy
        val childBottom = getDecoratedBottom(focused) - dy
        return childBottom > parentTop && childTop < parentBottom
    }

    private data class VerticalBounds(val top: Int, val bottom: Int)

    private companion object {
        const val FOCUS_EDGE_BUFFER_DP = 10f
        const val TOP_HEADER_ESTIMATE_DP = 56f
        const val NANOS_PER_MS = 1_000_000L
    }
}
