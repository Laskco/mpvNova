package app.mpvnova.player

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.roundToInt

private const val MIN_THUMB_HEIGHT_DP = 48
private const val SCROLLBAR_FADE_DELAY_MS = 1200L
private const val SCROLLBAR_FADE_DURATION_MS = 240L
// Re-sync passes scheduled after a layout pass: covers the initial layout
// (post), settle-after-measure (100ms), and post-anim reveal (180ms).
private const val SYNC_RESCHEDULE_SHORT_MS = 100L
private const val SYNC_RESCHEDULE_MEDIUM_MS = 180L

internal data class StableScrollbarMetrics(
    val range: Int,
    val extent: Int,
    val offset: Int,
)

internal interface StableScrollbarMetricsProvider {
    fun stableScrollbarMetrics(recyclerView: RecyclerView): StableScrollbarMetrics?
}

@Suppress("TooManyFunctions")
object TvScrollbars {
    private val fadeRunnables = WeakHashMap<View, Runnable>()
    private val lastOffsets = WeakHashMap<View, Int>()

    @JvmStatic
    fun bind(scrollView: ScrollView, thumb: View) {
        scrollView.isVerticalScrollBarEnabled = false
        lastOffsets[scrollView] = scrollView.scrollY
        val scrollListener = android.view.ViewTreeObserver.OnScrollChangedListener {
            if (!scrollView.isAttachedToWindow || !scrollView.isShown) return@OnScrollChangedListener
            val offset = scrollView.scrollY
            updateScrollViewThumb(
                thumb = thumb,
                scrollView = scrollView,
                reveal = lastOffsets[scrollView]?.let { it != offset } == true
            )
            lastOffsets[scrollView] = offset
        }
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!scrollView.isAttachedToWindow || !scrollView.isShown) return@OnLayoutChangeListener
            updateScrollViewThumb(thumb, scrollView, reveal = false)
        }
        scrollView.viewTreeObserver.addOnScrollChangedListener(scrollListener)
        scrollView.addOnLayoutChangeListener(layoutListener)
        scrollView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit

            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                if (scrollView.viewTreeObserver.isAlive) {
                    scrollView.viewTreeObserver.removeOnScrollChangedListener(scrollListener)
                }
                scrollView.removeOnLayoutChangeListener(layoutListener)
                lastOffsets.remove(scrollView)
            }
        })
        revealAfterLayout(scrollView, thumb)
    }

    @JvmStatic
    fun bind(recyclerView: RecyclerView, thumb: View) {
        recyclerView.isVerticalScrollBarEnabled = false
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (!recyclerView.isShown) return
                updateRecyclerThumb(thumb, recyclerView, reveal = dy != 0)
            }
        })
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!recyclerView.isShown) return@addOnLayoutChangeListener
            updateRecyclerThumb(thumb, recyclerView, reveal = false)
        }
        revealAfterLayout(recyclerView, thumb)
    }

    @JvmStatic
    fun refresh(scrollView: View, thumb: View) {
        when (scrollView) {
            is RecyclerView -> updateRecyclerThumb(thumb, scrollView, reveal = true)
            is ScrollView -> updateScrollViewThumb(thumb, scrollView, reveal = true)
        }
    }

    @JvmStatic
    fun sync(scrollView: View, thumb: View) {
        when (scrollView) {
            is RecyclerView -> updateRecyclerThumb(thumb, scrollView, reveal = false)
            is ScrollView -> {
                updateScrollViewThumb(thumb, scrollView, reveal = false)
                lastOffsets[scrollView] = scrollView.scrollY
            }
        }
    }

    @JvmStatic
    fun revealAfterLayout(scrollView: View, thumb: View) {
        thumb.post { if (scrollView.isAttachedToWindow && scrollView.isShown) sync(scrollView, thumb) }
        thumb.postDelayed(
            { if (scrollView.isAttachedToWindow && scrollView.isShown) sync(scrollView, thumb) },
            SYNC_RESCHEDULE_SHORT_MS
        )
        thumb.postDelayed(
            { if (scrollView.isAttachedToWindow && scrollView.isShown) refresh(scrollView, thumb) },
            SYNC_RESCHEDULE_MEDIUM_MS
        )
    }

    @JvmStatic
    fun resetThumb(thumb: View) {
        cancelFade(thumb)
        thumb.animate().cancel()
        thumb.alpha = 0f
        thumb.translationY = 0f
        thumb.visibility = View.INVISIBLE
    }

    private fun updateScrollViewThumb(thumb: View, scrollView: ScrollView, reveal: Boolean) {
        if (!scrollView.isAttachedToWindow || !scrollView.isShown) return
        val child = scrollView.getChildAt(0) ?: run {
            hideThumb(thumb)
            return
        }
        val extent = scrollView.height - scrollView.paddingTop - scrollView.paddingBottom
        val range = child.bottom
        val maxOffset = max(0, range - extent)
        updateThumb(
            thumb = thumb,
            range = range,
            extent = extent,
            offset = scrollView.scrollY.coerceIn(0, maxOffset),
            maxOffset = maxOffset,
            isScrollable = scrollView.canScrollVertically(-1) || scrollView.canScrollVertically(1),
            reveal = reveal
        )
    }

    private fun updateRecyclerThumb(thumb: View, recyclerView: RecyclerView, reveal: Boolean) {
        if (!recyclerView.isAttachedToWindow || !recyclerView.isShown) return
        val stableMetrics = (recyclerView.adapter as? StableScrollbarMetricsProvider)
            ?.stableScrollbarMetrics(recyclerView)
        val range = stableMetrics?.range ?: recyclerView.computeVerticalScrollRange()
        val extent = stableMetrics?.extent ?: recyclerView.computeVerticalScrollExtent()
        val offset = stableMetrics?.offset ?: recyclerView.computeVerticalScrollOffset()
        val maxOffset = max(0, range - extent)
        updateThumb(
            thumb = thumb,
            range = range,
            extent = extent,
            offset = offset.coerceIn(0, maxOffset),
            maxOffset = maxOffset,
            isScrollable = maxOffset > 0 &&
                (recyclerView.canScrollVertically(-1) || recyclerView.canScrollVertically(1) || stableMetrics != null),
            reveal = reveal
        )
    }

    @Suppress("ReturnCount")
    private fun updateThumb(
        thumb: View,
        range: Int,
        extent: Int,
        offset: Int,
        maxOffset: Int,
        isScrollable: Boolean,
        reveal: Boolean
    ) {
        val parent = thumb.parent as? View ?: return
        val margins = thumb.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val trackHeight = parent.height -
            parent.paddingTop -
            parent.paddingBottom -
            margins.topMargin -
            margins.bottomMargin

        @Suppress("ComplexCondition")
        if (trackHeight <= 0 || range <= extent || maxOffset <= 0 || !isScrollable) {
            hideThumb(thumb)
            return
        }

        val density = thumb.resources.displayMetrics.density
        val minHeight = (MIN_THUMB_HEIGHT_DP * density).roundToInt()
        val thumbHeight = max(minHeight, (trackHeight * extent.toFloat() / range).roundToInt())
            .coerceAtMost(trackHeight)
        val baseHeight = thumb.height.takeIf { it > 0 }
            ?: thumb.layoutParams.height.takeIf { it > 0 }
            ?: minHeight
        val targetScaleY = thumbHeight.toFloat() / baseHeight.toFloat()
        if (thumb.pivotY != 0f) {
            thumb.pivotY = 0f
        }
        if (thumb.scaleY != targetScaleY) {
            thumb.scaleY = targetScaleY
        }

        val travel = trackHeight - thumbHeight
        thumb.translationY = (travel * offset.toFloat() / maxOffset)
            .coerceIn(0f, travel.toFloat())
        if (reveal) {
            showThenHideThumb(thumb)
        }
    }

    private fun showThenHideThumb(thumb: View) {
        val fadeRunnable = fadeRunnables.getOrPut(thumb) {
            Runnable {
                thumb.animate()
                    .alpha(0f)
                    .setDuration(SCROLLBAR_FADE_DURATION_MS)
                    .withLayer()
                    .withEndAction {
                        thumb.visibility = View.INVISIBLE
                    }
                    .start()
            }
        }
        thumb.removeCallbacks(fadeRunnable)
        if (thumb.alpha < 1f) {
            thumb.animate().cancel()
            thumb.alpha = 1f
        }
        if (thumb.visibility != View.VISIBLE) {
            thumb.visibility = View.VISIBLE
        }
        thumb.postDelayed(fadeRunnable, SCROLLBAR_FADE_DELAY_MS)
    }

    private fun hideThumb(thumb: View) {
        cancelFade(thumb)
        if (thumb.alpha != 0f) {
            thumb.alpha = 0f
        }
        if (thumb.visibility != View.INVISIBLE) {
            thumb.visibility = View.INVISIBLE
        }
    }

    private fun cancelFade(thumb: View) {
        fadeRunnables[thumb]?.let { thumb.removeCallbacks(it) }
        if (thumb.alpha > 0f && thumb.alpha < 1f) {
            thumb.animate().cancel()
        }
    }
}

internal fun androidx.fragment.app.Fragment.resetSettingsScrollbarThumb() {
    activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
        TvScrollbars.resetThumb(thumb)
        thumb.scaleY = 1f
    }
}
