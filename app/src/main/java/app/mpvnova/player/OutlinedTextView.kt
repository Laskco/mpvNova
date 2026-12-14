package app.mpvnova.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Gravity
import android.widget.TextView
import androidx.appcompat.app.AppCompatViewInflater
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.appcompat.widget.AppCompatCheckedTextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.appcompat.widget.AppCompatTextView
import kotlin.math.ceil

private object OutlinedTextPainter {
    private const val SHADOW_RADIUS_DP = 1.25f
    private const val SHADOW_OFFSET_Y_DP = 0.75f
    private const val SHADOW_COLOR = 0xB3000000.toInt()

    fun draw(
        view: TextView,
        effects: OutlinedTextEffects,
        outlineColors: ColorStateList,
        drawText: () -> Unit,
    ) {
        val paint = view.paint
        paint.isAntiAlias = true
        paint.isSubpixelText = true
        paint.isDither = true
        val fillColors = view.textColors
        val originalStyle = paint.style
        val originalStrokeWidth = paint.strokeWidth
        val originalStrokeJoin = paint.strokeJoin
        val density = view.resources.displayMetrics.density

        if (effects.outlineWidthDp > 0f && Color.alpha(effects.outlineColor) > 0) {
            view.setTextColor(outlineColors)
            if (view.shadowRadius != 0f || view.shadowColor != Color.TRANSPARENT) {
                view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (density * effects.outlineWidthDp).coerceAtLeast(1f)
            paint.strokeJoin = Paint.Join.ROUND
            drawText()
        }

        view.setTextColor(fillColors)
        val shadowRadius = density * effects.shadowRadiusDp
        val shadowDy = density * effects.shadowOffsetYDp
        if (
            view.shadowRadius != shadowRadius ||
            view.shadowDx != 0f ||
            view.shadowDy != shadowDy ||
            view.shadowColor != effects.shadowColor
        ) {
            view.setShadowLayer(shadowRadius, 0f, shadowDy, effects.shadowColor)
        }
        paint.style = Paint.Style.FILL
        drawText()

        view.setTextColor(fillColors)
        paint.style = originalStyle
        paint.strokeWidth = originalStrokeWidth
        paint.strokeJoin = originalStrokeJoin
    }

    fun applyShadow(view: TextView) {
        val density = view.resources.displayMetrics.density
        val radius = density * SHADOW_RADIUS_DP
        val dy = density * SHADOW_OFFSET_Y_DP
        val sameOffset = view.shadowDx == 0f && view.shadowDy == dy
        val sameStyle = view.shadowRadius == radius && view.shadowColor == SHADOW_COLOR
        if (sameOffset && sameStyle) return
        view.setShadowLayer(radius, 0f, dy, SHADOW_COLOR)
    }
}

internal data class OutlinedTextEffects(
    val outlineWidthDp: Float,
    val outlineColor: Int,
    val shadowRadiusDp: Float,
    val shadowOffsetYDp: Float,
    val shadowColor: Int,
)

class OutlinedTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {
    private var suppressInvalidation = false
    private var outlineColorStateList: ColorStateList = ColorStateList.valueOf(Color.TRANSPARENT)
    internal var textEffects: OutlinedTextEffects? = null
        private set

    init {
        if (StackedDialogManager.findHostActivity(context) !is MainActivity) {
            OutlinedTextPainter.applyShadow(this)
        }
    }

    internal fun setTextEffects(
        outlineWidthDp: Float,
        outlineColor: Int,
        shadowRadiusDp: Float,
        shadowOffsetYDp: Float,
        shadowColor: Int,
    ) {
        val effects = OutlinedTextEffects(
            outlineWidthDp = outlineWidthDp,
            outlineColor = outlineColor,
            shadowRadiusDp = shadowRadiusDp,
            shadowOffsetYDp = shadowOffsetYDp,
            shadowColor = shadowColor,
        )
        if (textEffects == effects) return
        if (outlineColorStateList.defaultColor != outlineColor) {
            outlineColorStateList = ColorStateList.valueOf(outlineColor)
        }
        textEffects = effects
        val density = resources.displayMetrics.density
        val targetRadius = density * shadowRadiusDp
        val targetDy = density * shadowOffsetYDp
        if (
            this.shadowRadius != targetRadius ||
            this.shadowDx != 0f ||
            this.shadowDy != targetDy ||
            this.shadowColor != shadowColor
        ) {
            setShadowLayer(targetRadius, 0f, targetDy, shadowColor)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val effects = textEffects
        if (effects == null || effects.outlineWidthDp <= 0f || Color.alpha(effects.outlineColor) == 0) {
            super.onDraw(canvas)
            return
        }
        suppressInvalidation = true
        try {
            OutlinedTextPainter.draw(this, effects, outlineColorStateList) { super.onDraw(canvas) }
        } finally {
            suppressInvalidation = false
        }
    }

    override fun invalidate() {
        if (!suppressInvalidation) super.invalidate()
    }
}

class OutlinedButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.buttonStyle,
) : AppCompatButton(context, attrs, defStyleAttr) {
    private val glyphSlackPx = GLYPH_SLACK_DP.dpToPx(context)

    init {
        if (StackedDialogManager.findHostActivity(context) !is MainActivity) {
            OutlinedTextPainter.applyShadow(this)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        if (widthMode == MeasureSpec.EXACTLY) return
        val raw = text ?: return
        if (raw.isEmpty() || (layout?.lineCount ?: 1) > 1) return
        val displayed = transformationMethod?.getTransformation(raw, this) ?: raw
        if (displayed.isEmpty() || displayed.contains('\n')) return
        val paintWidth = ceil(paint.measureText(displayed, 0, displayed.length)).toInt()
        val horizontalChrome = compoundPaddingLeft + compoundPaddingRight
        val neededWidth = paintWidth + horizontalChrome + glyphSlackPx
        if (neededWidth <= measuredWidth) return
        val finalWidth = if (widthMode == MeasureSpec.AT_MOST) {
            neededWidth.coerceAtMost(MeasureSpec.getSize(widthMeasureSpec))
        } else {
            neededWidth
        }
        if (finalWidth > measuredWidth) {
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(finalWidth, MeasureSpec.EXACTLY),
                heightMeasureSpec,
            )
        }
    }

    private companion object {
        const val GLYPH_SLACK_DP = 8
    }
}

/**
 * Single-line shell pill chip built on [AppCompatTextView] rather than `Button` to avoid
 * theme button-style padding/textAppearance interference and Android 11 right-edge glyph clipping.
 * Reserves horizontal breathing room inside the measured width (rather than pure padding) so
 * [TextView.onDraw]'s padded clip rect never slices the rightmost character while keeping the
 * same visual 12dp side inset.
 */
class ShellChipButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatTextView(context, attrs, defStyleAttr) {
    private val innerPadPx = INNER_H_PAD_DP.dpToPx(context)
    private val breathingRoomPx = BREATHING_H_DP.dpToPx(context)

    init {
        gravity = Gravity.CENTER
        textAlignment = TEXT_ALIGNMENT_GRAVITY
        isAllCaps = false
        maxLines = 1
        ellipsize = null
        includeFontPadding = false
        letterSpacing = 0f
        minWidth = 0
        minimumWidth = 0
        setPadding(innerPadPx, 0, innerPadPx, 0)
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        if (widthMode == MeasureSpec.EXACTLY) return
        val label = text?.toString().orEmpty()
        val paintWidth = if (label.isEmpty()) 0 else ceil(paint.measureText(label)).toInt()
        val baseWidth = maxOf(measuredWidth, paintWidth + paddingLeft + paddingRight)
        val desiredWidth = baseWidth + breathingRoomPx
        val finalWidth = if (widthMode == MeasureSpec.AT_MOST) {
            desiredWidth.coerceAtMost(MeasureSpec.getSize(widthMeasureSpec))
        } else {
            desiredWidth
        }
        if (finalWidth != measuredWidth) {
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(finalWidth, MeasureSpec.EXACTLY),
                heightMeasureSpec,
            )
        }
    }

    private companion object {
        const val INNER_H_PAD_DP = 4
        const val BREATHING_H_DP = 16
    }
}

class OutlinedAppCompatViewInflater : AppCompatViewInflater() {
    override fun createTextView(context: Context, attrs: AttributeSet): AppCompatTextView =
        OutlinedTextView(context, attrs).also(::applyTextDefaults)

    override fun createButton(context: Context, attrs: AttributeSet): AppCompatButton =
        OutlinedButton(context, attrs).also(::applyTextDefaults)

    override fun createEditText(context: Context, attrs: AttributeSet): AppCompatEditText =
        AppCompatEditText(context, attrs).also(::applyTextDefaults)

    override fun createCheckBox(context: Context, attrs: AttributeSet): AppCompatCheckBox =
        AppCompatCheckBox(context, attrs).also(::applyTextDefaults)

    override fun createRadioButton(context: Context, attrs: AttributeSet): AppCompatRadioButton =
        AppCompatRadioButton(context, attrs).also(::applyTextDefaults)

    override fun createCheckedTextView(context: Context, attrs: AttributeSet): AppCompatCheckedTextView =
        AppCompatCheckedTextView(context, attrs).also(::applyTextDefaults)

    override fun createImageView(context: Context, attrs: AttributeSet): AppCompatImageView =
        AppCompatImageView(context, attrs)

    override fun createImageButton(context: Context, attrs: AttributeSet): AppCompatImageButton =
        AppCompatImageButton(context, attrs)

    private fun applyTextDefaults(view: TextView) {
        UiFont.applyToTextView(view)
        AppearanceTheme.applyTextPalette(view)
    }
}
