package app.mpvnova.player

import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.addTextChangedListener
import androidx.preference.PreferenceManager.getDefaultSharedPreferences
import app.mpvnova.player.databinding.DialogSubStyleSavePresetBinding

private const val SUB_STYLE_PRESET_NAME_MAX_CHARS = 12

internal fun MPVActivity.openSavePresetPrompt() {
    val restore = keepPlaybackForDialog()
    val view = DialogSubStyleSavePresetBinding.inflate(LayoutInflater.from(this))
    val editing = subtitleState.editingSubtitleStylePreset
    view.presetDialogTitle.setText(
        if (editing != null) R.string.sub_style_edit_preset_title else R.string.sub_style_save_preset_title
    )
    view.presetNameInput.setText(editing?.name.orEmpty())
    view.presetNameInput.setSelection(view.presetNameInput.text?.length ?: 0)
    fun syncNameCount() {
        val length = view.presetNameInput.text?.length ?: 0
        view.presetNameCount.text = getString(
            R.string.sub_style_preset_name_count,
            length.coerceAtMost(SUB_STYLE_PRESET_NAME_MAX_CHARS),
            SUB_STYLE_PRESET_NAME_MAX_CHARS,
        )
    }
    view.presetNameInput.addTextChangedListener(afterTextChanged = { syncNameCount() })
    syncNameCount()
    val layoutController = SubtitlePresetLayoutController(this, view, editing)
    val selection = PresetOverrideSelection(
        overrideAss = editing?.overrideAss ?: subtitleState.subStyleOverrideAss,
        selectiveAss = editing?.selectiveAss ?: subtitleState.subStyleSelectiveAss,
        forceAll = editing?.forceAll ?: subtitleState.subStyleForceAllAss,
    )
    var accepted = false

    layoutController.bind()
    bindPresetOverrideRows(view, selection)

    val dialog = with(AlertDialog.Builder(this)) {
        setView(view.root)
        setOnDismissListener {
            if (!accepted) layoutController.restore()
            restore()
            openSubtitleStyleDialog()
        }
        create()
    }
    view.presetCancelBtn.setOnClickListener { dialog.dismiss() }
    view.presetSaveBtn.setOnClickListener {
        val name = view.presetNameInput.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            view.presetNameInput.error = getString(R.string.sub_style_preset_name_required)
        } else {
            val toastTitle = getString(
                if (editing != null) R.string.sub_style_preset_updated else R.string.sub_style_preset_saved
            )
            accepted = true
            layoutController.accept()
            saveSubtitleStylePreset(
                name = name,
                originalName = editing?.name,
                includeLayout = layoutController.includeLayout,
                overrideAss = selection.overrideAss,
                selectiveAss = selection.selectiveAss,
                forceAll = selection.forceAll,
                scaleLevel = layoutController.scaleLevel,
                posPct = layoutController.posPct,
            )
            subtitleState.editingSubtitleStylePreset = null
            showToast(toastTitle, name)
            dialog.dismiss()
        }
    }
    showWidePlayerDialog(dialog, SAVE_PRESET_DIALOG_LAYOUT)
}

private fun MPVActivity.saveSubtitleStylePreset(
    name: String,
    originalName: String?,
    includeLayout: Boolean,
    overrideAss: Boolean,
    selectiveAss: Boolean,
    forceAll: Boolean,
    scaleLevel: Int,
    posPct: Int,
) {
    val prefs = getDefaultSharedPreferences(applicationContext)
    val preset = captureSubtitleStylePreset(
        name, includeLayout, overrideAss, selectiveAss, forceAll, scaleLevel, posPct,
    )
    val updated = loadSubtitleStylePresets(prefs).filterNot {
        it.name.equals(name, ignoreCase = true) ||
            originalName?.let { oldName -> it.name.equals(oldName, ignoreCase = true) } == true
    } + preset
    saveSubtitleStylePresets(prefs, updated)
    subtitleState.subStylePresetIndex =
        updated.indexOfFirst { it.name.equals(name, ignoreCase = true) }.coerceAtLeast(0)
}

internal fun MPVActivity.currentSubtitleStylePresetName(
    presets: List<SubtitleStylePreset> = loadSubtitleStylePresets(getDefaultSharedPreferences(applicationContext)),
): String {
    if (!subtitleState.customSubStyleEnabled) return getString(R.string.sub_style_preset_none)
    val matchedSaved = matchedSavedSubtitlePreset(presets)
    if (matchedSaved != null) return matchedSaved.name
    val matchedBuiltIn = matchedBuiltInSubtitlePreset()
    if (matchedBuiltIn != null) return getString(matchedBuiltIn.labelRes)
    return getString(R.string.sub_style_preset_custom)
}

internal fun MPVActivity.subtitleStylePresetsSnapshot(): SubtitleStylePresetsGrid.Snapshot {
    val saved = loadSubtitleStylePresets(getDefaultSharedPreferences(applicationContext))
    val activeSaved = if (subtitleState.customSubStyleEnabled) matchedSavedSubtitlePreset(saved)?.name else null
    val activeBuiltIn = if (subtitleState.customSubStyleEnabled && activeSaved == null) {
        matchedBuiltInSubtitlePreset()
    } else {
        null
    }
    return SubtitleStylePresetsGrid.Snapshot(
        saved = saved.mapIndexed { index, preset ->
            SubtitleStylePresetsGrid.SavedEntry(
                index = index,
                name = preset.name,
                detail = subtitlePresetDetail(preset),
            )
        },
        activeBuiltIn = activeBuiltIn,
        activeSavedName = activeSaved,
    )
}

internal fun MPVActivity.applyBuiltInSubtitleStylePreset(preset: SubtitleStyleBuiltInPreset) {
    val resolved = resolveSubtitleBuiltInPreset(preset)
    subtitleState.editingSubtitleStylePreset = null
    applySubtitleStylePreset(resolved)
    showToast(getString(R.string.sub_style_preset_applied), resolved.name)
}

internal fun MPVActivity.applySavedSubtitleStylePresetAt(index: Int) {
    val presets = loadSubtitleStylePresets(getDefaultSharedPreferences(applicationContext))
    val preset = presets.getOrNull(index) ?: return
    subtitleState.editingSubtitleStylePreset = null
    subtitleState.subStylePresetIndex = index
    applySubtitleStylePreset(preset)
    showToast(getString(R.string.sub_style_preset_applied), preset.name)
}

internal fun MPVActivity.cycleSubtitleStyleEditorPreset(delta: Int): String {
    val saved = loadSubtitleStylePresets(getDefaultSharedPreferences(applicationContext))
    val builtIns = SubtitleStyleBuiltInPreset.entries.map { resolveSubtitleBuiltInPreset(it) }
    val allPresets = builtIns + saved
    val cycleSize = allPresets.size + 1
    val currentCycleIndex = if (!subtitleState.customSubStyleEnabled) {
        0
    } else {
        val savedIdx = matchedSavedSubtitlePreset(saved)?.let { match ->
            saved.indexOfFirst { it.name == match.name }.takeIf { it >= 0 }
        }
        val builtInIdx = if (savedIdx == null) {
            matchedBuiltInSubtitlePreset()?.ordinal
        } else {
            null
        }
        when {
            savedIdx != null -> builtIns.size + savedIdx + 1
            builtInIdx != null -> builtInIdx + 1
            else -> 0
        }
    }
    val nextCycleIndex = wrapPresetCycleIndex(currentCycleIndex, delta, cycleSize)
    return if (nextCycleIndex == 0) {
        disableCustomSubtitleStyleForCycle()
    } else {
        val target = allPresets[nextCycleIndex - 1]
        if (nextCycleIndex - 1 >= builtIns.size) {
            subtitleState.subStylePresetIndex = nextCycleIndex - 1 - builtIns.size
        }
        applySubtitleStylePreset(target)
        target.name
    }
}

private fun MPVActivity.matchedSavedSubtitlePreset(presets: List<SubtitleStylePreset>): SubtitleStylePreset? {
    val current = presets.getOrNull(subtitleState.subStylePresetIndex)
    if (current != null && matchesSubtitleStylePreset(current)) return current
    return presets.firstOrNull { matchesSubtitleStylePreset(it) }
}

private fun MPVActivity.matchedBuiltInSubtitlePreset(): SubtitleStyleBuiltInPreset? =
    SubtitleStyleBuiltInPreset.entries.firstOrNull { preset ->
        matchesSubtitleStylePreset(resolveSubtitleBuiltInPreset(preset))
    }

private fun MPVActivity.disableCustomSubtitleStyleForCycle(): String {
    val state = subtitleState
    val grayImageSubsChanged = state.subStyleGrayImageSubs
    state.customSubStyleEnabled = false
    state.subStyleGrayImageSubs = false
    applyCustomSubtitleStyle()
    if (grayImageSubsChanged) rebuildSelectedSubtitleTracks()
    state.subScaleLevel = DEFAULT_SUB_SCALE_INDEX
    state.subPosLevel = DEFAULT_SUB_POSITION_INDEX
    applySubScaleProperty()
    applySubPosProperty()
    writeSettings()
    writeSubtitleStyleSettings()
    return getString(R.string.sub_style_preset_none)
}

// Cycle to the next/prev saved preset, apply it live, and return its name for the UI.
internal fun MPVActivity.cycleSubtitleStylePreset(delta: Int): String {
    val presets = loadSubtitleStylePresets(getDefaultSharedPreferences(applicationContext))
    val selectedName = if (presets.isEmpty()) {
        getString(R.string.sub_style_preset_none)
    } else {
        val state = subtitleState
        val presetCycleSize = presets.size + 1
        val currentCycleIndex = if (state.customSubStyleEnabled) {
            state.subStylePresetIndex.coerceIn(0, presets.lastIndex) + 1
        } else {
            0
        }
        val nextCycleIndex = wrapPresetCycleIndex(currentCycleIndex, delta, presetCycleSize)
        if (nextCycleIndex == 0) {
            disableCustomSubtitleStyleForCycle()
        } else {
            state.subStylePresetIndex = nextCycleIndex - 1
            applySubtitleStylePreset(presets[state.subStylePresetIndex])
            presets[state.subStylePresetIndex].name
        }
    }
    return selectedName
}

internal fun MPVActivity.showEditPresetDialog() {
    val prefs = getDefaultSharedPreferences(applicationContext)
    val presets = loadSubtitleStylePresets(prefs)
    if (presets.isEmpty()) {
        showToast(
            getString(R.string.sub_style_edit_preset),
            getString(R.string.sub_style_no_saved_presets),
        )
        openSubtitleStyleDialog()
        return
    }
    val restore = keepPlaybackForDialog()
    val activeName = subtitleState.editingSubtitleStylePreset?.name
        ?: presets.getOrNull(subtitleState.subStylePresetIndex)?.name
    val picker = OptionPickerDialog(
        eyebrowRes = R.string.drawer_section_subtitles,
        titleRes = R.string.sub_style_edit_preset,
        items = presets.mapIndexed { index, preset ->
            OptionPickerDialog.Item(
                id = index.toString(),
                title = preset.name,
                detail = subtitlePresetDetail(preset),
                selected = preset.name == activeName,
            )
        },
    )
    lateinit var dialog: AlertDialog
    picker.onItemPicked = { item ->
        val which = item.id.toIntOrNull()
        val preset = which?.let(presets::getOrNull)
        if (which != null && preset != null) {
            subtitleState.editingSubtitleStylePreset = preset
            subtitleState.subStylePresetIndex = which
            applySubtitleStylePreset(preset)
            showToast(getString(R.string.sub_style_edit_preset), preset.name)
        }
        dialog.dismiss()
    }
    picker.onCancelClick = { dialog.dismiss() }
    dialog = optionPickerDialog(picker, restore) { openSubtitleStyleDialog() }
    showOptionPickerDialog(dialog)
}

internal fun MPVActivity.showApplyPresetDialog() {
    val prefs = getDefaultSharedPreferences(applicationContext)
    val savedPresets = loadSubtitleStylePresets(prefs)
    val builtInPresets = SubtitleStyleBuiltInPreset.entries
    val restore = keepPlaybackForDialog()
    val activeSaved = if (subtitleState.customSubStyleEnabled) matchedSavedSubtitlePreset(savedPresets)?.name else null
    val activeBuiltIn = if (subtitleState.customSubStyleEnabled && activeSaved == null) {
        matchedBuiltInSubtitlePreset()
    } else {
        null
    }
    val items = savedPresets.mapIndexed { index, preset ->
        OptionPickerDialog.Item(
            id = "saved:$index",
            title = preset.name,
            detail = subtitlePresetDetail(preset),
            selected = activeSaved != null && preset.name.equals(activeSaved, ignoreCase = true),
        )
    } + builtInPresets.map { preset ->
        OptionPickerDialog.Item(
            id = "builtin:${preset.name}",
            title = getString(preset.labelRes),
            detail = getString(preset.summaryRes),
            selected = activeSaved == null && activeBuiltIn == preset,
        )
    }
    val picker = OptionPickerDialog(
        eyebrowRes = R.string.drawer_section_subtitles,
        titleRes = R.string.sub_style_apply_preset,
        items = items,
    )
    lateinit var dialog: AlertDialog
    picker.onItemPicked = { item ->
        when {
            item.id.startsWith("saved:") -> {
                item.id.removePrefix("saved:").toIntOrNull()?.let { applySavedSubtitleStylePresetAt(it) }
            }
            item.id.startsWith("builtin:") -> {
                val preset = runCatching {
                    SubtitleStyleBuiltInPreset.valueOf(item.id.removePrefix("builtin:"))
                }.getOrNull()
                if (preset != null) applyBuiltInSubtitleStylePreset(preset)
            }
        }
        dialog.dismiss()
    }
    picker.onCancelClick = { dialog.dismiss() }
    dialog = optionPickerDialog(picker, restore) { openSubtitleStyleDialog() }
    showOptionPickerDialog(dialog)
}

internal fun MPVActivity.showDeletePresetDialog() {
    val prefs = getDefaultSharedPreferences(applicationContext)
    val presets = loadSubtitleStylePresets(prefs)
    if (presets.isEmpty()) {
        showToast(
            getString(R.string.sub_style_delete_preset),
            getString(R.string.sub_style_no_saved_presets),
        )
        openSubtitleStyleDialog()
        return
    }
    val restore = keepPlaybackForDialog()
    val picker = OptionPickerDialog(
        eyebrowRes = R.string.drawer_section_subtitles,
        titleRes = R.string.sub_style_delete_preset,
        items = presets.mapIndexed { index, preset ->
            OptionPickerDialog.Item(
                id = index.toString(),
                title = preset.name,
                detail = subtitlePresetDetail(preset),
                selected = false,
            )
        },
    )
    lateinit var dialog: AlertDialog
    picker.onItemPicked = { item ->
        val target = item.id.toIntOrNull()?.let(presets::getOrNull)
        if (target != null) {
            saveSubtitleStylePresets(prefs, presets.filterNot { it.name == target.name })
            if (subtitleState.editingSubtitleStylePreset?.name == target.name) {
                subtitleState.editingSubtitleStylePreset = null
            }
            val maxIndex = (presets.size - 2).coerceAtLeast(0)
            subtitleState.subStylePresetIndex = subtitleState.subStylePresetIndex.coerceAtMost(maxIndex)
            showToast(getString(R.string.sub_style_preset_removed), target.name)
        }
        dialog.dismiss()
    }
    picker.onCancelClick = { dialog.dismiss() }
    dialog = optionPickerDialog(picker, restore) { openSubtitleStyleDialog() }
    showOptionPickerDialog(dialog)
}

private fun MPVActivity.subtitlePresetDetail(preset: SubtitleStylePreset): String {
    val color = SUBTITLE_COLOR_OPTIONS[subtitleColorOptionIndex(preset.textColorId)].label
    val font = subtitleFontLabel(preset.fontFamily)
    val finish = if (preset.bgOpacity > 0) {
        getString(R.string.sub_style_preset_detail_box, preset.bgOpacity)
    } else {
        when (runCatching { SubtitleEdgeStyle.valueOf(preset.edge) }.getOrDefault(DEFAULT_SUBTITLE_EDGE_STYLE)) {
            SubtitleEdgeStyle.OUTLINE -> getString(R.string.sub_style_edge_outline)
            SubtitleEdgeStyle.DROP_SHADOW -> getString(R.string.sub_style_edge_shadow)
            SubtitleEdgeStyle.NONE -> getString(R.string.sub_style_edge_none)
        }
    }
    return "$color · $finish · $font"
}

private fun wrapPresetCycleIndex(current: Int, delta: Int, size: Int): Int =
    ((current + delta) % size + size) % size

private fun MPVActivity.captureSubtitleStylePreset(
    name: String,
    includeLayout: Boolean,
    overrideAss: Boolean,
    selectiveAss: Boolean,
    forceAll: Boolean,
    scaleLevel: Int,
    posPct: Int,
) = with(subtitleState) {
    SubtitleStylePreset(
        name = name,
        textColorId = SUBTITLE_COLOR_OPTIONS[subStyleTextColorIndex].id,
        textOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[subStyleTextOpacityIndex],
        borderColorId = SUBTITLE_COLOR_OPTIONS[subStyleBorderColorIndex].id,
        borderSizeIndex = subStyleBorderSizeIndex,
        blurIndex = subStyleBlurIndex,
        shadowSizeIndex = subStyleShadowSizeIndex,
        shadowColorId = SUBTITLE_COLOR_OPTIONS[subStyleShadowColorIndex].id,
        bgColorId = SUBTITLE_COLOR_OPTIONS[subStyleBgColorIndex].id,
        bgOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[subStyleBgOpacityIndex],
        edge = subStyleEdge.name,
        fontFamily = subStyleFontFamily,
        bold = subStyleBold,
        italic = subStyleItalic,
        spacingIndex = subStyleSpacingIndex,
        justify = subStyleJustify.name,
        overrideAss = overrideAss,
        selectiveAss = selectiveAss,
        forceAll = forceAll,
        grayImageSubs = subStyleGrayImageSubs,
        includeLayout = includeLayout,
        scaleLevel = scaleLevel.coerceIn(0, SUB_SCALE_STEPS.lastIndex),
        posPct = posPct.coerceIn(SUB_POSITION_MIN_PERCENT, SUB_POSITION_MAX_PERCENT),
        extras = subStyleExtras.normalized(),
    )
}

private fun MPVActivity.applySubtitleStylePreset(p: SubtitleStylePreset) {
    val grayImageSubsChanged = subtitleState.applyPreset(p)
    applyCustomSubtitleStyle()
    if (grayImageSubsChanged)
        rebuildSelectedSubtitleTracks()
    if (p.includeLayout) {
        applySubScaleProperty()
        applySubPosProperty()
    }
    writeSubtitleStyleSettings()
}
