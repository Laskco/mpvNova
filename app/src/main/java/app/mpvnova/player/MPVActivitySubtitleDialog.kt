package app.mpvnova.player

import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager.getDefaultSharedPreferences
import kotlin.math.roundToLong

internal fun MPVActivity.configureSubPickerCallbacks(
    impl: MediaPickerDialog,
    dismissDialog: () -> Unit
) {
    impl.onItemClick = { index -> handleSubPickerItemClick(impl, index, dismissDialog) }
    impl.onSubPresetAdjust = { delta ->
        val presetName = cycleSubtitleStylePreset(delta)
        MediaPickerDialog.SubPresetState(
            presetName = presetName,
            subStyleStateText = subtitleStyleToggleText(),
        )
    }
    impl.onSubScaleAdjust = { delta -> adjustSubScale(delta) }
    impl.onSubPosAdjust = { delta -> adjustSubPos(delta) }
    impl.onSecondaryPosAdjust = { delta -> adjustSecondaryPos(delta) }
    impl.onSubWidthAdjust = { delta -> adjustSubWidth(delta) }
    impl.onSecondarySubAdjust = { delta -> handleSecondarySubAdjust(impl, delta) }
    impl.onSecondarySubSwap = {
        swapPrimaryAndSecondarySub()
        impl.updateItems(buildSubItems())
    }
    impl.onSubFilterStatesRefresh = { currentSubFilterStates() }
    impl.onPersistSubClick = { togglePersistSubFilters() }
}

private fun MPVActivity.handleSubPickerItemClick(
    impl: MediaPickerDialog,
    index: Int,
    dismissDialog: () -> Unit
) {
    val trackId = impl.items[index].tag as Int
    selectTrackForFile("sub", trackId)
    saveUserTrackPick("sub", trackId)
    dismissDialog()
    trackSwitchNotification { TrackData(trackId, "sub") }
}

private fun MPVActivity.handleSecondarySubAdjust(
    impl: MediaPickerDialog,
    delta: Int
): MediaPickerDialog.ValueState {
    val state = adjustSecondarySub(delta)
    impl.updateItems(buildSubItems())
    return state
}

private fun MPVActivity.togglePersistSubFilters() {
    subtitleState.persistSubFilters = !subtitleState.persistSubFilters
    if (subtitleState.persistSubFilters) {
        saveUserTrackPick("sub", player.sid)
    }
    writeSettings()
    showToast(
        getString(R.string.pref_persist_sub_filters_title),
        getString(if (subtitleState.persistSubFilters) R.string.status_on else R.string.status_off)
    )
}

internal fun MPVActivity.createSubPickerDialog(
    impl: MediaPickerDialog,
    restore: StateRestoreCallback,
    autoFocusInitialSelection: Boolean = true,
): AlertDialog {
    val delayValue = currentSubtitleDelayText()
    return with(AlertDialog.Builder(this)) {
        val inflater = LayoutInflater.from(context)
        setView(impl.buildView(inflater, subPickerOptions(delayValue, autoFocusInitialSelection)))
        setOnDismissListener {
            restore()
            if (!overlayChrome.trackPanelChildTransition) reopenDrawerIfPending()
        }
        create()
    }
}

private fun MPVActivity.subPickerOptions(
    delayValue: String,
    autoFocusInitialSelection: Boolean,
): MediaPickerDialog.Options {
    val presets = loadSubtitleStylePresets(getDefaultSharedPreferences(applicationContext))
    return MediaPickerDialog.Options(
        title = getString(R.string.dialog_title_subs),
        items = buildSubItems(),
        showDelay = true,
        delayText = delayValue,
        showSubFilters = true,
        initialSubScaleState = currentSubScaleState(),
        initialSubPosState = currentSubPosState(),
        initialSecondaryPosState = currentSecondaryPosState(),
        initialSubWidthState = currentSubWidthState(),
        initialSecondarySubState = currentSecondarySubState(),
        persistSubFiltersOn = subtitleState.persistSubFilters,
        subStyleStateText = subtitleStyleToggleText(),
        showSubPresetCycler = presets.isNotEmpty(),
        initialSubPresetName = currentSubtitleStylePresetName(presets),
        showOnlineSubtitleSearch = OpenSubtitlesSettings.isAvailable(this),
        showOnlineSubtitleDownloads = openSubtitles.hasDownloads,
        autoFocusInitialSelection = autoFocusInitialSelection,
    )
}

internal fun MPVActivity.currentSubtitleDelayText(): String {
    val delayMs = ((player.subDelay ?: 0.0) * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong()
    return formatAudioDelayMs(delayMs)
}

internal fun MPVActivity.refreshSubPickerAfterTrackChange(tracksChanged: Boolean = false) {
    if (tracksChanged) finishOpenSubtitlesRemovals()
    val picker = dialogCache.subtitlePickerDialog?.takeIf { it.isAttached } ?: return
    picker.downloadedSubtitlesVisible = openSubtitles.hasDownloads
    picker.updateItems(buildSubItems())
    val downloaded = openSubtitles.pendingFocus ?: return
    if (mpvGetPropertyString("current-tracks/sub/external-filename") == downloaded.absolutePath &&
        picker.items.any { it.tag == player.sid && it.selected }) {
        openSubtitles.pendingFocus = null
        picker.focusInitialSelection()
    }
}

private fun MPVActivity.subtitleStyleToggleText(): String = getString(
    when {
        subtitleState.subStylePreservingCompanionTrack -> R.string.sub_style_original_auto
        subtitleState.customSubStyleEnabled -> R.string.status_on
        else -> R.string.status_off
    }
)
