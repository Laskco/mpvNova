package app.mpvnova.player

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.content.res.ResourcesCompat
import app.mpvnova.player.databinding.DialogColorThemeStudioBinding
import kotlin.math.roundToInt

internal class ColorThemeStudioPresets(
    private val activity: MPVActivity,
    private val panel: DialogColorThemeStudioBinding,
    private val preferences: SharedPreferences,
    private val currentStyle: () -> ColorThemeCustomization,
    private val onApplyStyle: (ColorThemeCustomization, String?) -> Unit,
) {
    private val builtInCards = mutableListOf<Pair<ColorThemeBuiltInPreset, View>>()
    private val customCards = mutableListOf<Pair<ColorThemeCustomPreset, View>>()
    private var builtInHeading: TextView? = null
    private var customHeading: TextView? = null
    private var customPresetsSection: LinearLayout? = null
    private var customPresets = ColorThemeCustomPresetStore.read(preferences)
    private var activeCustomPresetName = customPresets
        .firstOrNull { it.style == currentStyle().normalized() }
        ?.name

    val exportName: String
        get() = activeCustomPresetName
            ?: ColorThemeBuiltInPreset.matching(currentStyle())?.let { activity.getString(it.labelRes) }
            ?: activity.getString(R.string.color_theme_studio_title)

    fun bindFooterActions() {
        panel.colorThemePresetMinusBtn.setOnClickListener { cyclePreset(-1) }
        panel.colorThemePresetPlusBtn.setOnClickListener { cyclePreset(1) }
        panel.colorThemePresetSaveBtn.setOnClickListener { savePreset() }
        panel.colorThemePresetDeleteBtn.setOnClickListener { deletePreset() }
    }

    fun clearSelection() {
        activeCustomPresetName = null
    }

    fun syncSelectionToStyle(targetStyle: ColorThemeCustomization) {
        val normalized = targetStyle.normalized()
        activeCustomPresetName = customPresets
            .firstOrNull { it.style == normalized }
            ?.name
    }

    fun acceptImported(preset: ColorThemeCustomPreset, savedPresets: List<ColorThemeCustomPreset>) {
        customPresets = savedPresets
        activeCustomPresetName = preset.name
        rebuildCustomPresetsSection()
        onApplyStyle(preset.style, null)
    }

    fun buildPresetsTab(container: LinearLayout) {
        builtInHeading = addHeading(container, R.string.color_theme_section_built_in, false)
        buildBuiltInPresets(container)
        val savedSection = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            orientation = LinearLayout.VERTICAL
        }
        container.addView(savedSection)
        customPresetsSection = savedSection
        rebuildCustomPresetsSection()
        updatePresetsInPlace()
    }

    fun updatePresetsInPlace() {
        val style = currentStyle().normalized()
        val activeBuiltIn = ColorThemeBuiltInPreset.matching(style)
        builtInCards.forEach { (preset, card) ->
            val selected = activeCustomPresetName == null && activeBuiltIn == preset
            if (card.isSelected != selected) card.isSelected = selected
            if (card.isActivated != selected) card.isActivated = selected
        }
        customCards.forEach { (preset, card) ->
            val selected = activeCustomPresetName.equals(preset.name, ignoreCase = true)
            if (card.isSelected != selected) card.isSelected = selected
            if (card.isActivated != selected) card.isActivated = selected
        }
    }

    fun refreshTheme() {
        val accentHot = activity.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot)
        listOfNotNull(builtInHeading, customHeading).forEach { it.setTextColor(accentHot) }
        builtInCards.forEach { (_, card) ->
            card.background = ResourcesCompat.getDrawable(
                activity.resources,
                R.drawable.bg_player_title_style_tab,
                activity.theme,
            )
        }
        customCards.forEach { (_, card) ->
            card.background = ResourcesCompat.getDrawable(
                activity.resources,
                R.drawable.bg_player_title_style_tab,
                activity.theme,
            )
        }
    }

    fun renderFooter() {
        val style = currentStyle().normalized()
        val saved = customPresets
            .firstOrNull { it.name.equals(activeCustomPresetName, ignoreCase = true) }
        val label = when {
            saved != null && saved.style == style -> saved.name
            saved != null -> activity.getString(R.string.custom_preset_modified, saved.name)
            else -> ColorThemeBuiltInPreset.matching(style)?.let { activity.getString(it.labelRes) }
                ?: activity.getString(R.string.custom_preset_unsaved)
        }
        panel.colorThemePresetValue.setTextIfChanged(label)
        val hasSaved = saved != null
        if (!hasSaved && panel.colorThemePresetDeleteBtn.hasFocus()) {
            panel.colorThemePresetSaveBtn.requestFocus()
        }
        if (panel.colorThemePresetDeleteBtn.isEnabled != hasSaved) {
            panel.colorThemePresetDeleteBtn.isEnabled = hasSaved
        }
        val targetAlpha = if (hasSaved) 1f else DISABLED_ACTION_ALPHA
        if (panel.colorThemePresetDeleteBtn.alpha != targetAlpha) {
            panel.colorThemePresetDeleteBtn.alpha = targetAlpha
        }
        val tint = ColorStateList.valueOf(activity.themedColor(R.attr.mpvTextPrimary, R.color.tv_text))
        panel.colorThemePresetMinusBtn.imageTintList = tint
        panel.colorThemePresetPlusBtn.imageTintList = tint
    }

    private fun buildBuiltInPresets(container: LinearLayout) {
        builtInCards.clear()
        ColorThemeBuiltInPreset.entries.chunked(PRESETS_PER_ROW).forEach { presetRow ->
            val row = activity.newPlayerUiEditorRow(container)
            presetRow.forEach { preset ->
                val card = createPresetCard(
                    title = activity.getString(preset.labelRes),
                    summary = activity.getString(preset.summaryRes),
                    surfaceColor = preset.previewSurfaceColor,
                    accentColor = preset.previewAccentColor,
                    viewTag = "color-preset:${preset.name}",
                ) { view ->
                    activeCustomPresetName = null
                    onApplyStyle(preset.style, view.tag as String)
                }
                row.addView(card)
                builtInCards += preset to card
            }
            repeat(PRESETS_PER_ROW - presetRow.size) {
                row.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            }
        }
    }

    private fun rebuildCustomPresetsSection() {
        val section = customPresetsSection ?: return
        customCards.clear()
        customHeading = null
        section.removeAllViews()
        if (customPresets.isEmpty()) {
            section.setVisibilityIfChanged(View.GONE)
            return
        }
        section.setVisibilityIfChanged(View.VISIBLE)
        customHeading = addHeading(section, R.string.color_theme_section_saved, true)
        customPresets.chunked(PRESETS_PER_ROW).forEach { presetRow ->
            val row = activity.newPlayerUiEditorRow(section)
            presetRow.forEach { preset ->
                val card = createPresetCard(
                    title = preset.name,
                    summary = activity.getString(R.string.custom_preset_saved_summary),
                    surfaceColor = preset.style.previewSurfaceColor(),
                    accentColor = parseCustomHexColor(preset.style.customAccentHex)
                        ?: appearanceColorChoice(preset.style.accentId).color,
                    viewTag = "color-custom:${preset.name}",
                ) { view ->
                    activeCustomPresetName = preset.name
                    onApplyStyle(preset.style, view.tag as String)
                }
                row.addView(card)
                customCards += preset to card
            }
            repeat(PRESETS_PER_ROW - presetRow.size) {
                row.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            }
        }
    }

    private fun createPresetCard(
        title: String,
        summary: String,
        @ColorInt surfaceColor: Int,
        @ColorInt accentColor: Int,
        viewTag: String,
        onClick: (View) -> Unit,
    ): LinearLayout {
        val dp = activity::playerUiDp
        return LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(PRESET_CARD_HEIGHT_DP), 1f).apply {
                marginStart = dp(PRESET_CARD_MARGIN_DP)
                marginEnd = dp(PRESET_CARD_MARGIN_DP)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            tag = viewTag
            setPadding(dp(CARD_PAD_H_DP), dp(CARD_PAD_V_DP), dp(CARD_PAD_H_DP), dp(CARD_PAD_V_DP))
            background = ResourcesCompat.getDrawable(
                activity.resources,
                R.drawable.bg_player_title_style_tab,
                activity.theme,
            )
            addView(createDualSwatchView(surfaceColor, accentColor))
            addView(createCardTextColumn(title, summary))
            setOnClickListener(onClick)
        }
    }

    private fun createDualSwatchView(@ColorInt surfaceColor: Int, @ColorInt accentColor: Int): View {
        val size = activity.playerUiDp(PRESET_BADGE_SIZE_DP)
        return View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = activity.playerUiDp(PRESET_BADGE_GAP_DP)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(surfaceColor)
                setStroke(activity.playerUiDp(PRESET_BADGE_RING_DP).coerceAtLeast(2), accentColor)
            }
        }
    }

    private fun createCardTextColumn(title: String, summary: String): LinearLayout = LinearLayout(activity).apply {
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        orientation = LinearLayout.VERTICAL
        addView(TextView(activity).apply {
            text = title
            setTextColor(activity.getColor(R.color.tv_text))
            setTypeface(typeface, Typeface.BOLD)
            textSize = PRESET_TITLE_SIZE_SP
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            UiFont.applyToTextView(this)
            AppearanceTheme.applyTextPalette(this)
        })
        addView(TextView(activity).apply {
            text = summary
            setTextColor(activity.getColor(R.color.tv_text_dim))
            textSize = PRESET_SUMMARY_SIZE_SP
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            UiFont.applyToTextView(this)
            AppearanceTheme.applyTextPalette(this)
        })
    }

    private fun addHeading(parent: LinearLayout, labelRes: Int, hasTopGap: Boolean): TextView =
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

    private fun cyclePreset(delta: Int) {
        val builtIns = ColorThemeBuiltInPreset.entries.map { ColorPresetChoice(it.style, null) }
        val custom = customPresets.map { ColorPresetChoice(it.style, it.name) }
        val choices = builtIns + custom
        if (choices.isEmpty()) return
        val style = currentStyle().normalized()
        val current = activeCustomPresetName?.let { name ->
            choices.indexOfFirst { it.customName.equals(name, ignoreCase = true) }
        }?.takeIf { it >= 0 } ?: choices.indexOfFirst {
            it.customName == null && it.style == style
        }
        val base = current.takeIf { it >= 0 } ?: if (delta > 0) -1 else 0
        val next = (base + delta).mod(choices.size)
        val choice = choices[next]
        activeCustomPresetName = choice.customName
        onApplyStyle(choice.style, null)
    }

    private fun savePreset() {
        activity.showCustomPresetNameDialog(
            currentName = activeCustomPresetName,
            chrome = PlayerDialogChrome.CONTROLS_PREVIEW,
        ) { name ->
            val updated = ColorThemeCustomPresetStore.read(preferences).filterNot { preset ->
                preset.name.equals(name, ignoreCase = true) ||
                    preset.name.equals(activeCustomPresetName, ignoreCase = true)
            } + ColorThemeCustomPreset(name, currentStyle().normalized())
            val savedPresets = ColorThemeCustomPresetStore.write(preferences, updated)
            if (savedPresets == null) {
                activity.showToast(activity.getString(R.string.preset_transfer_limit))
                return@showCustomPresetNameDialog
            }
            customPresets = savedPresets
            activeCustomPresetName = name
            activity.showToast(activity.getString(R.string.custom_preset_saved), name)
            rebuildCustomPresetsSection()
            updatePresetsInPlace()
            renderFooter()
        }
    }

    private fun deletePreset() {
        val name = activeCustomPresetName ?: return
        customPresets = ColorThemeCustomPresetStore.read(preferences)
            .filterNot { it.name.equals(name, ignoreCase = true) }
        ColorThemeCustomPresetStore.write(preferences, customPresets)
        activeCustomPresetName = null
        activity.showToast(activity.getString(R.string.custom_preset_deleted), name)
        rebuildCustomPresetsSection()
        updatePresetsInPlace()
        renderFooter()
    }
}

private data class ColorPresetChoice(
    val style: ColorThemeCustomization,
    val customName: String?,
)

@ColorInt
internal fun ColorThemeCustomization.previewSurfaceColor(): Int {
    val accent = appearanceColorChoice(accentId).color
    return when (surfaceBase) {
        ColorSurfaceBase.OBSIDIAN -> Color.rgb(OBSIDIAN_R, OBSIDIAN_G, OBSIDIAN_B)
        ColorSurfaceBase.PITCH_GRAPHITE -> Color.rgb(PITCH_R, PITCH_G, PITCH_B)
        ColorSurfaceBase.WARM_CARBON -> Color.rgb(WARM_R, WARM_G, WARM_B)
        ColorSurfaceBase.COOL_SLATE -> Color.rgb(COOL_R, COOL_G, COOL_B)
        ColorSurfaceBase.PURE_BLACK,
        ColorSurfaceBase.OG_PURE_BLACK,
        ColorSurfaceBase.OLED_BLACK,
        ColorSurfaceBase.OLED_VOID -> Color.BLACK
        ColorSurfaceBase.ACCENT_SUBTLE -> blendRgb(Color.rgb(OBSIDIAN_R, OBSIDIAN_G, OBSIDIAN_B), accent, SUBTLE_WEIGHT)
        ColorSurfaceBase.ACCENT_RICH -> blendRgb(Color.rgb(RICH_BASE_R, RICH_BASE_G, RICH_BASE_B), accent, RICH_WEIGHT)
    }
}

@ColorInt
private fun blendRgb(@ColorInt base: Int, @ColorInt accent: Int, weight: Float): Int {
    val inv = 1f - weight
    val red = (Color.red(base) * inv + Color.red(accent) * weight).roundToInt().coerceIn(0, MAX_CHANNEL)
    val green = (Color.green(base) * inv + Color.green(accent) * weight).roundToInt().coerceIn(0, MAX_CHANNEL)
    val blue = (Color.blue(base) * inv + Color.blue(accent) * weight).roundToInt().coerceIn(0, MAX_CHANNEL)
    return Color.rgb(red, green, blue)
}

private const val PRESETS_PER_ROW = 3
private const val PRESET_CARD_HEIGHT_DP = 64
private const val PRESET_CARD_MARGIN_DP = 4
private const val CARD_PAD_H_DP = 10
private const val CARD_PAD_V_DP = 8
private const val PRESET_BADGE_SIZE_DP = 24
private const val PRESET_BADGE_GAP_DP = 10
private const val PRESET_BADGE_RING_DP = 3
private const val PRESET_TITLE_SIZE_SP = 12f
private const val PRESET_SUMMARY_SIZE_SP = 10f
private const val HEADING_TOP_GAP_DP = 12
private const val HEADING_BOTTOM_GAP_DP = 6
private const val HEADING_TEXT_SIZE_SP = 11f
private const val DISABLED_ACTION_ALPHA = 0.45f
private const val OBSIDIAN_R = 18
private const val OBSIDIAN_G = 21
private const val OBSIDIAN_B = 27
private const val PITCH_R = 9
private const val PITCH_G = 11
private const val PITCH_B = 14
private const val WARM_R = 24
private const val WARM_G = 22
private const val WARM_B = 20
private const val COOL_R = 16
private const val COOL_G = 23
private const val COOL_B = 34
private const val RICH_BASE_R = 12
private const val RICH_BASE_G = 14
private const val RICH_BASE_B = 18
private const val SUBTLE_WEIGHT = 0.14f
private const val RICH_WEIGHT = 0.30f
private const val MAX_CHANNEL = 255
