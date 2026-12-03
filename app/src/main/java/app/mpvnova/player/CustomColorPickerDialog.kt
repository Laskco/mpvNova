@file:Suppress("MagicNumber")

package app.mpvnova.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.res.ResourcesCompat
import app.mpvnova.player.preferences.styleAsTvPanel
import kotlin.math.roundToInt

private val QUICK_COLOR_SWATCHES = intArrayOf(
    0xFFFF6B6B.toInt(),
    0xFFFFB37A.toInt(),
    0xFFFFD45C.toInt(),
    0xFF22D37C.toInt(),
    0xFF4DE3FF.toInt(),
    0xFF3185F5.toInt(),
    0xFFB75AFF.toInt(),
    0xFFEC70A9.toInt(),
    0xFFFFFFFF.toInt(),
)

private val RAINBOW_HUE_COLORS = intArrayOf(
    Color.RED,
    Color.YELLOW,
    Color.GREEN,
    Color.CYAN,
    Color.BLUE,
    Color.MAGENTA,
    Color.RED,
)

private const val PICKER_WIDTH_FRACTION = 0.64f
private const val PICKER_MAX_WIDTH_DP = 660f
private const val PLACEMENT_TOP_OFFSET_DP = 10f
private const val PLACEMENT_BOTTOM_OFFSET_DP = 14f
private const val HUE_MAX = 359
private const val HUE_STEP = 3
private const val HUE_FAST_STEP = 9
private const val PERCENT_MAX = 100
private const val PERCENT_STEP = 2
private const val PERCENT_FAST_STEP = 6
private const val FAST_REPEAT_THRESHOLD = 4
private const val BAR_HEIGHT_DP = 18
private const val SWATCH_OUTER_DP = 42
private const val SWATCH_DOT_DP = 26

internal enum class CustomColorPickerPlacement {
    CENTER,
    ABOVE_BAR,
    BELOW_TOP_BAR,
}

internal data class CustomColorPickerOptions(
    val title: String,
    @param:ColorInt val initialColor: Int,
    val placement: CustomColorPickerPlacement = CustomColorPickerPlacement.CENTER,
    val allowClear: Boolean = false,
    val clearLabel: String? = null,
    val onColorApplied: (Int) -> Unit,
    val onCleared: (() -> Unit)? = null,
)

internal fun showCustomColorPickerDialog(
    context: Context,
    options: CustomColorPickerOptions,
) {
    val controller = CustomColorPickerController(context, options)
    val dialog = AlertDialog.Builder(context)
        .setView(controller.rootView)
        .create()
    controller.bindDialog(dialog)
    dialog.show()
    dialog.styleAsTvPanel(applyDepth = true)
    applyCustomColorDialogPlacement(
        context = context,
        dialog = dialog,
        widthFraction = PICKER_WIDTH_FRACTION,
        maxWidthDp = PICKER_MAX_WIDTH_DP,
        placement = options.placement,
    )
    controller.requestInitialFocus()
}

internal fun applyCustomColorDialogPlacement(
    context: Context,
    dialog: AlertDialog,
    widthFraction: Float,
    maxWidthDp: Float,
    placement: CustomColorPickerPlacement,
) {
    dialog.window?.apply {
        val metrics = context.resources.displayMetrics
        val maxWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            maxWidthDp,
            metrics,
        ).toInt()
        setLayout(
            minOf((metrics.widthPixels * widthFraction).toInt(), maxWidthPx),
            WindowManager.LayoutParams.WRAP_CONTENT,
        )
        when (placement) {
            CustomColorPickerPlacement.CENTER -> setGravity(Gravity.CENTER)
            CustomColorPickerPlacement.ABOVE_BAR -> {
                setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                attributes = attributes.apply {
                    y = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        PLACEMENT_TOP_OFFSET_DP,
                        metrics,
                    ).roundToInt()
                }
            }
            CustomColorPickerPlacement.BELOW_TOP_BAR -> {
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                attributes = attributes.apply {
                    y = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        PLACEMENT_BOTTOM_OFFSET_DP,
                        metrics,
                    ).roundToInt()
                }
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
        }
    }
}

private class CustomColorPickerController(
    private val context: Context,
    private val options: CustomColorPickerOptions,
) {
    private val hsv = FloatArray(3).also { out ->
        Color.colorToHSV(options.initialColor or Color.BLACK, out)
    }
    private var hueDeg: Int = hsv[0].roundToInt().coerceIn(0, HUE_MAX)
    private var satPct: Int = (hsv[1] * PERCENT_MAX).roundToInt().coerceIn(0, PERCENT_MAX)
    private var valPct: Int = (hsv[2] * PERCENT_MAX).roundToInt().coerceIn(0, PERCENT_MAX)
    private var exactColorOverride: Int? = options.initialColor or Color.BLACK

    private lateinit var previewSwatch: View
    private lateinit var previewHexText: TextView
    private lateinit var hueRow: HsvChannelRow
    private lateinit var satRow: HsvChannelRow
    private lateinit var valRow: HsvChannelRow
    private lateinit var hexButton: Button
    private lateinit var cancelButton: Button
    private lateinit var applyButton: Button
    private var clearButton: Button? = null
    private val swatchViews = mutableListOf<Pair<Int, FrameLayout>>()

    val rootView: LinearLayout = buildRootView()

    fun bindDialog(dialog: AlertDialog) {
        hexButton.setOnClickListener {
            showHexColorKeypadDialog(
                context = context,
                initialHex = formatColorHex(currentColor()),
                placement = options.placement,
            ) { pickedColor ->
                setColor(pickedColor)
                applyButton.requestFocus()
            }
        }
        clearButton?.setOnClickListener {
            dialog.dismiss()
            StackedDialogManager.onDialogDismissed(context, dialog)
            options.onCleared?.invoke()
        }
        cancelButton.setOnClickListener { dialog.dismiss() }
        applyButton.setOnClickListener {
            val selected = currentColor()
            dialog.dismiss()
            StackedDialogManager.onDialogDismissed(context, dialog)
            options.onColorApplied(selected)
        }
    }

    fun requestInitialFocus() {
        hueRow.container.post { hueRow.container.requestFocus() }
    }

    @ColorInt
    private fun currentColor(): Int = exactColorOverride ?: Color.HSVToColor(
        floatArrayOf(
            hueDeg.toFloat(),
            satPct / PERCENT_MAX.toFloat(),
            valPct / PERCENT_MAX.toFloat(),
        ),
    )

    private fun setColor(@ColorInt color: Int) {
        val opaque = color or Color.BLACK
        val out = FloatArray(3)
        Color.colorToHSV(opaque, out)
        hueDeg = out[0].roundToInt().coerceIn(0, HUE_MAX)
        satPct = (out[1] * PERCENT_MAX).roundToInt().coerceIn(0, PERCENT_MAX)
        valPct = (out[2] * PERCENT_MAX).roundToInt().coerceIn(0, PERCENT_MAX)
        exactColorOverride = opaque
        refreshUi()
    }

    private fun buildRootView(): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = AppearanceTheme.createDialogShellDrawable(context)
            setPadding(dp(22), dp(16), dp(22), dp(16))
        }
        root.addView(buildHeader())
        root.addView(buildQuickSwatchesSection())
        root.addView(buildSlidersSection())
        root.addView(buildHintLine())
        root.addView(buildFooter())
        UiFont.applyToViewTree(root)
        AppearanceTheme.applyTextPaletteToViewTree(root)
        refreshUi()
        return root
    }

    private fun buildHeader(): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleStack.addView(TextView(context).apply {
            setText(R.string.custom_color_eyebrow)
            setTextColor(context.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
            textSize = 10.5f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
        })
        titleStack.addView(TextView(context).apply {
            text = options.title
            setTextColor(context.getColor(R.color.tv_text))
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        })
        header.addView(titleStack)
        header.addView(buildPreviewPill())
        return header
    }

    private fun buildPreviewPill(): LinearLayout {
        val cornerRadiusPx = AppearanceTheme.currentCustomization(context).cornerStyle.controlRadiusDp *
            context.resources.displayMetrics.density
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = cornerRadiusPx
                setColor(context.themedColor(R.attr.mpvSurfaceSoft, R.color.tv_surface_soft))
                setStroke(dp(1).coerceAtLeast(1), context.themedColor(R.attr.mpvStrokeStrong, R.color.tv_stroke_strong))
            }
        }
        previewSwatch = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(10)
            }
        }
        previewHexText = TextView(context).apply {
            setTextColor(context.getColor(R.color.tv_text))
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }
        pill.addView(previewSwatch)
        pill.addView(previewHexText)
        return pill
    }

    private fun buildQuickSwatchesSection(): LinearLayout {
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        section.addView(TextView(context).apply {
            setText(R.string.custom_color_quick_swatches)
            setTextColor(context.getColor(R.color.tv_text_dim))
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        swatchViews.clear()
        QUICK_COLOR_SWATCHES.forEachIndexed { index, swatchColor ->
            val holder = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(SWATCH_OUTER_DP), 1f).apply {
                    if (index > 0) marginStart = dp(4)
                }
                isFocusable = true
                isClickable = true
                background = themedDrawable(R.drawable.bg_player_title_style_tab)
                contentDescription = formatColorHex(swatchColor)
                setOnClickListener { setColor(swatchColor) }
            }
            val dot = View(context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(SWATCH_DOT_DP), dp(SWATCH_DOT_DP), Gravity.CENTER)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(swatchColor)
                    setStroke(dp(1).coerceAtLeast(1), Color.argb(120, 255, 255, 255))
                }
            }
            holder.addView(dot)
            row.addView(holder)
            swatchViews += swatchColor to holder
        }
        section.addView(row)
        return section
    }

    private fun buildSlidersSection(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            background = themedDrawable(R.drawable.bg_tv_panel_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        hueRow = buildChannelRow(
            labelRes = R.string.custom_color_hue,
            maxValue = HUE_MAX,
            step = HUE_STEP,
            fastStep = HUE_FAST_STEP,
            wrapAround = true,
            getValue = { hueDeg },
            setValue = { exactColorOverride = null; hueDeg = it; refreshUi() },
        )
        satRow = buildChannelRow(
            labelRes = R.string.custom_color_saturation,
            maxValue = PERCENT_MAX,
            step = PERCENT_STEP,
            fastStep = PERCENT_FAST_STEP,
            wrapAround = false,
            getValue = { satPct },
            setValue = { exactColorOverride = null; satPct = it; refreshUi() },
        )
        valRow = buildChannelRow(
            labelRes = R.string.custom_color_brightness,
            maxValue = PERCENT_MAX,
            step = PERCENT_STEP,
            fastStep = PERCENT_FAST_STEP,
            wrapAround = false,
            getValue = { valPct },
            setValue = { exactColorOverride = null; valPct = it; refreshUi() },
        )
        card.addView(hueRow.container)
        card.addView(satRow.container.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        })
        card.addView(valRow.container.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        })
        return card
    }

    @Suppress("LongParameterList")
    private fun buildChannelRow(
        @StringRes labelRes: Int,
        maxValue: Int,
        step: Int,
        fastStep: Int,
        wrapAround: Boolean,
        getValue: () -> Int,
        setValue: (Int) -> Unit,
    ): HsvChannelRow {
        val (topRow, valueView) = buildChannelHeader(labelRes)
        val barView = HsvGradientBarView(context) { fraction ->
            setValue((fraction * maxValue).roundToInt().coerceIn(0, maxValue))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(BAR_HEIGHT_DP),
            ).apply { topMargin = dp(6) }
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = themedDrawable(R.drawable.bg_player_title_style_tab)
            isFocusable = true
            isClickable = true
            addView(topRow)
            addView(barView)
            setOnKeyListener { _, keyCode, event ->
                handleChannelStepKey(event, keyCode, maxValue, step, fastStep, wrapAround, getValue, setValue)
            }
        }
        return HsvChannelRow(container, valueView, barView)
    }

    private fun buildChannelHeader(@StringRes labelRes: Int): Pair<LinearLayout, TextView> {
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val labelView = TextView(context).apply {
            setText(labelRes)
            setTextColor(context.getColor(R.color.tv_text))
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valueView = TextView(context).apply {
            setTextColor(context.getColor(R.color.tv_text_dim))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
        }
        topRow.addView(labelView)
        topRow.addView(valueView)
        return topRow to valueView
    }

    @Suppress("LongParameterList")
    private fun handleChannelStepKey(
        event: KeyEvent,
        keyCode: Int,
        maxValue: Int,
        step: Int,
        fastStep: Int,
        wrapAround: Boolean,
        getValue: () -> Int,
        setValue: (Int) -> Unit,
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val deltaStep = if (event.repeatCount >= FAST_REPEAT_THRESHOLD) fastStep else step
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            else -> return false
        }
        val raw = getValue() + direction * deltaStep
        val next = if (wrapAround) Math.floorMod(raw, maxValue + 1) else raw.coerceIn(0, maxValue)
        setValue(next)
        return true
    }

    private fun buildHintLine(): TextView = TextView(context).apply {
        setText(R.string.custom_color_slider_hint)
        setTextColor(context.getColor(R.color.tv_text_mute))
        textSize = 11f
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) }
    }

    private fun buildFooter(): LinearLayout {
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        hexButton = createFooterButton(context.getString(R.string.custom_color_enter_hex))
        footer.addView(hexButton)
        if (options.allowClear) {
            val resetLabel = options.clearLabel ?: context.getString(R.string.custom_color_use_default)
            clearButton = createFooterButton(resetLabel).also { btn ->
                (btn.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
                footer.addView(btn)
            }
        }
        footer.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        cancelButton = createFooterButton(context.getString(R.string.dialog_cancel))
        footer.addView(cancelButton)
        applyButton = createFooterButton(context.getString(R.string.custom_color_apply)).apply {
            isActivated = true
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        }
        footer.addView(applyButton)
        return footer
    }

    private fun createFooterButton(label: String): Button = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 12.5f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(context.getColor(R.color.tv_text))
        background = themedDrawable(R.drawable.bg_player_title_style_action)
        minHeight = dp(40)
        minimumHeight = dp(40)
        minWidth = dp(88)
        minimumWidth = dp(88)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun refreshUi() {
        val color = currentColor()
        previewHexText.text = formatColorHex(color)
        previewSwatch.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(1).coerceAtLeast(1), Color.argb(140, 255, 255, 255))
        }
        swatchViews.forEach { (swatchColor, view) ->
            val matched = (swatchColor and 0xFFFFFF) == (color and 0xFFFFFF)
            if (view.isActivated != matched) view.isActivated = matched
            if (view.isSelected != matched) view.isSelected = matched
        }
        hueRow.valueView.text = context.getString(R.string.custom_color_value_degrees, hueDeg)
        hueRow.barView.update(RAINBOW_HUE_COLORS, hueDeg / HUE_MAX.toFloat())

        val valFloat = valPct / PERCENT_MAX.toFloat()
        val satStart = Color.HSVToColor(floatArrayOf(hueDeg.toFloat(), 0f, valFloat))
        val satEnd = Color.HSVToColor(floatArrayOf(hueDeg.toFloat(), 1f, valFloat))
        satRow.valueView.text = context.getString(R.string.custom_color_value_percent, satPct)
        satRow.barView.update(intArrayOf(satStart, satEnd), satPct / PERCENT_MAX.toFloat())

        val satFloat = satPct / PERCENT_MAX.toFloat()
        val valEnd = Color.HSVToColor(floatArrayOf(hueDeg.toFloat(), satFloat, 1f))
        valRow.valueView.text = context.getString(R.string.custom_color_value_percent, valPct)
        valRow.barView.update(intArrayOf(Color.BLACK, valEnd), valFloat)
    }

    private fun themedDrawable(resId: Int) =
        ResourcesCompat.getDrawable(context.resources, resId, context.theme)

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()
}

private data class HsvChannelRow(
    val container: LinearLayout,
    val valueView: TextView,
    val barView: HsvGradientBarView,
)

private class HsvGradientBarView(
    context: Context,
    private val onFractionChanged: (Float) -> Unit,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val trackHeightPx = 10f * density
    private val thumbRadiusPx = 7.5f * density
    private val trackRect = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(90, 255, 255, 255)
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val thumbRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.argb(210, 12, 14, 18)
    }
    private var colors: IntArray = intArrayOf(Color.BLACK, Color.WHITE)
    private var fraction: Float = 0f
    private var shaderWidth: Int = -1

    fun update(gradientColors: IntArray, valueFraction: Float) {
        colors = gradientColors
        fraction = valueFraction.coerceIn(0f, 1f)
        shaderWidth = -1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val inset = thumbRadiusPx + 2f * density
        val left = inset
        val right = (w - inset).coerceAtLeast(left + 1f)
        val centerY = h / 2f
        val halfTrack = trackHeightPx / 2f
        trackRect.set(left, centerY - halfTrack, right, centerY + halfTrack)
        if (shaderWidth != w) {
            trackPaint.shader = LinearGradient(
                left,
                centerY,
                right,
                centerY,
                colors,
                null,
                Shader.TileMode.CLAMP,
            )
            shaderWidth = w
        }
        val radius = halfTrack
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)
        canvas.drawRoundRect(trackRect, radius, radius, borderPaint)
        val thumbX = left + (right - left) * fraction
        canvas.drawCircle(thumbX, centerY, thumbRadiusPx, thumbFillPaint)
        canvas.drawCircle(thumbX, centerY, thumbRadiusPx, thumbRimPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val inset = thumbRadiusPx + 2f * density
        val span = (width - inset * 2f).coerceAtLeast(1f)
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val nextFraction = ((event.x - inset) / span).coerceIn(0f, 1f)
                onFractionChanged(nextFraction)
                true
            }
            else -> super.onTouchEvent(event)
        }
    }
}
