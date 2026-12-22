package app.mpvnova.player

import android.content.SharedPreferences
import android.view.View
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.doOnNextLayout
import app.mpvnova.player.databinding.DialogPlayerTitleStyleBinding
import app.mpvnova.player.preferences.SettingsChoiceItem

internal class PlayerTitleStylePanelController(
    private val activity: MPVActivity,
    private val panel: DialogPlayerTitleStyleBinding,
    private val preferences: SharedPreferences,
    private val onPreviewChanged: () -> Unit,
    private val onMovePanel: (PlayerTitlePart, () -> Unit) -> Unit,
) {
    private var selectedPart = PlayerTitlePart.TITLE
    private var showingPresets = false
    private val history = PlayerAppearanceEditHistory(activity.playerTitleStyle.normalized())
    private val presetController = PlayerTitlePresetController(
        activity,
        panel,
        preferences,
        ::applyPreset,
    )
    private val controls = activity.buildPlayerTitleStyleControls(panel, ::adjust, ::pickCustomColor)
    private val tabs by lazy {
        mapOf(
            PlayerTitlePart.SEASON to panel.titleStyleSeasonTab,
            PlayerTitlePart.EPISODE_NUMBER to panel.titleStyleEpisodeNumberTab,
            PlayerTitlePart.TITLE to panel.titleStyleTitleTab,
            PlayerTitlePart.EPISODE_TITLE to panel.titleStyleEpisodeTab,
            PlayerTitlePart.DATE to panel.titleStyleDateTab,
            PlayerTitlePart.CLOCK to panel.titleStyleClockTab,
            PlayerTitlePart.ENDS_AT to panel.titleStyleEndsAtTab,
        )
    }

    fun bind() {
        panel.titleStyleScroll.isFocusable = false
        panel.titleStyleScroll.isFocusableInTouchMode = false
        panel.titleStylePresetsBtn.setOnClickListener { togglePresetsView() }
        TooltipCompat.setTooltipText(panel.titleStyleMoreBtn, activity.getString(R.string.appearance_editor_actions))
        panel.titleStyleMoreBtn.setOnClickListener { showEditorActions() }
        panel.root.setTag(R.id.player_title_style_controls, controls)
        tabs.forEach { (part, button) -> button.setOnClickListener { select(part) } }
        panel.titleStyleResetPartBtn.setOnClickListener { resetStyles(all = false) }
        panel.titleStyleResetAllBtn.setOnClickListener { resetStyles(all = true) }
        panel.titleStyleVisibilityBtn.setOnClickListener { toggleVisibility() }
        panel.titleStyleSeparatorBtn.setOnClickListener { cycleSeparator() }
        panel.titleStyleMoveBtn.setOnClickListener {
            onMovePanel(selectedPart) {
                history.record(activity.playerTitleStyle.normalized())
                refreshControls()
            }
        }
        panel.titleStyleResetPositionBtn.setOnClickListener {
            activity.playerTitleStyle = activity.playerTitleStyle.withDefaultPanelPosition(
                selectedPart,
            )
            PlayerTitlePanelStyleStore.write(preferences, activity.playerTitleStyle)
            refreshPreview()
        }
        presetController.bind()
    }

    private fun showEditorActions() {
        val toTitle = selectedPart.isTitlePart()
        activity.showAppearanceEditorActions(
            history = history,
            applyStyle = { applyPreset(it, null) },
            copyActions = listOf(
                SettingsChoiceItem(
                    activity.getString(if (toTitle) R.string.appearance_copy_clock else R.string.appearance_copy_title),
                    detail = activity.getString(R.string.appearance_copy_detail),
                ) { applyPreset(activity.playerTitleStyle.copyOtherPanelAppearance(toTitle), null) },
                SettingsChoiceItem(
                    activity.getString(R.string.appearance_copy_player_surface),
                    detail = activity.getString(R.string.appearance_copy_surface_detail),
                ) {
                    val style = activity.playerTitleStyle
                    applyPreset(
                        style.withPanelStyle(
                            selectedPart,
                            style.panelStyleFor(selectedPart).withSurfaceFrom(activity.playerUiCustomization),
                        ),
                        null,
                    )
                },
            ),
            exportPreset = {
                activity.presetTransfer.exportTitle(presetController.exportName, activity.playerTitleStyle)
            },
            importPreset = { activity.presetTransfer.importTitle(presetController::acceptImported) },
        )
    }

    private fun togglePresetsView() {
        if (showingPresets) {
            select(selectedPart)
            return
        }
        showingPresets = true
        presetController.ensurePresetsBuilt(panel.titleStylePresetsContainer)
        panel.titleStyleControlsContainer.setVisibilityIfChanged(View.GONE)
        panel.titleStylePresetsContainer.setVisibilityIfChanged(View.VISIBLE)
        panel.titleStylePresetsBtn.isActivated = true
        panel.titleStylePresetsBtn.isSelected = true
        tabs.values.forEach { button ->
            button.isActivated = false
            button.isSelected = false
        }
        presetController.render()
        panel.titleStyleScroll.scrollTo(0, 0)
        panel.titleStyleScroll.doOnNextLayout {
            if (showingPresets) {
                panel.titleStyleScroll.post {
                    if (showingPresets) {
                        presetController.focusActivePreset()
                    }
                }
            }
        }
    }

    fun select(part: PlayerTitlePart) {
        val wasShowingPresets = showingPresets
        showingPresets = false
        selectedPart = part
        panel.titleStylePresetsContainer.setVisibilityIfChanged(View.GONE)
        panel.titleStyleControlsContainer.setVisibilityIfChanged(View.VISIBLE)
        panel.titleStylePresetsBtn.isActivated = false
        panel.titleStylePresetsBtn.isSelected = false
        tabs.forEach { (candidate, button) ->
            button.isActivated = candidate == part
            button.isSelected = candidate == part
        }
        panel.titleStyleResetPartBtn.text = activity.getString(
            R.string.player_title_style_reset_part_named,
            activity.playerTitlePartLabel(part),
        )
        if (wasShowingPresets) {
            panel.titleStyleScroll.scrollTo(0, 0)
        }
        refreshControls()
    }

    private fun adjust(control: PlayerTitleStyleControl, delta: Int) {
        if (control == PlayerTitleStyleControl.METADATA_FORMAT ||
            control == PlayerTitleStyleControl.COMBINED_PANELS
        ) {
            val style = activity.playerTitleStyle
            activity.playerTitleStyle = if (control == PlayerTitleStyleControl.METADATA_FORMAT) {
                style.copy(metadataFormat = cyclePlayerTitleValue(
                    PlayerTitleMetadataFormat.entries, style.metadataFormat, delta,
                ))
            } else {
                style.copy(combinedPanels = !style.combinedPanels)
            }
            PlayerTitleStyleStore.write(preferences, activity.playerTitleStyle)
        } else if (control.isPanelControl()) {
            activity.playerTitleStyle = activity.playerTitleStyle.withPanelStyle(
                selectedPart,
                adjustPlayerTitlePanelStyle(
                    activity.playerTitleStyle.panelStyleFor(selectedPart),
                    control,
                    delta,
                ),
            )
            PlayerTitlePanelStyleStore.write(preferences, activity.playerTitleStyle)
        } else if (control == PlayerTitleStyleControl.POSITION) {
            activity.playerTitleStyle = activity.playerTitleStyle.movePart(selectedPart, delta)
            PlayerTitleStyleStore.writeOrders(preferences, activity.playerTitleStyle)
        } else {
            val updated = activity.adjustPlayerTitleStyle(
                activity.playerTitleStyle.forPart(selectedPart),
                control,
                delta,
            )
            activity.playerTitleStyle = activity.playerTitleStyle.withPart(selectedPart, updated)
            PlayerTitleStyleStore.writePart(preferences, selectedPart, updated)
        }
        refreshPreview()
    }

    private fun pickCustomColor(control: PlayerTitleStyleControl) {
        val part = selectedPart
        val style = activity.playerTitleStyle.forPart(part)
        val isOutline = control == PlayerTitleStyleControl.OUTLINE_COLOR
        val initialColor = if (isOutline) {
            activity.resolvePlayerTitleOutlineColor(style)
        } else {
            activity.resolvePlayerTitleTextColor(style)
        }
        val hasCustom = if (isOutline) style.customOutlineColorHex != null else style.customColorHex != null
        val title = "${activity.playerTitlePartLabel(part)} · ${activity.getString(control.labelRes)}"
        showCustomColorPickerDialog(
            context = activity,
            options = CustomColorPickerOptions(
                title = title,
                initialColor = initialColor,
                placement = CustomColorPickerPlacement.BELOW_TOP_BAR,
                allowClear = hasCustom,
                clearLabel = activity.getString(R.string.custom_color_use_default),
                onColorApplied = { picked ->
                    val hex = formatColorHex(picked)
                    val current = activity.playerTitleStyle.forPart(part)
                    val updated = if (isOutline) {
                        current.copy(customOutlineColorHex = hex)
                    } else {
                        current.copy(customColorHex = hex)
                    }
                    activity.playerTitleStyle = activity.playerTitleStyle.withPart(part, updated)
                    PlayerTitleStyleStore.writePart(preferences, part, updated)
                    refreshPreview()
                },
                onCleared = {
                    val current = activity.playerTitleStyle.forPart(part)
                    val updated = if (isOutline) {
                        current.copy(customOutlineColorHex = null)
                    } else {
                        current.copy(customColorHex = null)
                    }
                    activity.playerTitleStyle = activity.playerTitleStyle.withPart(part, updated)
                    PlayerTitleStyleStore.writePart(preferences, part, updated)
                    refreshPreview()
                },
            ),
        )
    }

    private fun resetStyles(all: Boolean) {
        if (all) {
            presetController.clearSelection()
            PlayerTitleStyleStore.resetAll(preferences)
        } else {
            PlayerTitleStyleStore.resetPart(preferences, selectedPart)
        }
        activity.playerTitleStyle = PlayerTitleStyleStore.read(preferences)
        refreshPreview()
    }

    private fun toggleVisibility() {
        val updated = activity.playerTitleStyle.forPart(selectedPart).let { style ->
            style.copy(visible = !style.visible)
        }
        activity.playerTitleStyle = activity.playerTitleStyle.withPart(selectedPart, updated)
        PlayerTitleStyleStore.writePart(preferences, selectedPart, updated)
        refreshPreview()
    }

    private fun cycleSeparator() {
        val separator = cyclePlayerTitleValue(
            PlayerTitleSeparator.entries,
            activity.playerTitleStyle.separator,
            1,
        )
        activity.playerTitleStyle = activity.playerTitleStyle.copy(separator = separator)
        PlayerTitleStyleStore.writeSeparator(preferences, separator)
        refreshPreview()
    }

    private fun refreshPreview(focusTag: String? = null) {
        history.record(activity.playerTitleStyle.normalized())
        activity.showPlayerTitleStylePreview()
        if (showingPresets) {
            refreshControls()
            if (focusTag != null) {
                panel.titleStylePresetsContainer.findViewWithTag<View>(focusTag)
                    ?.takeIf { it.isEnabled && it.isFocusable }
                    ?.requestFocus()
            }
        } else {
            select(selectedPart)
        }
        onPreviewChanged()
    }

    private fun refreshControls() {
        activity.renderPlayerTitleStyleControls(controls, selectedPart)
        activity.renderPlayerTitleFooterActions(panel, selectedPart)
        panel.titleStyleMoveBtn.text = activity.getString(
            if (activity.playerTitleStyle.combinedPanels) {
                R.string.player_title_extra_move_shared
            } else if (selectedPart.isTitlePart()) {
                R.string.player_title_style_move_title_panel
            } else {
                R.string.player_title_style_move_clock_panel
            },
        )
        panel.titleStyleResetPositionBtn.text = activity.getString(
            if (activity.playerTitleStyle.combinedPanels) {
                R.string.player_title_extra_reset_shared
            } else if (selectedPart.isTitlePart()) {
                R.string.player_title_style_reset_title_position
            } else {
                R.string.player_title_style_reset_clock_position
            },
        )
        presetController.render()
    }

    private fun applyPreset(style: PlayerTitleStyle, focusTag: String? = null) {
        activity.playerTitleStyle = style.normalized()
        PlayerTitleStyleStore.write(preferences, activity.playerTitleStyle)
        refreshPreview(focusTag)
    }
}

private fun PlayerTitleStyle.withDefaultPanelPosition(part: PlayerTitlePart): PlayerTitleStyle {
    val defaults = if (combinedPanels || part.isTitlePart()) {
        PlayerTitlePanelStyle.TITLE_DEFAULT
    } else {
        PlayerTitlePanelStyle.CLOCK_DEFAULT
    }
    return withPanelStyle(
        part,
        panelStyleFor(part).copy(
            alignment = defaults.alignment,
            verticalOffsetDp = defaults.verticalOffsetDp,
            manualPosition = false,
            horizontalOffsetDp = defaults.horizontalOffsetDp,
        ),
    )
}
