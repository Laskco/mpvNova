package app.mpvnova.player

internal class AudioFilterState {
    var persistAudioFilters = false

    // Audio filter levels. DRC is mutually exclusive with audio-norm so the
    // UI matches the active chain. Preset arrays live in AudioFilterPresets.kt.
    var voiceBoostLevel = 0
    var volumeBoostDb = 0
    var nightModeLevel = 0
    var audioNormLevel = 0
    var downmixLevel = 0
    var centerBoostLevel = 0

    var lastAppliedAudioFilterChain: String? = null
    var lastAppliedDecoderDrcScale: String? = null
    var audioFiltersAwaitingPostLoadReconcile = false
    var audioNormUnderrunHintShown = false

    val isVoiceBoostOn: Boolean get() = voiceBoostLevel > 0
    val isVolumeBoostOn: Boolean get() = volumeBoostDb > 0
    val isNightModeOn: Boolean get() = nightModeLevel > NIGHT_MODE_OFF_LEVEL
    val isAudioNormOn: Boolean get() = audioNormLevel > 0
    val isDownmixOn: Boolean get() = downmixLevel > 0
    val isCenterBoostOn: Boolean get() = centerBoostLevel > 0

    fun hasAnyActive(): Boolean =
        isVoiceBoostOn || isVolumeBoostOn || isNightModeOn || isAudioNormOn ||
            isDownmixOn || isCenterBoostOn

    fun resetLevelsToOff() {
        voiceBoostLevel = 0
        volumeBoostDb = 0
        nightModeLevel = 0
        audioNormLevel = 0
        downmixLevel = 0
        centerBoostLevel = 0
    }

    fun onStartFile() {
        audioNormUnderrunHintShown = false
        audioFiltersAwaitingPostLoadReconcile = true
    }

    fun clampLevels() {
        voiceBoostLevel = voiceBoostLevel.coerceIn(0, voiceBoostPresets.lastIndex)
        nightModeLevel = nightModeLevel.coerceIn(0, nightModePresets.lastIndex)
        audioNormLevel = audioNormLevel.coerceIn(0, audioNormPresets.lastIndex)
        if (nightModeLevel > 0 && audioNormLevel > 0) {
            audioNormLevel = 0
        }
        downmixLevel = downmixLevel.coerceIn(0, downmixPresetLabelIds.lastIndex)
        centerBoostLevel = centerBoostLevel.coerceIn(0, centerBoostMixLevels.lastIndex)
        val volumeIndex = volumeBoostStepsDb.indexOf(volumeBoostDb)
        volumeBoostDb = if (volumeIndex >= 0) {
            volumeBoostDb
        } else {
            volumeBoostStepsDb.first()
        }
    }
}
