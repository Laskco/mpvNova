package app.mpvnova.player

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import app.mpvnova.player.databinding.DialogPlayerTitleStyleControlBinding

internal class ColorThemeStudioControls(
    private val activity: MPVActivity,
    private val currentStyle: () -> ColorThemeCustomization,
    private val onApplyStyle: (ColorThemeCustomization, String?) -> Unit,
) {
    private val swatchTiles = mutableListOf<Pair<AppearanceColorChoice, View>>()
    private val controlViews = mutableListOf<ColorThemeControlView>()
    private val sectionHeadings = mutableListOf<TextView>()
    private var customAccentTile: LinearLayout? = null
    private var customAccentDot: View? = null
    private var customAccentValue: TextView? = null
    private var previewCard: LinearLayout? = null
    private var previewEyebrow: TextView? = null
    private var previewFocusChip: TextView? = null
    private var previewActiveDot: View? = null
    private var previewActiveLabel: TextView? = null

    fun buildAccentTab(container: LinearLayout) {
        sectionHeadings += addHeading(container, R.string.color_theme_section_accent_palette, false)
        buildAccentGrid(container)
        buildCustomAccentRow(container)
        sectionHeadings += addHeading(container, R.string.color_theme_section_focus_active, true)
        renderControls(container, focusAndActiveControls(), FOCUS_CONTROLS_PER_ROW)
        updateValuesInPlace()
    }

    fun buildSurfacesTab(container: LinearLayout) {
        sectionHeadings += addHeading(container, R.string.color_theme_section_surface_glass, false)
        renderControls(container, surfaceGlassControls(), SURFACE_CONTROLS_PER_ROW)
        sectionHeadings += addHeading(container, R.string.color_theme_section_window_system, true)
        renderControls(container, windowAndSystemControls(), WINDOW_CONTROLS_PER_ROW)
        updateValuesInPlace()
    }

    fun buildTextTab(container: LinearLayout) {
        sectionHeadings += addHeading(container, R.string.color_theme_section_text_palette, false)
        renderControls(container, textControls(), TEXT_CONTROLS_PER_ROW)
        sectionHeadings += addHeading(container, R.string.color_theme_section_preview, true)
        buildLivePreviewCard(container)
        updateValuesInPlace()
        refreshLivePreview()
    }

    fun updateValuesInPlace() {
        val style = currentStyle()
        val activeAccent = style.accentId
        val hasCustomAccent = style.customAccentHex != null
        swatchTiles.forEach { (choice, tile) ->
            val selected = !hasCustomAccent && choice.value == activeAccent
            if (tile.isSelected != selected) tile.isSelected = selected
            if (tile.isActivated != selected) tile.isActivated = selected
        }
        customAccentTile?.let { tile ->
            if (tile.isSelected != hasCustomAccent) tile.isSelected = hasCustomAccent
            if (tile.isActivated != hasCustomAccent) tile.isActivated = hasCustomAccent
        }
        val dotColor = parseCustomHexColor(style.customAccentHex)
            ?: appearanceColorChoice(activeAccent).color
        customAccentDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
            setStroke(activity.playerUiDp(1).coerceAtLeast(1), SWATCH_RIM_OVERLAY)
        }
        customAccentValue?.setTextIfChanged(
            style.customAccentHex ?: activity.getString(R.string.custom_color_pick_hint),
        )
        controlViews.forEach { entry ->
            entry.binding.titleStyleControlValue.setTextIfChanged(entry.control.value())
        }
    }

    fun refreshTheme() {
        val accentHot = activity.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot)
        val textPrimary = activity.themedColor(R.attr.mpvTextPrimary, R.color.tv_text)
        val iconTint = ColorStateList.valueOf(textPrimary)
        sectionHeadings.forEach { it.setTextColor(accentHot) }
        swatchTiles.forEach { (_, tile) ->
            tile.background = themedDrawable(R.drawable.bg_player_title_style_tab)
        }
        customAccentTile?.background = themedDrawable(R.drawable.bg_player_title_style_tab)
        controlViews.forEach { entry ->
            val b = entry.binding
            b.root.background = themedDrawable(R.drawable.bg_player_title_style_control)
            b.titleStyleControlPrevious.background = themedDrawable(R.drawable.bg_player_title_style_step)
            b.titleStyleControlNext.background = themedDrawable(R.drawable.bg_player_title_style_step)
            b.titleStyleControlValue.background = themedDrawable(R.drawable.bg_player_title_style_value)
            b.titleStyleControlPrevious.imageTintList = iconTint
            b.titleStyleControlNext.imageTintList = iconTint
        }
        refreshLivePreview()
    }

    private fun buildAccentGrid(container: LinearLayout) {
        swatchTiles.clear()
        appearanceColorChoices.chunked(SWATCHES_PER_ROW).forEach { chunk ->
            val row = activity.newPlayerUiEditorRow(container)
            chunk.forEach { choice ->
                val tile = createSwatchTile(choice)
                row.addView(tile)
                swatchTiles += choice to tile
            }
            repeat(SWATCHES_PER_ROW - chunk.size) {
                row.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            }
        }
    }

    private fun createSwatchTile(choice: AppearanceColorChoice): LinearLayout {
        val dp = activity::playerUiDp
        return LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(SWATCH_TILE_HEIGHT_DP), 1f).apply {
                marginStart = dp(SWATCH_TILE_MARGIN_DP)
                marginEnd = dp(SWATCH_TILE_MARGIN_DP)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            tag = "color-swatch:${choice.value}"
            setPadding(dp(SWATCH_PAD_H_DP), dp(SWATCH_PAD_V_DP), dp(SWATCH_PAD_H_DP), dp(SWATCH_PAD_V_DP))
            background = themedDrawable(R.drawable.bg_player_title_style_tab)
            addView(View(activity).apply {
                val dot = dp(SWATCH_DOT_SIZE_DP)
                layoutParams = LinearLayout.LayoutParams(dot, dot).apply {
                    marginEnd = dp(SWATCH_DOT_GAP_DP)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(choice.color)
                    val strokeColor = if (choice.value == AppearanceTheme.DEFAULT_VALUE) {
                        WHITE_SWATCH_RIM
                    } else {
                        SWATCH_RIM_OVERLAY
                    }
                    setStroke(dp(1).coerceAtLeast(1), strokeColor)
                }
            })
            addView(TextView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setText(choice.labelRes)
                setTextColor(activity.getColor(R.color.tv_text))
                setTypeface(typeface, Typeface.BOLD)
                textSize = SWATCH_LABEL_SP
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, 0, dp(SWATCH_LABEL_END_PAD_DP), 0)
                UiFont.applyToTextView(this)
                AppearanceTheme.applyTextPalette(this)
            })
            setOnClickListener { view ->
                onApplyStyle(
                    currentStyle().copy(accentId = choice.value, customAccentHex = null),
                    view.tag as String,
                )
            }
        }
    }

    private fun buildCustomAccentRow(container: LinearLayout) {
        val dp = activity::playerUiDp
        val row = activity.newPlayerUiEditorRow(container)
        val dot = View(activity).apply {
            val dotSize = dp(SWATCH_DOT_SIZE_DP)
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                marginEnd = dp(SWATCH_DOT_GAP_DP)
            }
        }
        val titleView = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setText(R.string.custom_color_button)
            setTextColor(activity.getColor(R.color.tv_text))
            setTypeface(typeface, Typeface.BOLD)
            textSize = SWATCH_LABEL_SP
            includeFontPadding = false
            UiFont.applyToTextView(this)
            AppearanceTheme.applyTextPalette(this)
        }
        val valueView = TextView(activity).apply {
            setTextColor(activity.getColor(R.color.tv_text_dim))
            textSize = SWATCH_LABEL_SP
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            UiFont.applyToTextView(this)
            AppearanceTheme.applyTextPalette(this)
        }
        val tile = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(SWATCH_TILE_HEIGHT_DP),
            ).apply {
                marginStart = dp(SWATCH_TILE_MARGIN_DP)
                marginEnd = dp(SWATCH_TILE_MARGIN_DP)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            tag = CUSTOM_ACCENT_FOCUS_TAG
            setPadding(dp(SWATCH_PAD_H_DP), dp(SWATCH_PAD_V_DP), dp(SWATCH_PAD_H_DP), dp(SWATCH_PAD_V_DP))
            background = themedDrawable(R.drawable.bg_player_title_style_tab)
            addView(dot)
            addView(titleView)
            addView(valueView)
            setOnClickListener { openCustomAccentPicker() }
        }
        row.addView(tile)
        customAccentTile = tile
        customAccentDot = dot
        customAccentValue = valueView
    }

    private fun openCustomAccentPicker() {
        val style = currentStyle()
        val initialColor = parseCustomHexColor(style.customAccentHex)
            ?: appearanceColorChoice(style.accentId).color
        showCustomColorPickerDialog(
            context = activity,
            options = CustomColorPickerOptions(
                title = activity.getString(R.string.color_theme_section_accent_palette),
                initialColor = initialColor,
                allowClear = style.customAccentHex != null,
                clearLabel = activity.getString(R.string.custom_color_use_default),
                onColorApplied = { picked ->
                    onApplyStyle(
                        currentStyle().copy(customAccentHex = formatColorHex(picked)),
                        CUSTOM_ACCENT_FOCUS_TAG,
                    )
                },
                onCleared = {
                    onApplyStyle(
                        currentStyle().copy(customAccentHex = null),
                        CUSTOM_ACCENT_FOCUS_TAG,
                    )
                },
            ),
        )
    }

    private fun focusAndActiveControls(): List<ColorThemeControl> = listOf(
        cycleControl(
            R.string.color_theme_control_focus_outline,
            ColorFocusOutlineMode.entries,
            { it.focusOutline },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(focusOutline = value) },
        cycleControl(
            R.string.color_theme_control_focus_wash,
            ColorFocusWashStrength.entries,
            { it.focusWash },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(focusWash = value) },
        cycleControl(
            R.string.color_theme_control_active_indicator,
            ColorActiveIndicatorMode.entries,
            { it.activeIndicator },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(activeIndicator = value) },
    )

    private fun surfaceGlassControls(): List<ColorThemeControl> = listOf(
        cycleControl(
            R.string.color_theme_control_surface_base,
            ColorSurfaceBase.entries,
            { it.surfaceBase },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(surfaceBase = value) },
        cycleControl(
            R.string.color_theme_control_surface_depth,
            ColorSurfaceDepth.entries,
            { it.surfaceDepth },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(surfaceDepth = value) },
        cycleControl(
            R.string.color_theme_control_border_style,
            ColorBorderStyle.entries,
            { it.borderStyle },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(borderStyle = value) },
    )

    private fun windowAndSystemControls(): List<ColorThemeControl> = listOf(
        cycleControl(
            R.string.color_theme_control_corner_style,
            ColorCornerStyle.entries,
            { it.cornerStyle },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(cornerStyle = value) },
        cycleControl(
            R.string.color_theme_control_dialog_dim,
            ColorDialogDimStrength.entries,
            { it.dialogDim },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(dialogDim = value) },
        cycleControl(
            R.string.color_theme_control_window_backdrop,
            ColorWindowBackdrop.entries,
            { it.windowBackdrop },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(windowBackdrop = value) },
    )

    private fun textControls(): List<ColorThemeControl> = listOf(
        cycleControl(
            R.string.color_theme_control_text_tone,
            ColorTextTone.entries,
            { it.textTone },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(textTone = value) },
        cycleControl(
            R.string.color_theme_control_text_contrast,
            ColorTextContrast.entries,
            { it.textContrast },
            { activity.getString(it.labelRes) },
        ) { style, value -> style.copy(textContrast = value) },
    )

    private fun renderControls(container: LinearLayout, controls: List<ColorThemeControl>, perRow: Int) {
        val inflater = LayoutInflater.from(activity)
        val iconTint = ColorStateList.valueOf(activity.themedColor(R.attr.mpvTextPrimary, R.color.tv_text))
        controls.chunked(perRow).forEach { chunk ->
            val row = activity.newPlayerUiEditorRow(container)
            chunk.forEach { control ->
                val binding = DialogPlayerTitleStyleControlBinding.inflate(inflater, row, false)
                binding.titleStyleControlLabel.setText(control.labelRes)
                binding.titleStyleControlValue.text = control.value()
                binding.titleStyleControlPrevious.imageTintList = iconTint
                binding.titleStyleControlNext.imageTintList = iconTint
                binding.titleStyleControlPrevious.setOnClickListener { control.onStep(-1) }
                binding.titleStyleControlNext.setOnClickListener { control.onStep(1) }
                row.addView(binding.root)
                controlViews += ColorThemeControlView(control, binding)
            }
            repeat(perRow - chunk.size) {
                row.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            }
        }
    }

    private fun buildLivePreviewCard(container: LinearLayout) {
        val dp = activity::playerUiDp
        val card = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(SWATCH_TILE_MARGIN_DP)
                marginEnd = dp(SWATCH_TILE_MARGIN_DP)
            }
            orientation = LinearLayout.VERTICAL
            setPadding(dp(PREVIEW_PAD_H_DP), dp(PREVIEW_PAD_V_DP), dp(PREVIEW_PAD_H_DP), dp(PREVIEW_PAD_V_DP))
            background = themedDrawable(R.drawable.bg_tv_panel_card)
        }
        val eyebrow = TextView(activity).apply {
            setText(R.string.color_theme_preview_eyebrow)
            textSize = PREVIEW_EYEBROW_SP
            setTypeface(typeface, Typeface.BOLD)
            UiFont.applyToTextView(this)
        }
        card.addView(eyebrow)
        card.addView(
            previewTextLine(
                R.string.color_theme_preview_primary,
                R.color.tv_text,
                PREVIEW_PRIMARY_SP,
                true,
                PREVIEW_LINE_GAP_DP,
            ),
        )
        card.addView(
            previewTextLine(
                R.string.color_theme_preview_secondary,
                R.color.tv_text_dim,
                PREVIEW_SECONDARY_SP,
                false,
                PREVIEW_SMALL_GAP_DP,
            ),
        )
        card.addView(
            previewTextLine(
                R.string.color_theme_preview_muted,
                R.color.tv_text_mute,
                PREVIEW_MUTED_SP,
                false,
                PREVIEW_SMALL_GAP_DP,
            ),
        )
        card.addView(buildPreviewBadgeRow())
        container.addView(card)
        previewCard = card
        previewEyebrow = eyebrow
    }

    private fun previewTextLine(
        @StringRes textRes: Int,
        colorRes: Int,
        sizeSp: Float,
        bold: Boolean,
        topGapDp: Int,
    ): TextView = TextView(activity).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = activity.playerUiDp(topGapDp) }
        setText(textRes)
        setTextColor(activity.getColor(colorRes))
        textSize = sizeSp
        if (bold) setTypeface(typeface, Typeface.BOLD)
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
    }

    private fun buildPreviewBadgeRow(): LinearLayout {
        val dp = activity::playerUiDp
        val row = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(PREVIEW_ROW_TOP_DP) }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val focusChip = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(PREVIEW_CHIP_GAP_DP) }
            val padH = dp(PREVIEW_CHIP_PAD_H_DP)
            val padV = dp(PREVIEW_CHIP_PAD_V_DP)
            setPadding(padH, padV, padH, padV)
            setText(R.string.color_theme_preview_focused_chip)
            setTextColor(activity.getColor(R.color.tv_text))
            textSize = PREVIEW_CHIP_SP
            setTypeface(typeface, Typeface.BOLD)
            UiFont.applyToTextView(this)
            AppearanceTheme.applyTextPalette(this)
        }
        val dotSize = dp(PREVIEW_DOT_SIZE_DP)
        val activeDot = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                marginEnd = dp(PREVIEW_DOT_GAP_DP)
            }
        }
        val activeLabel = TextView(activity).apply {
            setText(R.string.color_theme_preview_active_badge)
            textSize = PREVIEW_CHIP_SP
            setTypeface(typeface, Typeface.BOLD)
            UiFont.applyToTextView(this)
        }
        row.addView(focusChip)
        row.addView(activeDot)
        row.addView(activeLabel)
        previewFocusChip = focusChip
        previewActiveDot = activeDot
        previewActiveLabel = activeLabel
        return row
    }

    private fun refreshLivePreview() {
        val card = previewCard ?: return
        val density = activity.resources.displayMetrics.density
        card.background = themedDrawable(R.drawable.bg_tv_panel_card)
        previewEyebrow?.setTextColor(activity.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
        val focusWash = activity.themedColor(R.attr.mpvFocusWash, R.color.tv_focus_wash)
        val focusStroke = activity.themedColor(R.attr.mpvStrokeFocus, R.color.tv_stroke_focus)
        previewFocusChip?.background = GradientDrawable().apply {
            cornerRadius = currentStyle().cornerStyle.controlRadiusDp * density
            setColor(focusWash)
            setStroke((PREVIEW_FOCUS_STROKE_DP * density).toInt().coerceAtLeast(2), focusStroke)
        }
        val activeColor = activity.themedColor(R.attr.mpvFilterActiveIcon, R.color.tv_filter_active_icon)
        previewActiveDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(activeColor)
        }
        previewActiveLabel?.setTextColor(activeColor)
    }

    private fun <T> cycleControl(
        @StringRes labelRes: Int,
        values: List<T>,
        read: (ColorThemeCustomization) -> T,
        format: (T) -> String,
        update: (ColorThemeCustomization, T) -> ColorThemeCustomization,
    ): ColorThemeControl = ColorThemeControl(
        labelRes = labelRes,
        value = { format(read(currentStyle())) },
        onStep = { delta ->
            val style = currentStyle()
            val index = values.indexOf(read(style)).coerceAtLeast(0)
            val next = values[(index + delta).mod(values.size)]
            onApplyStyle(update(style, next), null)
        },
    )

    private fun addHeading(parent: LinearLayout, @StringRes labelRes: Int, hasTopGap: Boolean): TextView =
        TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = if (hasTopGap) activity.playerUiDp(HEADING_TOP_GAP_DP) else 0
                bottomMargin = activity.playerUiDp(HEADING_BOTTOM_GAP_DP)
            }
            setText(labelRes)
            setTextColor(activity.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
            setTypeface(typeface, Typeface.BOLD)
            textSize = HEADING_TEXT_SIZE_SP
            UiFont.applyToTextView(this)
            parent.addView(this)
        }

    private fun themedDrawable(drawableRes: Int) =
        ResourcesCompat.getDrawable(activity.resources, drawableRes, activity.theme)
}

internal data class ColorThemeControl(
    @param:StringRes val labelRes: Int,
    val value: () -> String,
    val onStep: (Int) -> Unit,
)

private data class ColorThemeControlView(
    val control: ColorThemeControl,
    val binding: DialogPlayerTitleStyleControlBinding,
)

private const val CUSTOM_ACCENT_FOCUS_TAG = "color-swatch:custom"
private const val SWATCHES_PER_ROW = 5
private const val FOCUS_CONTROLS_PER_ROW = 3
private const val SURFACE_CONTROLS_PER_ROW = 3
private const val WINDOW_CONTROLS_PER_ROW = 3
private const val TEXT_CONTROLS_PER_ROW = 2
private const val SWATCH_TILE_HEIGHT_DP = 46
private const val SWATCH_TILE_MARGIN_DP = 4
private const val SWATCH_PAD_H_DP = 10
private const val SWATCH_PAD_V_DP = 6
private const val SWATCH_DOT_SIZE_DP = 18
private const val SWATCH_DOT_GAP_DP = 8
private const val SWATCH_LABEL_END_PAD_DP = 2
private const val SWATCH_LABEL_SP = 11f
private const val HEADING_TOP_GAP_DP = 12
private const val HEADING_BOTTOM_GAP_DP = 6
private const val HEADING_TEXT_SIZE_SP = 11f
private const val PREVIEW_PAD_H_DP = 14
private const val PREVIEW_PAD_V_DP = 12
private const val PREVIEW_EYEBROW_SP = 10f
private const val PREVIEW_PRIMARY_SP = 15f
private const val PREVIEW_SECONDARY_SP = 12f
private const val PREVIEW_MUTED_SP = 10.5f
private const val PREVIEW_LINE_GAP_DP = 4
private const val PREVIEW_SMALL_GAP_DP = 3
private const val PREVIEW_ROW_TOP_DP = 10
private const val PREVIEW_CHIP_GAP_DP = 14
private const val PREVIEW_CHIP_PAD_H_DP = 12
private const val PREVIEW_CHIP_PAD_V_DP = 6
private const val PREVIEW_CHIP_SP = 11f
private const val PREVIEW_FOCUS_STROKE_DP = 1.75f
private const val PREVIEW_DOT_SIZE_DP = 9
private const val PREVIEW_DOT_GAP_DP = 6
private val WHITE_SWATCH_RIM = Color.argb(170, 180, 190, 204)
private val SWATCH_RIM_OVERLAY = Color.argb(72, 255, 255, 255)
