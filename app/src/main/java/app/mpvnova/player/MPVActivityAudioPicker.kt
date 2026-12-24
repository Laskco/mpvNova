package app.mpvnova.player

internal fun MPVActivity.configureAudioPickerCallbacks(
    impl: MediaPickerDialog,
    tracks: List<MPVView.Track>,
    dismiss: () -> Unit,
) {
    impl.onItemClick = { idx ->
        val trackId = tracks[idx].mpvId
        selectTrackForFile("audio", trackId)
        saveUserTrackPick("audio", trackId)
        dismiss()
        trackSwitchNotification { TrackData(trackId, "audio") }
    }
    impl.onVoiceBoostAdjust = { delta -> adjustVoiceBoost(delta) }
    impl.onVolumeBoostAdjust = { delta -> adjustVolumeBoost(delta) }
    impl.onNightModeAdjust = { delta -> adjustNightMode(delta) }
    impl.onDownmixAdjust = { delta -> adjustDownmix(delta) }
    impl.onFilterStatesRefresh = { currentFilterStates() }
    impl.onPersistClick = {
        audioFilters.persistAudioFilters = !audioFilters.persistAudioFilters
        writeSettings()
        showToast(
            getString(R.string.pref_persist_filters_title),
            getString(if (audioFilters.persistAudioFilters) R.string.status_on else R.string.status_off)
        )
    }
    impl.onAlternativeAudioFiltersClick = { toggleAlternativeAudioFilters() }
}

internal fun MPVActivity.audioPickerOptions(
    items: List<MediaPickerDialog.Item>,
    autoFocusInitialSelection: Boolean = true,
): MediaPickerDialog.Options {
    val filterStates = currentFilterStates()
    return MediaPickerDialog.Options(
        title = getString(R.string.dialog_title_audio),
        items = items,
        showDelay = true,
        delayText = formatAudioDelayMs(currentAudioDelayMs()),
        showFilters = true,
        initialVoiceBoostState = filterStates.voiceBoost,
        initialVolumeBoostState = filterStates.volumeBoost,
        initialNightModeState = filterStates.nightMode,
        initialDownmixState = filterStates.downmix,
        persistFiltersOn = audioFilters.persistAudioFilters,
        alternativeAudioFiltersOn = audioFilters.alternativeAudioFilters,
        autoFocusInitialSelection = autoFocusInitialSelection,
    )
}
