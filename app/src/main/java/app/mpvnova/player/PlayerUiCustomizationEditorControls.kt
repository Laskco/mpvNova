package app.mpvnova.player

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import app.mpvnova.player.databinding.DialogPlayerTitleStyleControlBinding

internal data class EditorControl(
    val labelRes: Int,
    val value: () -> String,
    val colorPreview: (() -> Int?)? = null,
    val onPickCustomColor: (((PlayerUiCustomization, String) -> Unit) -> Unit)? = null,
    val adjust: (Int) -> PlayerUiCustomization,
)

internal data class EditorSection(
    @StringRes val labelRes: Int,
    val controls: List<EditorControl>,
    @StringRes val hintRes: Int? = null,
)

internal data class EditorControlView(
    val control: EditorControl,
    val binding: DialogPlayerTitleStyleControlBinding,
)

internal fun MPVActivity.playerUiSurfaceSections(): List<EditorSection> = listOf(
    EditorSection(R.string.player_ui_section_background, surfaceColorControls()),
    EditorSection(R.string.player_ui_section_shape, surfaceShapeControls()),
)

internal fun MPVActivity.playerUiLayoutSections(): List<EditorSection> = listOf(
    EditorSection(R.string.player_ui_section_panel_layout, layoutGeometryControls()),
    EditorSection(R.string.player_ui_section_panel_spacing, layoutSpacingControls()),
    EditorSection(R.string.player_ui_section_seekbar, seekbarControls()),
    EditorSection(R.string.player_bar_colors, barColorControls(), R.string.custom_color_pill_hint),
    EditorSection(R.string.player_bar_chapters, chapterStyleControls()),
    EditorSection(R.string.player_ui_section_thumb, thumbControls(), R.string.custom_color_pill_hint),
    EditorSection(R.string.player_ui_section_time, timeControls()),
    EditorSection(R.string.player_ui_section_button_row, controlRowControls()),
    EditorSection(R.string.player_bar_button_focus, buttonFocusControls()),
)

internal fun MPVActivity.renderPlayerUiEditorSections(
    container: LinearLayout,
    sections: List<EditorSection>,
    onApply: (PlayerUiCustomization, String) -> Unit,
): List<EditorControlView> = buildList {
    sections.forEachIndexed { index, section ->
        addPlayerUiSectionHeading(container, section.labelRes, index > 0, section.hintRes)
        addAll(renderEditorControls(container, section.controls, onApply))
    }
}

private fun MPVActivity.renderEditorControls(
    container: LinearLayout,
    controls: List<EditorControl>,
    onApply: (PlayerUiCustomization, String) -> Unit,
): List<EditorControlView> = buildList {
    val inflater = LayoutInflater.from(this@renderEditorControls)
    controls.chunked(CONTROLS_PER_ROW).forEach { chunk ->
        val row = newPlayerUiEditorRow(container)
        chunk.forEach { control ->
            val binding = DialogPlayerTitleStyleControlBinding.inflate(inflater, row, false)
            binding.titleStyleControlLabel.setText(control.labelRes)
            binding.titleStyleControlValue.text = control.value()
            binding.titleStyleControlValue.applyColorPillSwatch(control.colorPreview?.invoke())
            binding.titleStyleControlPrevious.tag = "editor:${control.labelRes}:previous"
            binding.titleStyleControlNext.tag = "editor:${control.labelRes}:next"
            val picker = control.onPickCustomColor
            if (picker != null) {
                val valueTag = "editor:${control.labelRes}:value"
                binding.titleStyleControlValue.tag = valueTag
                binding.titleStyleControlValue.isFocusable = true
                binding.titleStyleControlValue.isClickable = true
                binding.titleStyleControlValue.background = ResourcesCompat.getDrawable(
                    resources,
                    R.drawable.bg_player_title_style_step,
                    theme,
                )
                binding.titleStyleControlValue.setOnClickListener { picker(onApply) }
            }
            binding.titleStyleControlPrevious.setOnClickListener { view ->
                onApply(control.adjust(-1), view.tag as String)
            }
            binding.titleStyleControlNext.setOnClickListener { view ->
                onApply(control.adjust(1), view.tag as String)
            }
            row.addView(binding.root)
            add(EditorControlView(control, binding))
        }
        repeat(CONTROLS_PER_ROW - chunk.size) {
            row.addView(View(this@renderEditorControls), LinearLayout.LayoutParams(0, 1, 1f))
        }
    }
}

private fun MPVActivity.surfaceColorControls() = listOf(
    cycleControl(
        R.string.player_ui_surface_style,
        PlayerPanelSurface.entries,
        { it.surface },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(surface = value) },
    steppedControl(
        R.string.player_ui_panel_opacity,
        PERCENT_STEP,
        { it.panelOpacityPercent },
        { percent(it) },
    ) { style, value -> style.copy(panelOpacityPercent = value) },
    steppedControl(
        R.string.player_ui_scrim_strength,
        PERCENT_STEP,
        { it.scrimStrengthPercent },
        { percent(it) },
    ) { style, value -> style.copy(scrimStrengthPercent = value) },
    toggleControl(R.string.player_ui_gradient, { it.gradientEnabled }) { style, value ->
        style.copy(gradientEnabled = value)
    },
)

private fun MPVActivity.surfaceShapeControls() = listOf(
    toggleControl(R.string.player_ui_panel_outline, { it.panelOutlineEnabled }) { style, value ->
        style.copy(panelOutlineEnabled = value)
    },
    deltaControl(
        R.string.player_ui_panel_outline_width,
        { it.panelOutlineWidthDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(panelOutlineWidthDp = value) },
    steppedControl(
        R.string.player_ui_corner_radius,
        RADIUS_STEP_DP,
        { it.cornerRadiusDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(cornerRadiusDp = value) },
    steppedControl(
        R.string.player_ui_panel_elevation,
        ELEVATION_STEP_DP,
        { it.panelElevationDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(panelElevationDp = value) },
    cycleControl(
        R.string.player_ui_button_treatment,
        PlayerButtonTreatment.entries,
        { it.buttonTreatment },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(buttonTreatment = value) },
    toggleControl(R.string.player_ui_icon_text_outline, { it.iconTextOutlineEnabled }) { style, value ->
        style.copy(iconTextOutlineEnabled = value)
    },
)

private fun MPVActivity.layoutGeometryControls() = listOf(
    steppedControl(
        R.string.player_ui_panel_width,
        WIDTH_STEP_PERCENT,
        { it.widthPercent },
        { percent(it) },
    ) { style, value -> style.copy(widthPercent = value) },
    cycleControl(
        R.string.player_ui_density,
        PlayerPanelDensity.entries,
        { it.density },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(density = value) },
    steppedControl(
        R.string.player_ui_vertical_offset,
        OFFSET_STEP_DP,
        { it.verticalOffsetDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(verticalOffsetDp = value) },
)

private fun MPVActivity.layoutSpacingControls() = listOf(
    steppedControl(
        R.string.player_ui_horizontal_padding,
        PADDING_STEP_DP,
        { it.horizontalPaddingDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(horizontalPaddingDp = value) },
    steppedControl(
        R.string.player_ui_top_padding,
        PADDING_STEP_DP,
        { it.topPaddingDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(topPaddingDp = value) },
    steppedControl(
        R.string.player_ui_bottom_padding,
        PADDING_STEP_DP,
        { it.bottomPaddingDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(bottomPaddingDp = value) },
    steppedControl(
        R.string.player_ui_row_spacing,
        ROW_SPACING_STEP_DP,
        { it.rowSpacingDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(rowSpacingDp = value) },
)

private fun MPVActivity.seekbarControls() = listOf(
    cycleControl(
        R.string.player_ui_seekbar_size,
        PlayerSeekbarSize.entries,
        { it.seekbarSize },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(seekbarSize = value) },
    cycleControl(
        R.string.player_ui_seekbar_position,
        PlayerSeekbarPosition.entries,
        { it.seekbarPosition },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(seekbarPosition = value) },
    steppedControl(
        R.string.player_ui_seekbar_inset,
        PADDING_STEP_DP,
        { it.seekbarInsetDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(seekbarInsetDp = value) },
    toggleControl(R.string.player_ui_chapter_markers, { it.chapterMarkersVisible }) { style, value ->
        style.copy(chapterMarkersVisible = value)
    },
    toggleControl(R.string.player_ui_seekbar_visibility, { it.seekbarVisible }) { style, value ->
        style.copy(seekbarVisible = value)
    },
)

private fun MPVActivity.thumbControls() = listOf(
    cycleControl(
        R.string.player_ui_seekbar_thumb_size,
        PlayerSeekbarThumbSize.entries,
        { it.seekbarThumbSize },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(seekbarThumbSize = value) },
    cycleControl(
        R.string.player_ui_seekbar_thumb_shape,
        PlayerSeekbarThumbShape.entries,
        { it.seekbarThumbShape },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(seekbarThumbShape = value) },
    toggleControl(R.string.player_ui_seekbar_thumb_glow, { it.seekbarThumbGlowEnabled }) { style, value ->
        style.copy(seekbarThumbGlowEnabled = value)
    },
    requiredBarColorControl(
        label = R.string.player_ui_seekbar_thumb_color,
        color = { it.seekbarThumbColor },
        customHex = { it.seekbarThumbCustomHex },
        updatePreset = { style, value -> style.copy(seekbarThumbColor = value, seekbarThumbCustomHex = null) },
        updateCustomHex = { style, hex -> style.copy(seekbarThumbCustomHex = hex) },
    ),
    toggleControl(R.string.player_ui_seekbar_thumb_outline, { it.seekbarThumbOutlineEnabled }) { style, value ->
        style.copy(seekbarThumbOutlineEnabled = value)
    },
    barColorControl(
        label = R.string.player_ui_seekbar_thumb_outline_color,
        color = { it.seekbarThumbOutlineColor },
        customHex = { it.seekbarThumbOutlineCustomHex },
        defaultPreviewColor = { themedColor(R.attr.mpvAccent, R.color.tv_purple_hot) },
        updatePreset = { style, color ->
            style.copy(seekbarThumbOutlineColor = color, seekbarThumbOutlineCustomHex = null)
        },
        updateCustomHex = { style, hex -> style.copy(seekbarThumbOutlineCustomHex = hex) },
    ),
)

private fun MPVActivity.timeControls() = listOf(
    cycleControl(
        R.string.player_bar_time_mode,
        PlayerTimeMode.entries,
        { it.timeMode },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(timeMode = value) },
    toggleControl(R.string.player_ui_time_visibility, { it.timeVisible }) { style, value ->
        style.copy(timeVisible = value)
    },
    deltaControl(
        R.string.player_ui_time_text_size,
        { it.timeTextSizeSp },
        { spLabel(it) },
    ) { style, value -> style.copy(timeTextSizeSp = value) },
    cycleControl(
        R.string.player_ui_time_position,
        PlayerTimePosition.entries,
        { it.timePosition },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(timePosition = value) },
    cycleControl(
        R.string.player_ui_time_presentation,
        PlayerTimePresentation.entries,
        { it.timePresentation },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(timePresentation = value) },
    steppedControl(
        R.string.player_ui_time_control_gap,
        PADDING_STEP_DP,
        { it.timeControlGapDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(timeControlGapDp = value) },
)

private fun MPVActivity.controlRowControls() = listOf(
    steppedControl(
        R.string.player_bar_play_icon_size,
        PERCENT_STEP,
        { it.primaryPlayIconSizePercent },
        { scalePercent(it) },
    ) { style, value -> style.copy(primaryPlayIconSizePercent = value) },
    steppedControl(
        R.string.player_bar_other_icon_size,
        PERCENT_STEP,
        { it.otherIconSizePercent },
        { scalePercent(it) },
    ) { style, value -> style.copy(otherIconSizePercent = value) },
    cycleControl(
        R.string.player_ui_control_alignment,
        PlayerControlAlignment.entries,
        { it.controlAlignment },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(controlAlignment = value) },
    cycleControl(
        R.string.player_ui_control_size,
        PlayerControlSize.entries,
        { it.controlSize },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(controlSize = value) },
    deltaControl(
        R.string.player_ui_control_spacing,
        { it.controlSpacingDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(controlSpacingDp = value) },
)

private fun MPVActivity.barColorControls() = listOf(
    barColorControl(
        label = R.string.player_bar_played_color,
        color = { it.seekbarPlayedColor },
        customHex = { it.seekbarPlayedCustomHex },
        defaultPreviewColor = { themedColor(R.attr.mpvAccent, R.color.tv_purple_hot) },
        updatePreset = { style, color -> style.copy(seekbarPlayedColor = color, seekbarPlayedCustomHex = null) },
        updateCustomHex = { style, hex -> style.copy(seekbarPlayedCustomHex = hex) },
    ),
    barColorControl(
        label = R.string.player_bar_buffered_color,
        color = { it.seekbarBufferedColor },
        customHex = { it.seekbarBufferedCustomHex },
        defaultPreviewColor = { themedColor(R.attr.mpvAccent, R.color.tv_purple_hot) },
        updatePreset = { style, color -> style.copy(seekbarBufferedColor = color, seekbarBufferedCustomHex = null) },
        updateCustomHex = { style, hex -> style.copy(seekbarBufferedCustomHex = hex) },
    ),
    barColorControl(
        label = R.string.player_bar_unplayed_color,
        color = { it.seekbarUnplayedColor },
        customHex = { it.seekbarUnplayedCustomHex },
        defaultPreviewColor = { themedColor(R.attr.mpvSurfaceSoft, R.color.tv_surface_soft) },
        updatePreset = { style, color -> style.copy(seekbarUnplayedColor = color, seekbarUnplayedCustomHex = null) },
        updateCustomHex = { style, hex -> style.copy(seekbarUnplayedCustomHex = hex) },
    ),
    barColorControl(
        label = R.string.player_bar_marker_color,
        color = { it.chapterMarkerColor },
        customHex = { it.chapterMarkerCustomHex },
        defaultPreviewColor = { DEFAULT_MARKER_PREVIEW_COLOR },
        updatePreset = { style, color -> style.copy(chapterMarkerColor = color, chapterMarkerCustomHex = null) },
        updateCustomHex = { style, hex -> style.copy(chapterMarkerCustomHex = hex) },
    ),
)

private fun MPVActivity.requiredBarColorControl(
    @StringRes label: Int,
    color: (PlayerUiCustomization) -> PlayerSeekbarThumbColor,
    customHex: (PlayerUiCustomization) -> String?,
    updatePreset: (PlayerUiCustomization, PlayerSeekbarThumbColor) -> PlayerUiCustomization,
    updateCustomHex: (PlayerUiCustomization, String?) -> PlayerUiCustomization,
) = EditorControl(
    labelRes = label,
    value = {
        val style = playerUiCustomization
        customHex(style) ?: playerSeekbarThumbColorLabel(color(style))
    },
    colorPreview = {
        val style = playerUiCustomization
        resolvePlayerBarColor(this, color(style), customHex(style))
    },
    onPickCustomColor = { onApply ->
        val style = playerUiCustomization
        val initial = resolvePlayerBarColor(this, color(style), customHex(style))
            ?: themedColor(R.attr.mpvAccent, R.color.tv_purple_hot)
        showCustomColorPickerDialog(
            context = this,
            options = CustomColorPickerOptions(
                title = getString(label),
                initialColor = initial,
                placement = CustomColorPickerPlacement.ABOVE_BAR,
                allowClear = customHex(style) != null,
                clearLabel = getString(R.string.custom_color_use_default),
                onColorApplied = { picked ->
                    onApply(updateCustomHex(playerUiCustomization, formatColorHex(picked)), "editor:$label:value")
                },
                onCleared = {
                    onApply(updateCustomHex(playerUiCustomization, null), "editor:$label:value")
                },
            ),
        )
    },
) { delta ->
    val style = playerUiCustomization
    updatePreset(style, cycle(PlayerSeekbarThumbColor.entries, color(style), delta))
}

@Suppress("LongParameterList")
private fun MPVActivity.barColorControl(
    @StringRes label: Int,
    color: (PlayerUiCustomization) -> PlayerSeekbarThumbColor?,
    customHex: (PlayerUiCustomization) -> String?,
    defaultPreviewColor: () -> Int,
    updatePreset: (PlayerUiCustomization, PlayerSeekbarThumbColor?) -> PlayerUiCustomization,
    updateCustomHex: (PlayerUiCustomization, String?) -> PlayerUiCustomization,
) = EditorControl(
    labelRes = label,
    value = {
        val style = playerUiCustomization
        customHex(style)
            ?: color(style)?.let { playerSeekbarThumbColorLabel(it) }
            ?: getString(R.string.player_bar_theme_default)
    },
    colorPreview = {
        val style = playerUiCustomization
        resolvePlayerBarColor(this, color(style), customHex(style)) ?: defaultPreviewColor()
    },
    onPickCustomColor = { onApply ->
        val style = playerUiCustomization
        val initial = resolvePlayerBarColor(this, color(style), customHex(style)) ?: defaultPreviewColor()
        showCustomColorPickerDialog(
            context = this,
            options = CustomColorPickerOptions(
                title = getString(label),
                initialColor = initial,
                placement = CustomColorPickerPlacement.ABOVE_BAR,
                allowClear = customHex(style) != null || color(style) != null,
                clearLabel = getString(R.string.player_bar_theme_default),
                onColorApplied = { picked ->
                    onApply(updateCustomHex(playerUiCustomization, formatColorHex(picked)), "editor:$label:value")
                },
                onCleared = {
                    onApply(updatePreset(playerUiCustomization, null), "editor:$label:value")
                },
            ),
        )
    },
) { delta ->
    val style = playerUiCustomization
    updatePreset(style, cycle(listOf(null) + PlayerSeekbarThumbColor.entries, color(style), delta))
}

private fun MPVActivity.chapterStyleControls() = listOf(
    cycleControl(
        R.string.player_bar_marker_shape,
        PlayerChapterMarkerShape.entries,
        { it.chapterMarkerShape },
        { getString(it.labelRes()) },
    ) { style, value -> style.copy(chapterMarkerShape = value) },
    steppedControl(
        R.string.player_bar_marker_size,
        PERCENT_STEP,
        { it.chapterMarkerSizePercent },
        { scalePercent(it) },
    ) { style, value -> style.copy(chapterMarkerSizePercent = value) },
    toggleControl(R.string.player_bar_current_chapter, { it.currentChapterEmphasis }) { style, value ->
        style.copy(currentChapterEmphasis = value)
    },
)

private fun MPVActivity.buttonFocusControls() = listOf(
    deltaControl(
        R.string.player_bar_focus_outline,
        { it.buttonFocusOutlineWidthDp },
        { dpLabel(it) },
    ) { style, value -> style.copy(buttonFocusOutlineWidthDp = value) },
    steppedControl(
        R.string.player_bar_focus_opacity,
        PERCENT_STEP,
        { it.buttonFocusHighlightOpacityPercent },
        { percent(it) },
    ) { style, value -> style.copy(buttonFocusHighlightOpacityPercent = value) },
    steppedControl(
        R.string.player_bar_focus_enlargement,
        PERCENT_STEP,
        { it.buttonFocusEnlargementPercent },
        { scalePercent(it) },
    ) { style, value -> style.copy(buttonFocusEnlargementPercent = value) },
)

private fun MPVActivity.toggleControl(
    @StringRes label: Int,
    current: (PlayerUiCustomization) -> Boolean,
    update: (PlayerUiCustomization, Boolean) -> PlayerUiCustomization,
) = EditorControl(label, { toggleLabel(current(playerUiCustomization)) }) {
    val style = playerUiCustomization
    update(style, !current(style))
}

private fun <T> MPVActivity.cycleControl(
    @StringRes label: Int,
    values: List<T>,
    current: (PlayerUiCustomization) -> T,
    format: (T) -> String,
    update: (PlayerUiCustomization, T) -> PlayerUiCustomization,
) = EditorControl(label, { format(current(playerUiCustomization)) }) { delta ->
    val style = playerUiCustomization
    update(style, cycle(values, current(style), delta))
}

private fun MPVActivity.steppedControl(
    @StringRes label: Int,
    step: Int,
    current: (PlayerUiCustomization) -> Int,
    format: (Int) -> String,
    update: (PlayerUiCustomization, Int) -> PlayerUiCustomization,
) = EditorControl(label, { format(current(playerUiCustomization)) }) { delta ->
    val style = playerUiCustomization
    update(style, stepPlayerUiValue(current(style), delta, step))
}

private fun MPVActivity.deltaControl(
    @StringRes label: Int,
    current: (PlayerUiCustomization) -> Int,
    format: (Int) -> String,
    update: (PlayerUiCustomization, Int) -> PlayerUiCustomization,
) = EditorControl(label, { format(current(playerUiCustomization)) }) { delta ->
    val style = playerUiCustomization
    update(style, current(style) + delta)
}

private fun MPVActivity.scalePercent(value: Int) = getString(R.string.player_ui_value_percent, value)

private fun MPVActivity.percent(value: Int) = getString(
    R.string.player_ui_value_percent,
    value.coerceIn(MIN_PERCENT, MAX_PERCENT),
)

private fun MPVActivity.dpLabel(value: Int) = getString(R.string.player_ui_value_dp, value.coerceAtLeast(0))

private fun MPVActivity.spLabel(value: Int) = getString(R.string.player_ui_value_sp, value.coerceAtLeast(0))

private fun MPVActivity.toggleLabel(value: Boolean) = getString(
    if (value) R.string.player_ui_value_on else R.string.player_ui_value_off,
)

private fun <T> cycle(values: List<T>, current: T, delta: Int): T {
    val index = values.indexOf(current).coerceAtLeast(0)
    return values[(index + delta).floorMod(values.size)]
}

private fun Int.floorMod(divisor: Int): Int = ((this % divisor) + divisor) % divisor

private const val PERCENT_STEP = 5
private const val RADIUS_STEP_DP = 2
private const val WIDTH_STEP_PERCENT = 2
private const val OFFSET_STEP_DP = 4
private const val PADDING_STEP_DP = 2
private const val ROW_SPACING_STEP_DP = 2
private const val ELEVATION_STEP_DP = 2
private const val CONTROLS_PER_ROW = 4
private const val DEFAULT_MARKER_PREVIEW_COLOR = 0xCCFFFFFF.toInt()
