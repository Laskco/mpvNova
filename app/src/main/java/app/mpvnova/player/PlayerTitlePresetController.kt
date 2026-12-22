package app.mpvnova.player

import android.content.SharedPreferences
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.content.res.AppCompatResources
import app.mpvnova.player.databinding.DialogPlayerTitleStyleBinding

internal class PlayerTitlePresetController(
    private val activity: MPVActivity,
    private val panel: DialogPlayerTitleStyleBinding,
    private val preferences: SharedPreferences,
    private val onPresetApplied: (PlayerTitleStyle, String?) -> Unit,
) {
    private val builtInPresetButtons = mutableListOf<Pair<PlayerTitleBuiltInPreset, Button>>()
    private val customPresetButtons = mutableListOf<Pair<PlayerTitleCustomPreset, Button>>()
    private var customPresetsSection: LinearLayout? = null
    private var presetsBuilt = false
    private var customPresets = PlayerTitleCustomPresetStore.read(preferences)
    private var activeCustomPresetName = customPresets
        .firstOrNull { it.style == activity.playerTitleStyle.normalized() }
        ?.name

    val exportName: String
        get() = activeCustomPresetName ?: activity.getString(R.string.player_title_style_title)

    fun acceptImported(preset: PlayerTitleCustomPreset, savedPresets: List<PlayerTitleCustomPreset>) {
        customPresets = savedPresets
        activeCustomPresetName = preset.name
        rebuildCustomPresetsSection()
        onPresetApplied(preset.style, null)
    }

    fun bind() {
        panel.titleStylePresetMinusBtn.setOnClickListener { cycle(-1) }
        panel.titleStylePresetPlusBtn.setOnClickListener { cycle(1) }
        panel.titleStylePresetSaveBtn.setOnClickListener { save() }
        panel.titleStylePresetDeleteBtn.setOnClickListener { delete() }
    }

    fun clearSelection() {
        activeCustomPresetName = null
    }

    fun ensurePresetsBuilt(container: LinearLayout) {
        if (presetsBuilt) return
        presetsBuilt = true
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
        if (!presetsBuilt) return
        val normalized = activity.playerTitleStyle.normalized()
        val activeBuiltIn = PlayerTitleBuiltInPreset.entries.firstOrNull {
            playerTitleBuiltInStyle(it).normalized() == normalized
        }
        builtInPresetButtons.forEach { (preset, button) ->
            val selected = activeCustomPresetName == null && activeBuiltIn == preset
            if (button.isSelected != selected) button.isSelected = selected
            if (button.isActivated != selected) button.isActivated = selected
        }
        customPresetButtons.forEach { (preset, button) ->
            val selected = activeCustomPresetName.equals(preset.name, ignoreCase = true)
            if (button.isSelected != selected) button.isSelected = selected
            if (button.isActivated != selected) button.isActivated = selected
        }
    }

    fun focusActivePreset() {
        val target = customPresetButtons.firstOrNull { (_, button) -> button.isSelected }?.second
            ?: builtInPresetButtons.firstOrNull { (_, button) -> button.isSelected }?.second
            ?: builtInPresetButtons.firstOrNull()?.second
        target?.requestFocus()
    }

    fun render() {
        val saved = customPresets
            .firstOrNull { it.name.equals(activeCustomPresetName, ignoreCase = true) }
        val normalized = activity.playerTitleStyle.normalized()
        val builtIn = PlayerTitleBuiltInPreset.entries.firstOrNull {
            playerTitleBuiltInStyle(it).normalized() == normalized
        }
        panel.titleStylePresetValue.setTextIfChanged(
            when {
                saved != null && saved.style == activity.playerTitleStyle -> saved.name
                saved != null -> activity.getString(R.string.custom_preset_modified, saved.name)
                builtIn != null -> activity.getString(builtIn.labelRes())
                else -> activity.getString(R.string.custom_preset_unsaved)
            },
        )
        val hasSaved = saved != null
        if (!hasSaved && panel.titleStylePresetDeleteBtn.hasFocus()) {
            panel.titleStylePresetSaveBtn.requestFocus()
        }
        if (panel.titleStylePresetDeleteBtn.isEnabled != hasSaved) {
            panel.titleStylePresetDeleteBtn.isEnabled = hasSaved
        }
        val targetAlpha = if (hasSaved) 1f else DISABLED_ACTION_ALPHA
        if (panel.titleStylePresetDeleteBtn.alpha != targetAlpha) {
            panel.titleStylePresetDeleteBtn.alpha = targetAlpha
        }
        updatePresetsInPlace()
    }

    private fun buildBuiltInPresets(container: LinearLayout) {
        PlayerTitleBuiltInPreset.entries.chunked(TITLE_PRESETS_PER_ROW).forEach { presetRow ->
            val row = activity.newPlayerUiEditorRow(container)
            presetRow.forEach { preset ->
                val text = activity.getString(
                    R.string.player_ui_preset_text_format,
                    activity.getString(preset.labelRes()),
                    activity.getString(preset.summaryRes()),
                )
                val button = createPresetButton(text, "title-preset:${preset.name}") { view ->
                    activeCustomPresetName = null
                    onPresetApplied(playerTitleBuiltInStyle(preset), view.tag as String)
                }
                row.addView(button)
                builtInPresetButtons += preset to button
            }
            repeat(TITLE_PRESETS_PER_ROW - presetRow.size) {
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
        customPresets.chunked(TITLE_PRESETS_PER_ROW).forEach { presetRow ->
            val row = activity.newPlayerUiEditorRow(section)
            presetRow.forEach { preset ->
                val text = activity.getString(
                    R.string.player_ui_preset_text_format,
                    preset.name,
                    activity.getString(R.string.custom_preset_saved_summary),
                )
                val button = createPresetButton(text, "title-custom-preset:${preset.name}") { view ->
                    activeCustomPresetName = preset.name
                    onPresetApplied(preset.style, view.tag as String)
                }
                row.addView(button)
                customPresetButtons += preset to button
            }
            repeat(TITLE_PRESETS_PER_ROW - presetRow.size) {
                row.addView(View(activity), createPresetSpacerParams())
            }
        }
    }

    private fun createPresetSpacerParams() = LinearLayout.LayoutParams(0, 1, 1f).apply {
        marginStart = activity.playerUiDp(TITLE_PRESET_BUTTON_MARGIN_DP)
        marginEnd = activity.playerUiDp(TITLE_PRESET_BUTTON_MARGIN_DP)
    }

    private fun createPresetButton(label: String, viewTag: String, onClick: (View) -> Unit) = Button(activity).apply {
        layoutParams = LinearLayout.LayoutParams(0, activity.playerUiDp(TITLE_PRESET_BUTTON_HEIGHT_DP), 1f).apply {
            marginStart = activity.playerUiDp(TITLE_PRESET_BUTTON_MARGIN_DP)
            marginEnd = activity.playerUiDp(TITLE_PRESET_BUTTON_MARGIN_DP)
        }
        setPadding(
            activity.playerUiDp(TITLE_PRESET_BUTTON_H_PADDING_DP),
            0,
            activity.playerUiDp(TITLE_PRESET_BUTTON_H_PADDING_DP),
            0,
        )
        background = AppCompatResources.getDrawable(activity, R.drawable.bg_player_title_style_tab)
        isAllCaps = false
        setTextColor(activity.getColor(R.color.tv_text))
        text = label
        textSize = TITLE_PRESET_BUTTON_TEXT_SIZE_SP
        gravity = Gravity.CENTER
        tag = viewTag
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
        setOnClickListener(onClick)
    }

    private fun cycle(delta: Int) {
        val builtIns = PlayerTitleBuiltInPreset.entries.map {
            TitlePresetChoice(playerTitleBuiltInStyle(it), null)
        }
        val custom = customPresets.map {
            TitlePresetChoice(it.style, it.name)
        }
        val choices = builtIns + custom
        if (choices.isEmpty()) return
        val normalized = activity.playerTitleStyle.normalized()
        val current = activeCustomPresetName?.let { name ->
            choices.indexOfFirst { it.customName.equals(name, ignoreCase = true) }
        }?.takeIf { it >= 0 } ?: choices.indexOfFirst {
            it.customName == null && it.style.normalized() == normalized
        }
        val fallback = if (delta > 0) -1 else 0
        val next = Math.floorMod((current.takeIf { it >= 0 } ?: fallback) + delta, choices.size)
        val choice = choices[next]
        activeCustomPresetName = choice.customName
        onPresetApplied(choice.style, null)
    }

    private fun save() {
        activity.showCustomPresetNameDialog(
            currentName = activeCustomPresetName,
            chrome = PlayerDialogChrome.TITLE_AND_CLOCK_PREVIEW,
        ) { name ->
            val updated = PlayerTitleCustomPresetStore.read(preferences).filterNot { preset ->
                preset.name.equals(name, ignoreCase = true) ||
                    preset.name.equals(activeCustomPresetName, ignoreCase = true)
            } + PlayerTitleCustomPreset(name, activity.playerTitleStyle)
            val savedPresets = PlayerTitleCustomPresetStore.write(preferences, updated)
            if (savedPresets == null) {
                activity.showToast(activity.getString(R.string.preset_transfer_limit))
                return@showCustomPresetNameDialog
            }
            customPresets = savedPresets
            activeCustomPresetName = name
            activity.showToast(activity.getString(R.string.custom_preset_saved), name)
            rebuildCustomPresetsSection()
            render()
        }
    }

    private fun delete() {
        val name = activeCustomPresetName ?: return
        customPresets = PlayerTitleCustomPresetStore.read(preferences)
            .filterNot { it.name.equals(name, ignoreCase = true) }
        PlayerTitleCustomPresetStore.write(preferences, customPresets)
        activeCustomPresetName = null
        activity.showToast(activity.getString(R.string.custom_preset_deleted), name)
        rebuildCustomPresetsSection()
        render()
    }
}

private data class TitlePresetChoice(
    val style: PlayerTitleStyle,
    val customName: String?,
)

private fun PlayerTitleBuiltInPreset.labelRes() = when (this) {
    PlayerTitleBuiltInPreset.DEFAULT -> R.string.player_title_preset_default
    PlayerTitleBuiltInPreset.CINEMA -> R.string.player_title_preset_cinema
    PlayerTitleBuiltInPreset.MINIMAL -> R.string.player_title_preset_minimal
    PlayerTitleBuiltInPreset.BROADCAST -> R.string.player_title_preset_broadcast
    PlayerTitleBuiltInPreset.NEON -> R.string.player_title_preset_neon
    PlayerTitleBuiltInPreset.ACCESSIBLE -> R.string.player_title_preset_accessible
    PlayerTitleBuiltInPreset.TRANSPARENT -> R.string.player_title_preset_transparent
    PlayerTitleBuiltInPreset.UNIFIED_BAR -> R.string.player_title_preset_unified_bar
    PlayerTitleBuiltInPreset.EPISODE_CARD -> R.string.player_title_preset_episode_card
    PlayerTitleBuiltInPreset.EDITORIAL -> R.string.player_title_preset_editorial
    PlayerTitleBuiltInPreset.CORNER_BADGES -> R.string.player_title_preset_corner_badges
    PlayerTitleBuiltInPreset.OLED_STEALTH -> R.string.player_title_preset_oled_stealth
    PlayerTitleBuiltInPreset.THEATER_GLASS -> R.string.player_title_preset_theater_glass
    PlayerTitleBuiltInPreset.STUDIO_HUD -> R.string.player_title_preset_studio_hud
    PlayerTitleBuiltInPreset.SOFT_PILL -> R.string.player_title_preset_soft_pill
    PlayerTitleBuiltInPreset.POSTER -> R.string.player_title_preset_poster
    PlayerTitleBuiltInPreset.SPLIT_GLASS -> R.string.player_title_preset_split_glass
}

private fun PlayerTitleBuiltInPreset.summaryRes() = when (this) {
    PlayerTitleBuiltInPreset.DEFAULT -> R.string.player_title_preset_default_summary
    PlayerTitleBuiltInPreset.CINEMA -> R.string.player_title_preset_cinema_summary
    PlayerTitleBuiltInPreset.MINIMAL -> R.string.player_title_preset_minimal_summary
    PlayerTitleBuiltInPreset.BROADCAST -> R.string.player_title_preset_broadcast_summary
    PlayerTitleBuiltInPreset.NEON -> R.string.player_title_preset_neon_summary
    PlayerTitleBuiltInPreset.ACCESSIBLE -> R.string.player_title_preset_accessible_summary
    PlayerTitleBuiltInPreset.TRANSPARENT -> R.string.player_title_preset_transparent_summary
    PlayerTitleBuiltInPreset.UNIFIED_BAR -> R.string.player_title_preset_unified_bar_summary
    PlayerTitleBuiltInPreset.EPISODE_CARD -> R.string.player_title_preset_episode_card_summary
    PlayerTitleBuiltInPreset.EDITORIAL -> R.string.player_title_preset_editorial_summary
    PlayerTitleBuiltInPreset.CORNER_BADGES -> R.string.player_title_preset_corner_badges_summary
    PlayerTitleBuiltInPreset.OLED_STEALTH -> R.string.player_title_preset_oled_stealth_summary
    PlayerTitleBuiltInPreset.THEATER_GLASS -> R.string.player_title_preset_theater_glass_summary
    PlayerTitleBuiltInPreset.STUDIO_HUD -> R.string.player_title_preset_studio_hud_summary
    PlayerTitleBuiltInPreset.SOFT_PILL -> R.string.player_title_preset_soft_pill_summary
    PlayerTitleBuiltInPreset.POSTER -> R.string.player_title_preset_poster_summary
    PlayerTitleBuiltInPreset.SPLIT_GLASS -> R.string.player_title_preset_split_glass_summary
}

private const val TITLE_PRESETS_PER_ROW = 3
private const val TITLE_PRESET_BUTTON_HEIGHT_DP = 70
private const val TITLE_PRESET_BUTTON_MARGIN_DP = 5
private const val TITLE_PRESET_BUTTON_H_PADDING_DP = 10
private const val TITLE_PRESET_BUTTON_TEXT_SIZE_SP = 11f
private const val DISABLED_ACTION_ALPHA = 0.45f
