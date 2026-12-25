package app.mpvnova.player

private const val DYNAMICS_UNDERRUN_GRACE_MS = 3_000L
private const val DYNAMICS_UNDERRUN_WINDOW_MS = 10_000L

internal class AudioFilterState {
    var persistAudioFilters = false
    var alternativeAudioFilters = false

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
    @Volatile var passthroughReloadTargetAid: Int? = null
    @Volatile var audioFilterRecoveryAttemptedForChain: String? = null
    @Volatile var audioFiltersAwaitingPostLoadReconcile = false
    @Volatile var dynamicsUnderrunHintShown = false
    private var audioFilterTransitionAtMs = 0L
    private var dynamicsUnderrunFirstMs = 0L
    private var dynamicsUnderrunSecondMs = 0L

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

    @Synchronized
    fun onStartFile(nowMs: Long = 0L) {
        dynamicsUnderrunHintShown = false
        audioFilterTransitionAtMs = nowMs
        dynamicsUnderrunFirstMs = 0L
        dynamicsUnderrunSecondMs = 0L
        drcDecoderReloadTargetAid = null
        passthroughReloadTargetAid = null
        audioFilterRecoveryAttemptedForChain = null
        audioFiltersAwaitingPostLoadReconcile = true
    }

    @Synchronized
    fun markAudioFilterTransition(nowMs: Long) {
        audioFilterTransitionAtMs = nowMs
        dynamicsUnderrunFirstMs = 0L
        dynamicsUnderrunSecondMs = 0L
    }

    @Synchronized
    fun recordDynamicsUnderrunAndShouldShowHint(nowMs: Long): Boolean {
        if (dynamicsUnderrunHintShown) return false
        if (audioFilterTransitionAtMs > 0L && nowMs - audioFilterTransitionAtMs < DYNAMICS_UNDERRUN_GRACE_MS) {
            return false
        }
        val triggered = when {
            dynamicsUnderrunFirstMs == 0L || nowMs - dynamicsUnderrunFirstMs > DYNAMICS_UNDERRUN_WINDOW_MS -> {
                if (dynamicsUnderrunSecondMs > 0L && nowMs - dynamicsUnderrunSecondMs <= DYNAMICS_UNDERRUN_WINDOW_MS) {
                    dynamicsUnderrunFirstMs = dynamicsUnderrunSecondMs
                    dynamicsUnderrunSecondMs = nowMs
                } else {
                    dynamicsUnderrunFirstMs = nowMs
                    dynamicsUnderrunSecondMs = 0L
                }
                false
            }
            dynamicsUnderrunSecondMs == 0L -> {
                dynamicsUnderrunSecondMs = nowMs
                false
            }
            else -> true
        }
        if (triggered) {
            dynamicsUnderrunHintShown = true
        }
        return triggered
    }

    fun clampLevels() {
        voiceBoostLevel = voiceBoostLevel.coerceIn(
            0,
            activeVoiceBoostPresetLabelIds(alternativeAudioFilters).lastIndex,
        )
        nightModeLevel = nightModeLevel.coerceIn(
            0,
            activeNightModePresetLabelIds(alternativeAudioFilters).lastIndex,
        )
        downmixLevel = downmixLevel.coerceIn(
            0,
            activeDownmixPresetLabelIds(alternativeAudioFilters).lastIndex,
        )
        volumeBoostDb = nearestVolumeBoostStep(
            volumeBoostDb,
            activeVolumeBoostStepsDb(alternativeAudioFilters),
        )
    }
}

internal fun nearestVolumeBoostStep(rawDb: Int, steps: IntArray = volumeBoostStepsDb): Int {
    if (rawDb <= 0) return VOLUME_BOOST_STEP_OFF_DB
    return steps
        .drop(1)
        .minByOrNull { step -> kotlin.math.abs(step - rawDb) }
        ?: VOLUME_BOOST_STEP_OFF_DB
}
