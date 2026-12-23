package app.mpvnova.player

internal fun MPVActivity.getNightModeLabel(): String {
    val labels = activeNightModePresetLabelIds(audioFilters.betaAudioFilters)
    val idx = audioFilters.nightModeLevel.coerceIn(0, labels.lastIndex)
    return getString(labels[idx])
}

internal fun MPVActivity.currentVoiceBoostState(): MediaPickerDialog.ValueState {
    val maxLevel = voiceBoostPresets.lastIndex
    return MediaPickerDialog.ValueState(
        label = getVoiceBoostLabel(),
        active = isVoiceBoostOn(),
        canDecrease = audioFilters.voiceBoostLevel > 0,
        canIncrease = audioFilters.voiceBoostLevel < maxLevel,
    )
}

internal fun MPVActivity.currentVolumeBoostState(): MediaPickerDialog.ValueState {
    val currentIndex = volumeBoostStepsDb.indexOf(audioFilters.volumeBoostDb).takeIf { it >= 0 } ?: 0
    val maxIndex = volumeBoostStepsDb.lastIndex
    return MediaPickerDialog.ValueState(
        label = getVolumeBoostLabel(),
        active = isVolumeBoostOn(),
        canDecrease = currentIndex > 0,
        canIncrease = currentIndex < maxIndex,
    )
}

internal fun MPVActivity.currentDownmixState(): MediaPickerDialog.ValueState {
    val maxLevel = downmixPresetLabelIds.lastIndex
    val channels = if (isDownmixOn()) currentAudioChannelCount() else null
    return MediaPickerDialog.ValueState(
        label = getDownmixLabel(channels),
        active = channels != null && channels >= MIN_SURROUND_CHANNELS,
        canDecrease = audioFilters.downmixLevel > 0,
        canIncrease = audioFilters.downmixLevel < maxLevel,
    )
}

internal fun MPVActivity.currentNightModeState(): MediaPickerDialog.ValueState {
    val maxLevel = activeNightModePresetLabelIds(audioFilters.betaAudioFilters).lastIndex
    return MediaPickerDialog.ValueState(
        label = getNightModeLabel(),
        active = isNightModeOn(),
        enabled = true,
        canDecrease = audioFilters.nightModeLevel > 0,
        canIncrease = audioFilters.nightModeLevel < maxLevel,
    )
}

internal fun MPVActivity.currentFilterStates(): MediaPickerDialog.FilterStates {
    return MediaPickerDialog.FilterStates(
        voiceBoost = currentVoiceBoostState(),
        volumeBoost = currentVolumeBoostState(),
        nightMode = currentNightModeState(),
        downmix = currentDownmixState(),
    )
}
