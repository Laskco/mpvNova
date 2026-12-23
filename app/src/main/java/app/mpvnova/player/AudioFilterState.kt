package app.mpvnova.player

internal class AudioFilterState {
    var persistAudioFilters = false
    var betaAudioFilters = false

    // Audio filter levels. Preset arrays live in AudioFilterPresets.kt.
    var voiceBoostLevel = 0
    var volumeBoostDb = 0
    var nightModeLevel = 0
    var downmixLevel = 0

    @Volatile var userConfiguredAudioFilters = ""
    @Volatile var lastAppliedAudioFilterChain: String? = null
    @Volatile var lastAppliedManagedChain = ""
    @Volatile var lastAppliedDecoderDrcScale: String? = null
    @Volatile var drcDecoderReloadTargetAid: Int? = null
    @Volatile var audioFilterRecoveryAttemptedForChain: String? = null
    @Volatile var audioFiltersAwaitingPostLoadReconcile = false
    @Volatile var dynamicsUnderrunHintShown = false

    val isVoiceBoostOn: Boolean get() = voiceBoostLevel > 0
    val isVolumeBoostOn: Boolean get() = volumeBoostDb > 0
    val isNightModeOn: Boolean get() = nightModeLevel > NIGHT_MODE_OFF_LEVEL
    val isDownmixOn: Boolean get() = downmixLevel > 0

    fun hasAnyActive(): Boolean =
        isVoiceBoostOn || isVolumeBoostOn || isNightModeOn || isDownmixOn

    fun resetLevelsToOff() {
        voiceBoostLevel = 0
        volumeBoostDb = 0
        nightModeLevel = 0
        downmixLevel = 0
    }

    fun onStartFile() {
        dynamicsUnderrunHintShown = false
        drcDecoderReloadTargetAid = null
        audioFilterRecoveryAttemptedForChain = null
        audioFiltersAwaitingPostLoadReconcile = true
    }

    fun clampLevels() {
        voiceBoostLevel = voiceBoostLevel.coerceIn(0, voiceBoostPresets.lastIndex)
        nightModeLevel = nightModeLevel.coerceIn(0, activeNightModePresetLabelIds(betaAudioFilters).lastIndex)
        downmixLevel = downmixLevel.coerceIn(0, downmixPresetLabelIds.lastIndex)
        volumeBoostDb = nearestVolumeBoostStep(volumeBoostDb)
    }
}

internal fun nearestVolumeBoostStep(rawDb: Int): Int {
    if (rawDb <= 0) return VOLUME_BOOST_STEP_OFF_DB
    return volumeBoostStepsDb
        .drop(1)
        .minByOrNull { step -> kotlin.math.abs(step - rawDb) }
        ?: VOLUME_BOOST_STEP_OFF_DB
}
