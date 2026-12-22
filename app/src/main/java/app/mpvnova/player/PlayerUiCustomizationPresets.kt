package app.mpvnova.player

import android.content.SharedPreferences
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.content.res.AppCompatResources
import app.mpvnova.player.databinding.DialogPlayerUiCustomizationBinding

internal class PlayerUiCustomizationPresets(
    private val activity: MPVActivity,
    private val panel: DialogPlayerUiCustomizationBinding,
    private val preferences: SharedPreferences,
    private val onApplyStyle: (PlayerUiCustomization, String?) -> Unit,
) {
    private val builtInPresetButtons = mutableListOf<Pair<PlayerUiPreset, Button>>()
    private val customPresetButtons = mutableListOf<Pair<PlayerUiCustomPreset, Button>>()
    private var customPresetsSection: LinearLayout? = null
    private var customPresets = PlayerUiCustomPresetStore.read(preferences)
    private var activeCustomPresetName = customPresets
        .firstOrNull { it.style == activity.playerUiCustomization.normalized() }
        ?.name

    val exportName: String
        get() = activeCustomPresetName ?: activity.getString(R.string.player_ui_customization_title)

    fun bindFooterActions() {
        panel.playerUiPresetMinusBtn.setOnClickListener { cyclePreset(-1) }
        panel.playerUiPresetPlusBtn.setOnClickListener { cyclePreset(1) }
        panel.playerUiPresetSaveBtn.setOnClickListener { savePreset() }
        panel.playerUiPresetDeleteBtn.setOnClickListener { deletePreset() }
    }

    fun clearSelection() {
        activeCustomPresetName = null
    }

    fun acceptImported(preset: PlayerUiCustomPreset, savedPresets: List<PlayerUiCustomPreset>) {
        customPresets = savedPresets
        activeCustomPresetName = preset.name
        rebuildCustomPresetsSection()
        onApplyStyle(preset.style, null)
    }

    fun buildPresetsTab(container: LinearLayout) {
        activity.addPlayerUiSectionHeading(container, R.string.player_ui_section_built_in_presets, false)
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
        val activeBuiltIn = playerUiPresetFor(activity.playerUiCustomization)
        builtInPresetButtons.forEach { (preset, button) ->
            val selected = activeBuiltIn == preset
            if (button.isSelected != selected) button.isSelected = selected
            if (button.isActivated != selected) button.isActivated = selected
        }
        customPresetButtons.forEach { (preset, button) ->
            val selected = activeCustomPresetName.equals(preset.name, ignoreCase = true)
            if (button.isSelected != selected) button.isSelected = selected
            if (button.isActivated != selected) button.isActivated = selected
        }
    }

    fun renderFooter() {
        val saved = customPresets
            .firstOrNull { it.name.equals(activeCustomPresetName, ignoreCase = true) }
        val label = when {
            saved != null && saved.style == activity.playerUiCustomization -> saved.name
            saved != null -> activity.getString(R.string.custom_preset_modified, saved.name)
            else -> playerUiPresetFor(activity.playerUiCustomization).takeUnless {
                it == PlayerUiPreset.CUSTOM
            }?.let { activity.getString(it.labelRes()) }
                ?: activity.getString(R.string.custom_preset_unsaved)
        }
        panel.playerUiPresetValue.setTextIfChanged(label)
        val hasSaved = saved != null
        if (!hasSaved && panel.playerUiPresetDeleteBtn.hasFocus()) {
            panel.playerUiPresetSaveBtn.requestFocus()
        }
        if (panel.playerUiPresetDeleteBtn.isEnabled != hasSaved) {
            panel.playerUiPresetDeleteBtn.isEnabled = hasSaved
        }
        val targetAlpha = if (hasSaved) 1f else DISABLED_ACTION_ALPHA
        if (panel.playerUiPresetDeleteBtn.alpha != targetAlpha) {
            panel.playerUiPresetDeleteBtn.alpha = targetAlpha
        }
    }

    private fun buildBuiltInPresets(container: LinearLayout) {
        BUILT_IN_PRESETS.chunked(PRESETS_PER_ROW).forEach { presetRow ->
            val row = activity.newPlayerUiEditorRow(container)
            presetRow.forEach { preset ->
                val text = activity.getString(
                    R.string.player_ui_preset_text_format,
                    activity.getString(preset.labelRes()),
                    activity.getString(preset.summaryRes()),
                )
                val button = createPresetButton(text, "preset:${preset.name}") { view ->
                    activeCustomPresetName = null
                    onApplyStyle(playerUiPresetStyle(preset), view.tag as String)
                }
                row.addView(button)
                builtInPresetButtons += preset to button
            }
            repeat(PRESETS_PER_ROW - presetRow.size) {
                row.addView(View(activity), createPresetSpacerParams())
            }
        }
    }

    private fun rebuildCustomPresetsSection() {
        val section = customPresetsSection ?: return
        customPresetButtons.clear()
        section.removeAllViews()
        if (customPresets.isEmpty()) {
            section.setVisibilityIfChanged(View.GONE)
            return
        }
        section.setVisibilityIfChanged(View.VISIBLE)
        activity.addPlayerUiSectionHeading(section, R.string.player_ui_section_saved_presets, true)
        customPresets.chunked(PRESETS_PER_ROW).forEach { presetRow ->
            val row = activity.newPlayerUiEditorRow(section)
            presetRow.forEach { preset ->
                val text = activity.getString(
                    R.string.player_ui_preset_text_format,
                    preset.name,
                    activity.getString(R.string.custom_preset_saved_summary),
                )
                val button = createPresetButton(text, "custom-preset:${preset.name}") { view ->
                    activeCustomPresetName = preset.name
                    onApplyStyle(preset.style, view.tag as String)
                }
                row.addView(button)
                customPresetButtons += preset to button
            }
            repeat(PRESETS_PER_ROW - presetRow.size) {
                row.addView(View(activity), createPresetSpacerParams())
            }
        }
    }

    private fun createPresetSpacerParams() = LinearLayout.LayoutParams(0, 1, 1f).apply {
        marginStart = activity.playerUiDp(PRESET_BUTTON_MARGIN_DP)
        marginEnd = activity.playerUiDp(PRESET_BUTTON_MARGIN_DP)
    }

    private fun createPresetButton(label: String, viewTag: String, onClick: (View) -> Unit) = Button(activity).apply {
        layoutParams = LinearLayout.LayoutParams(0, activity.playerUiDp(PRESET_BUTTON_HEIGHT_DP), 1f).apply {
            marginStart = activity.playerUiDp(PRESET_BUTTON_MARGIN_DP)
            marginEnd = activity.playerUiDp(PRESET_BUTTON_MARGIN_DP)
        }
        setPadding(
            activity.playerUiDp(PRESET_BUTTON_H_PADDING_DP),
            0,
            activity.playerUiDp(PRESET_BUTTON_H_PADDING_DP),
            0,
        )
        background = AppCompatResources.getDrawable(activity, R.drawable.bg_player_title_style_tab)
        isAllCaps = false
        setTextColor(activity.getColor(R.color.tv_text))
        text = label
        textSize = PRESET_BUTTON_TEXT_SIZE_SP
        gravity = Gravity.CENTER
        tag = viewTag
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
        setOnClickListener(onClick)
    }

    private fun cyclePreset(delta: Int) {
        val builtIns = BUILT_IN_PRESETS.map { PresetChoice(playerUiPresetStyle(it), null) }
        val custom = customPresets.map { PresetChoice(it.style, it.name) }
        val choices = builtIns + custom
        if (choices.isEmpty()) return
        val current = activeCustomPresetName?.let { name ->
            choices.indexOfFirst { it.customName.equals(name, ignoreCase = true) }
        }?.takeIf { it >= 0 } ?: choices.indexOfFirst {
            it.customName == null && it.style == activity.playerUiCustomization
        }
        val next = Math.floorMod((current.takeIf { it >= 0 } ?: if (delta > 0) -1 else 0) + delta, choices.size)
        val choice = choices[next]
        activeCustomPresetName = choice.customName
        onApplyStyle(choice.style, null)
    }

    private fun savePreset() {
        activity.showCustomPresetNameDialog(
            currentName = activeCustomPresetName,
            chrome = PlayerDialogChrome.CONTROLS_PREVIEW,
        ) { name ->
            val updated = PlayerUiCustomPresetStore.read(preferences).filterNot { preset ->
                preset.name.equals(name, ignoreCase = true) ||
                    preset.name.equals(activeCustomPresetName, ignoreCase = true)
            } + PlayerUiCustomPreset(name, activity.playerUiCustomization)
            val savedPresets = PlayerUiCustomPresetStore.write(preferences, updated)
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
        customPresets = PlayerUiCustomPresetStore.read(preferences)
            .filterNot { it.name.equals(name, ignoreCase = true) }
        PlayerUiCustomPresetStore.write(preferences, customPresets)
        activeCustomPresetName = null
        activity.showToast(activity.getString(R.string.custom_preset_deleted), name)
        rebuildCustomPresetsSection()
        updatePresetsInPlace()
        renderFooter()
    }
}

private data class PresetChoice(
    val style: PlayerUiCustomization,
    val customName: String?,
)

private val BUILT_IN_PRESETS = listOf(
    PlayerUiPreset.DEFAULT,
    PlayerUiPreset.MINIMAL,
    PlayerUiPreset.CINEMA,
    PlayerUiPreset.COMPACT,
    PlayerUiPreset.FLOATING,
    PlayerUiPreset.EDGE_TO_EDGE,
    PlayerUiPreset.TRANSPARENT,
    PlayerUiPreset.FLOATING_PILL,
    PlayerUiPreset.THEATER,
    PlayerUiPreset.STUDIO,
    PlayerUiPreset.COUCH,
    PlayerUiPreset.ANIME,
    PlayerUiPreset.SLIM_GLASS,
    PlayerUiPreset.OLED_STEALTH,
    PlayerUiPreset.BROADCAST,
    PlayerUiPreset.ZEN,
    PlayerUiPreset.SLEEK,
)

private const val PRESET_BUTTON_HEIGHT_DP = 70
private const val PRESET_BUTTON_MARGIN_DP = 5
private const val PRESET_BUTTON_H_PADDING_DP = 10
private const val PRESETS_PER_ROW = 3
private const val DISABLED_ACTION_ALPHA = 0.45f
private const val PRESET_BUTTON_TEXT_SIZE_SP = 11f
