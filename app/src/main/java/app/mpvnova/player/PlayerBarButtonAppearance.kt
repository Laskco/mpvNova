package app.mpvnova.player

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.ImageView
import androidx.core.content.res.ResourcesCompat

internal fun MPVActivity.playerBarButtonBackground(
    view: View,
    style: PlayerUiCustomization,
    original: Drawable?,
): Drawable? {
    val image = view as? ImageView
    // ImageButton originally centered the icon at its intrinsic size, without filling the padding box.
    image?.apply {
        scaleType = ImageView.ScaleType.CENTER
        imageMatrix = null
    }
    val iconPercent = if (view.id == R.id.playBtn) style.primaryPlayIconSizePercent else style.otherIconSizePercent
    val customFocus = style.buttonFocusOutlineWidthDp != DEFAULT_BUTTON_FOCUS_OUTLINE_WIDTH_DP ||
        style.buttonFocusHighlightOpacityPercent != DEFAULT_BUTTON_FOCUS_HIGHLIGHT_OPACITY_PERCENT ||
        style.buttonFocusEnlargementPercent != DEFAULT_PLAYER_BAR_SCALE_PERCENT ||
        AppearanceTheme.currentCustomization(this).customAccentHex != null
    val background = if (customFocus) {
        val focused = playerBarFocusDrawable(style, image != null)
        StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), original)
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(android.R.attr.state_activated), focused)
            addState(intArrayOf(android.R.attr.state_selected), focused)
            addState(intArrayOf(), original)
        }
    } else {
        val focusedRes = if (image != null && style.buttonTreatment != PlayerButtonTreatment.BLOCK) {
            R.drawable.bg_tv_player_icon_button_focused
        } else {
            R.drawable.bg_tv_player_button_focused
        }
        // Decorate only player-bar instances; shared dialog selectors keep their semantics.
        StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), original)
            addState(
                intArrayOf(android.R.attr.state_activated),
                ResourcesCompat.getDrawable(resources, focusedRes, theme),
            )
            addState(intArrayOf(), original)
        }
    }
    val needsIconTransform = iconPercent != DEFAULT_PLAYER_BAR_SCALE_PERCENT ||
        style.buttonFocusEnlargementPercent != DEFAULT_PLAYER_BAR_SCALE_PERCENT
    if (image == null || !needsIconTransform) {
        return background
    }
    // Only the image matrix changes. View dimensions, padding and focus navigation stay fixed.
    return PlayerBarIconBackground(background, image, iconPercent, style.buttonFocusEnlargementPercent)
}

private fun MPVActivity.playerBarFocusDrawable(style: PlayerUiCustomization, isIcon: Boolean): Drawable {
    val density = resources.displayMetrics.density
    val opacity = style.buttonFocusHighlightOpacityPercent / MAX_PERCENT.toFloat()
    fun Int.withHighlightOpacity(): Int = Color.argb(
        (Color.alpha(this) * opacity).toInt(), Color.red(this), Color.green(this), Color.blue(this),
    )
    val outer = GradientDrawable().apply {
        shape = if (isIcon) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        cornerRadius = FOCUS_OUTER_RADIUS_DP * density
        setColor(themedColor(R.attr.mpvFocusWashSoft, R.color.tv_surface_soft).withHighlightOpacity())
    }
    val washStart = themedColor(R.attr.mpvFocusWash, R.color.tv_focus_wash).withHighlightOpacity()
    val washEnd = themedColor(R.attr.mpvFocusWashSoft, R.color.tv_focus_wash_soft).withHighlightOpacity()
    val inner = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(washStart, washEnd),
    ).apply {
        shape = if (isIcon) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        cornerRadius = FOCUS_INNER_RADIUS_DP * density
        setStroke(
            (style.buttonFocusOutlineWidthDp * density).toInt(),
            themedColor(R.attr.mpvStrokeFocus, R.color.tv_stroke_strong),
        )
    }
    val enlargementRange = MAX_BUTTON_FOCUS_ENLARGEMENT_PERCENT - MIN_BUTTON_FOCUS_ENLARGEMENT_PERCENT
    val remainingInsetFraction =
        (MAX_BUTTON_FOCUS_ENLARGEMENT_PERCENT - style.buttonFocusEnlargementPercent) / enlargementRange.toFloat()
    val inset = (FOCUS_INNER_INSET_DP * density * remainingInsetFraction).toInt()
    return LayerDrawable(arrayOf(outer, inner)).apply { setLayerInset(1, inset, inset, inset, inset) }
}

private class PlayerBarIconBackground(
    background: Drawable,
    private val image: ImageView,
    private val iconPercent: Int,
    private val enlargementPercent: Int,
) : LayerDrawable(arrayOf(background)) {
    private val matrix = Matrix()
    private var lastIcon: Drawable? = null
    private var lastWidth = -1
    private var lastHeight = -1
    private var lastFocused = false

    init {
        if (image.scaleType != ImageView.ScaleType.MATRIX) {
            image.scaleType = ImageView.ScaleType.MATRIX
        }
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        updateIconMatrix()
    }

    override fun onStateChange(state: IntArray): Boolean {
        val changed = super.onStateChange(state)
        updateIconMatrix()
        return changed
    }

    override fun draw(canvas: Canvas) {
        updateIconMatrix()
        super.draw(canvas)
    }

    private fun updateIconMatrix() {
        val icon = image.drawable ?: return
        if (icon.intrinsicWidth > 0 && icon.intrinsicHeight > 0) {
            val focused = image.isEnabled &&
                (image.isFocused || image.isActivated || image.isSelected || image.isPressed)
            val sameBounds = image.width == lastWidth && image.height == lastHeight
            if (icon !== lastIcon || !sameBounds || focused != lastFocused) {
                updateIconMatrix(icon, focused)
            }
        }
    }

    private fun updateIconMatrix(icon: Drawable, focused: Boolean) {
        val contentWidth = (image.width - image.paddingLeft - image.paddingRight).toFloat()
        val contentHeight = (image.height - image.paddingTop - image.paddingBottom).toFloat()
        if (contentWidth <= 0f || contentHeight <= 0f) return
        lastIcon = icon
        lastWidth = image.width
        lastHeight = image.height
        lastFocused = focused
        val emphasis = if (focused) enlargementPercent / MAX_PERCENT.toFloat() else 1f
        val density = image.resources.displayMetrics.density
        val maxScale = minOf(
            (image.width - ICON_DRAWING_INSET_DP * density).coerceAtLeast(0f) / icon.intrinsicWidth,
            (image.height - ICON_DRAWING_INSET_DP * density).coerceAtLeast(0f) / icon.intrinsicHeight,
        )
        val scale = (iconPercent / MAX_PERCENT.toFloat() * emphasis).coerceAtMost(maxScale)
        matrix.setScale(scale, scale)
        matrix.postTranslate(
            (contentWidth - icon.intrinsicWidth * scale) / 2f,
            (contentHeight - icon.intrinsicHeight * scale) / 2f,
        )
        if (image.imageMatrix != matrix) image.imageMatrix = matrix
    }
}

private const val FOCUS_OUTER_RADIUS_DP = 16f
private const val FOCUS_INNER_RADIUS_DP = 14f
private const val FOCUS_INNER_INSET_DP = 2f
private const val ICON_DRAWING_INSET_DP = 4f
