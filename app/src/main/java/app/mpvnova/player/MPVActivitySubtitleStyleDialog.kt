package app.mpvnova.player

import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import app.mpvnova.player.preferences.showSettingsConfirmationDialog

internal fun MPVActivity.openSubtitleStyleDialog(
    returnToParent: (() -> Unit)? = null,
) {
    if (returnToParent != null) overlayChrome.subtitleStyleReturnAction = returnToParent
    overlayChrome.subtitleStyleNavigationPending = false
    val restore = keepPlaybackForDialog()
    val impl = dialogCache.subtitleStyleDialog ?: SubtitleStyleDialog().also {
        dialogCache.subtitleStyleDialog = it
    }
    impl.stateProvider = { subtitleStyleState() }
    impl.presetsProvider = { subtitleStylePresetsSnapshot() }
    impl.onSelectBuiltInPreset = { preset -> applyBuiltInSubtitleStylePreset(preset) }
    impl.onSelectSavedPreset = { index -> applySavedSubtitleStylePresetAt(index) }
    impl.onAdjust = { control, delta -> adjustSubtitleStyle(control, delta) }
    lateinit var dialog: AlertDialog
    bindSubtitleStyleNavigation(impl) { dialog.dismiss() }
    impl.onDone = { dialog.dismiss() }
    impl.onCyclePreset = { delta ->
        subtitleState.editingSubtitleStylePreset = null
        cycleSubtitleStyleEditorPreset(delta)
    }
    impl.onReset = {
        showSettingsConfirmationDialog(
            title = getString(R.string.sub_editor_reset),
            message = getString(R.string.sub_editor_reset_confirm),
            confirmText = getString(R.string.sub_editor_reset),
        ) {
            resetSubtitleEditorStyle()
            impl.refresh()
        }
    }

    dialog = with(AlertDialog.Builder(this)) {
        val inflater = LayoutInflater.from(context)
        setView(impl.buildView(inflater))
        setOnDismissListener { handleSubtitleStyleDismiss(dialog, restore) }
        create()
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.78f,
            maxWidthDp = 860f,
            heightFraction = 0.78f,
            maxHeightDp = 520f,
        )
    )
    bindSubtitlePreviewWindow(dialog, impl)
}

private fun MPVActivity.bindSubtitleStyleNavigation(
    impl: SubtitleStyleDialog,
    dismiss: () -> Unit,
) {
    fun navigate(action: () -> Unit) {
        overlayChrome.subtitleStyleNavigationPending = true
        dismiss()
        action()
    }
    impl.onAddFont = { navigate(::pickAndImportSubtitleFont) }
    impl.onRemoveFont = { navigate(::showRemoveSubtitleFontDialog) }
    impl.onSavePreset = { navigate(::openSavePresetPrompt) }
    impl.onApplyPreset = { navigate(::showApplyPresetDialog) }
    impl.onEditPreset = { navigate(::showEditPresetDialog) }
    impl.onDeletePreset = { navigate(::showDeletePresetDialog) }
}

private fun MPVActivity.handleSubtitleStyleDismiss(
    dialog: AlertDialog,
    restore: StateRestoreCallback,
) {
    dialogCache.subtitleStyleDialog?.onPreviewHeightChanged = null
    restore()
    if (!overlayChrome.subtitleStyleNavigationPending) {
        val returnAction = overlayChrome.subtitleStyleReturnAction
        overlayChrome.subtitleStyleReturnAction = null
        returnAction?.invoke()
        reopenDrawerIfNoParentDialog(dialog)
    }
}

private fun MPVActivity.pickAndImportSubtitleFont() {
    openFilePickerFor(R.string.sub_style_add_font) { result, data ->
        val family = importSubtitleFont(result, data)
        if (!family.isNullOrEmpty()) {
            subtitleState.subStyleFontFamily = family
            if (subtitleState.customSubStyleEnabled)
                applyCustomSubtitleStyle()
            writeSubtitleStyleSettings()
            showToast(getString(R.string.sub_style_font_added), family)
        }
        openSubtitleStyleDialog()
    }
}

private fun MPVActivity.showRemoveSubtitleFontDialog() {
    val families = removableFontFamilies()
    if (families.isEmpty()) {
        showToast(
            getString(R.string.sub_style_remove_font),
            getString(R.string.sub_style_no_user_fonts),
        )
        openSubtitleStyleDialog()
        return
    }
    val restore = keepPlaybackForDialog()
    val activeFamily = subtitleState.subStyleFontFamily
    val picker = OptionPickerDialog(
        eyebrowRes = R.string.drawer_section_subtitles,
        titleRes = R.string.sub_style_remove_font,
        items = families.map { family ->
            val isActive = family.equals(activeFamily, ignoreCase = true)
            OptionPickerDialog.Item(
                id = family,
                title = family,
                detail = getString(
                    if (isActive) R.string.sub_style_font_remove_active_detail
                    else R.string.sub_style_font_remove_detail,
                ),
                selected = isActive,
            )
        },
    )
    lateinit var dialog: AlertDialog
    picker.onItemPicked = { item ->
        removeSubtitleFontFamily(item.id)
        showToast(getString(R.string.sub_style_font_removed), item.id)
        dialog.dismiss()
    }
    picker.onCancelClick = { dialog.dismiss() }
    dialog = optionPickerDialog(picker, restore) { openSubtitleStyleDialog() }
    showOptionPickerDialog(dialog)
}

internal fun MPVActivity.subtitleStyleState(): SubtitleStyleDialog.State = with(subtitleState) {
    val on = customSubStyleEnabled
    val overrideRows = assOverrideRowStates(on)
    val bgOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[subStyleBgOpacityIndex]
    val bgOn = bgOpacity > 0
    // Outline/edge and background box are mutually exclusive rendering modes.
    val edgeApplies = on && !bgOn
    val shadowApplies = edgeApplies && subStyleEdge == SubtitleEdgeStyle.DROP_SHADOW

    SubtitleStyleDialog.State(
        title = editingSubtitleStylePreset?.name?.let {
            getString(R.string.sub_style_preset_editing, it)
        } ?: getString(R.string.sub_editor_title),
        masterOn = on,
        imageSubtitleGrayOn = subStyleGrayImageSubs,
        textColor = colorRow(subStyleTextColorIndex, on),
        textOpacity = SubtitleStyleDialog.Row(
            percentLabel(SUBTITLE_OPACITY_PERCENT_STEPS[subStyleTextOpacityIndex]),
            enabled = on,
        ),
        edge = SubtitleStyleDialog.Row(edgeLabel(subStyleEdge), enabled = edgeApplies),
        outlineColor = colorRow(subStyleBorderColorIndex, edgeApplies && subStyleEdge != SubtitleEdgeStyle.NONE),
        outlineSize = SubtitleStyleDialog.Row(
            "%.0f".format(SUBTITLE_BORDER_SIZE_STEPS[subStyleBorderSizeIndex]),
            enabled = edgeApplies && subStyleEdge != SubtitleEdgeStyle.NONE,
        ),
        blur = SubtitleStyleDialog.Row(
            if (subStyleBlurIndex == 0) getString(R.string.status_off)
            else "%.1f".format(SUBTITLE_BLUR_STEPS[subStyleBlurIndex]),
            enabled = on,
        ),
        shadowSize = SubtitleStyleDialog.Row(
            "%.0f".format(SUBTITLE_SHADOW_SIZE_STEPS[subStyleShadowSizeIndex]),
            enabled = shadowApplies,
        ),
        shadowColor = colorRow(subStyleShadowColorIndex, shadowApplies),
        bgOpacity = SubtitleStyleDialog.Row(
            if (bgOn) percentLabel(bgOpacity) else getString(R.string.status_off),
            enabled = on,
        ),
        bgColor = colorRow(subStyleBgColorIndex, on && bgOn),
        font = SubtitleStyleDialog.Row(subtitleFontLabel(subStyleFontFamily), enabled = on),
        spacing = SubtitleStyleDialog.Row(
            if (subStyleSpacingIndex == 0) getString(R.string.status_off)
            else "%.0f".format(SUBTITLE_SPACING_STEPS[subStyleSpacingIndex]),
            enabled = on,
        ),
        justify = SubtitleStyleDialog.Row(justifyLabel(subStyleJustify), enabled = on),
        boldOn = subStyleBold,
        italicOn = subStyleItalic,
        overrideOn = subStyleOverrideAss,
        overrideEnabled = overrideRows.overrideEnabled,
        selectiveOn = subStyleSelectiveAss,
        selectiveEnabled = overrideRows.selectiveEnabled,
        forceAllOn = subStyleForceAllAss,
        forceAllEnabled = overrideRows.forceAllEnabled,
        preview = subtitleStylePreviewSpec(),
        presetName = currentSubtitleStylePresetName(),
        extraRows = subtitleExtraRows(on, edgeApplies, shadowApplies),
    )
}

private data class AssOverrideRowStates(
    val overrideEnabled: Boolean,
    val selectiveEnabled: Boolean,
    val forceAllEnabled: Boolean,
)

// The three ASS-override rows are mutually exclusive: a row is clickable only when it is the
// active mode (so it can be toggled off) or no other mode is active.
private fun MPVActivity.assOverrideRowStates(masterOn: Boolean): AssOverrideRowStates {
    val o = subtitleState.subStyleOverrideAss
    val s = subtitleState.subStyleSelectiveAss
    val f = subtitleState.subStyleForceAllAss
    return AssOverrideRowStates(
        overrideEnabled = masterOn && (o || !(s || f)),
        selectiveEnabled = masterOn && (s || !(o || f)),
        forceAllEnabled = masterOn && (f || !(o || s)),
    )
}

private fun MPVActivity.colorRow(index: Int, enabled: Boolean): SubtitleStyleDialog.Row {
    val option = SUBTITLE_COLOR_OPTIONS[index]
    return SubtitleStyleDialog.Row(option.label, enabled = enabled, chipRgb = option.rgb)
}

private fun percentLabel(percent: Int): String = "$percent%"

private fun MPVActivity.edgeLabel(edge: SubtitleEdgeStyle): String = getString(
    when (edge) {
        SubtitleEdgeStyle.OUTLINE -> R.string.sub_style_edge_outline
        SubtitleEdgeStyle.DROP_SHADOW -> R.string.sub_style_edge_shadow
        SubtitleEdgeStyle.NONE -> R.string.sub_style_edge_none
    }
)

private fun MPVActivity.justifyLabel(justify: SubtitleJustify): String = getString(
    when (justify) {
        SubtitleJustify.AUTO -> R.string.sub_style_justify_auto
        SubtitleJustify.LEFT -> R.string.sub_style_justify_left
        SubtitleJustify.CENTER -> R.string.sub_style_justify_center
        SubtitleJustify.RIGHT -> R.string.sub_style_justify_right
    }
)
