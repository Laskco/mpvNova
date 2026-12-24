package app.mpvnova.player

internal fun MPVActivity.getNightModeLabel(): String {
    val labels = activeNightModePresetLabelIds(audioFilters.alternativeAudioFilters)
    val idx = audioFilters.nightModeLevel.coerceIn(0, labels.lastIndex)
    return getString(labels[idx])
}

internal fun MPVActivity.currentVoiceBoostState(): MediaPickerDialog.ValueState {
    val maxLevel = activeVoiceBoostPresetLabelIds(audioFilters.alternativeAudioFilters).lastIndex
    return MediaPickerDialog.ValueState(
        label = getVoiceBoostLabel(),
        active = isVoiceBoostOn(),
        canDecrease = audioFilters.voiceBoostLevel > 0,
        canIncrease = audioFilters.voiceBoostLevel < maxLevel,
    )
}

internal fun MPVActivity.currentVolumeBoostState(): MediaPickerDialog.ValueState {
    val steps = activeVolumeBoostStepsDb(audioFilters.alternativeAudioFilters)
    val currentIndex = steps.indexOf(audioFilters.volumeBoostDb).takeIf { it >= 0 } ?: 0
    val maxIndex = steps.lastIndex
    return MediaPickerDialog.ValueState(
        label = getVolumeBoostLabel(),
        active = isVolumeBoostOn(),
        canDecrease = currentIndex > 0,
        canIncrease = currentIndex < maxIndex,
    )
}

internal fun MPVActivity.currentDownmixState(): MediaPickerDialog.ValueState {
    val maxLevel = activeDownmixPresetLabelIds(audioFilters.alternativeAudioFilters).lastIndex
    val channels = if (isDownmixOn()) currentAudioChannelCount() else null
    return MediaPickerDialog.ValueState(
        label = getDownmixLabel(channels),
        active = channels != null && channels >= MIN_SURROUND_CHANNELS,
        canDecrease = audioFilters.downmixLevel > 0,
        canIncrease = audioFilters.downmixLevel < maxLevel,
    )
}

internal fun MPVActivity.currentNightModeState(): MediaPickerDialog.ValueState {
    val maxLevel = activeNightModePresetLabelIds(audioFilters.alternativeAudioFilters).lastIndex
    return MediaPickerDialog.ValueState(
        label = getNightModeLabel(),
        active = isNightModeOn(),
        enabled = true,
        canDecrease = audioFilters.nightModeLevel > 0,
        canIncrease = audioFilters.nightModeLevel < maxLevel,
    )
}

internal fun MPVActivity.currentFilterStates(): MediaPickerDialog.FilterStates {
    if (isAudioProcessingBypassed()) {
        val bypassed = MediaPickerDialog.ValueState(
            label = getString(R.string.audio_passthrough_bypassed_value),
            active = false,
            enabled = false,
            canDecrease = false,
            canIncrease = false,
        )
        return MediaPickerDialog.FilterStates(
            voiceBoost = bypassed,
            volumeBoost = bypassed,
            nightMode = bypassed,
            downmix = bypassed,
        )
    }
    return MediaPickerDialog.FilterStates(
        voiceBoost = currentVoiceBoostState(),
        volumeBoost = currentVolumeBoostState(),
        nightMode = currentNightModeState(),
        downmix = currentDownmixState(),
    )
}
