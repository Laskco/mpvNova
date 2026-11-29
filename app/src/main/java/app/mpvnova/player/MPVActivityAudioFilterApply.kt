package app.mpvnova.player

import android.util.Log


internal fun MPVActivity.refreshAllFilterTints() {
    refreshFilterTint(binding.voiceBoostBtn, isVoiceBoostOn())
    refreshFilterTint(binding.volumeBoostBtn, isVolumeBoostOn())
    refreshFilterTint(binding.nightModeBtn, isNightModeOn())
    refreshFilterTint(binding.audioNormBtn, isAudioNormOn())
}

internal fun MPVActivity.buildAudioFilterChain(preInit: Boolean = false): String {
    val filters = mutableListOf<String>()
    if (isNightModeOn()) {
        if (isDownmixOn())
            surroundDialogueDownmixFilter(preInit)?.let { filters += it }
        filters += buildNightModeAudioStageFilter(preInit)
        if (isVoiceBoostOn())
            filters += drcVoiceBoostPresets[audioFilters.voiceBoostLevel]
        if (isVoiceBoostOn() &&
            (
                audioFilters.nightModeLevel == NIGHT_MODE_DRC_VOICE_LEVEL ||
                    audioFilters.nightModeLevel == NIGHT_MODE_DRC_VOICE_HIGH_LEVEL
                )
        )
            filters += "@drcvoicepeak:lavfi=[$drcVoiceLimiterFilterBody]"
    } else {
        if (isDownmixOn())
            surroundDialogueDownmixFilter(preInit)?.let { filters += it }
        if (isCenterBoostOn())
            filters += buildCenterBoostAudioStageFilter(preInit)
        if (isAudioNormOn())
            filters += audioNormPresets[audioFilters.audioNormLevel]
        if (isVoiceBoostOn())
            filters += voiceBoostPresets[audioFilters.voiceBoostLevel]
        if (isVolumeBoostOn())
            filters += volumeBoostFilter()
    }
    return filters.joinToString(",")
}

internal fun MPVActivity.applyInitialAudioFilterDefaults() {
    applyNightModeDecoderDrcScale(preInit = true)
    val filterChain = if (audioFilters.persistAudioFilters) buildAudioFilterChain(preInit = true) else ""
    val result = mpvSetOptionString("af", filterChain)
    if (result < 0) {
        Log.w(MPV_ACTIVITY_TAG, "Failed to configure initial audio filters: $result")
    }
    // Track metadata is unavailable before initialization. The post-load pass
    // must still reconcile codec- and channel-dependent filters at runtime.
    audioFilters.lastAppliedAudioFilterChain = null
}

internal fun MPVActivity.applySavedAudioFilterDefaults() {
    applyNightModeDecoderDrcScale()
    val filterChain = if (audioFilters.persistAudioFilters) buildAudioFilterChain() else ""
    mpvSetPropertyString("af", filterChain)
    audioFilters.lastAppliedAudioFilterChain = filterChain
}

internal fun MPVActivity.applyAudioFilterState(force: Boolean = false) {
    applyNightModeDecoderDrcScale()
    val filterChain = buildAudioFilterChain()
    if (!force && filterChain == audioFilters.lastAppliedAudioFilterChain) return
    mpvSetPropertyString("af", filterChain)
    audioFilters.lastAppliedAudioFilterChain = filterChain
}

internal fun MPVActivity.rebuildAudioFilters(force: Boolean = false) {
    applyAudioFilterState(force)
}

internal fun MPVActivity.adjustVoiceBoost(delta: Int, wrap: Boolean = false): MediaPickerDialog.ValueState {
    val maxLevel = voiceBoostPresets.lastIndex
    val nextLevel = when {
        wrap -> {
            when {
                audioFilters.voiceBoostLevel + delta > maxLevel -> 0
                audioFilters.voiceBoostLevel + delta < 0 -> maxLevel
                else -> audioFilters.voiceBoostLevel + delta
            }
        }
        else -> (audioFilters.voiceBoostLevel + delta).coerceIn(0, maxLevel)
    }
    audioFilters.voiceBoostLevel = nextLevel
    rebuildAudioFilters()
    refreshAllFilterTints()
    writeSettings()
    showToast(
        getString(R.string.btn_voice_boost),
        if (isVoiceBoostOn()) getVoiceBoostLabel() else getString(R.string.status_off)
    )
    return currentVoiceBoostState()
}

internal fun MPVActivity.adjustVolumeBoost(delta: Int, wrap: Boolean = false): MediaPickerDialog.ValueState {
    val currentIndex = volumeBoostStepsDb.indexOf(audioFilters.volumeBoostDb).takeIf { it >= 0 } ?: 0
    val maxIndex = volumeBoostStepsDb.lastIndex
    val nextIndex = when {
        wrap -> {
            when {
                currentIndex + delta > maxIndex -> 0
                currentIndex + delta < 0 -> maxIndex
                else -> currentIndex + delta
            }
        }
        else -> (currentIndex + delta).coerceIn(0, maxIndex)
    }
    audioFilters.volumeBoostDb = volumeBoostStepsDb[nextIndex]
    rebuildAudioFilters()
    refreshAllFilterTints()
    writeSettings()
    showToast(
        getString(R.string.btn_volume_boost),
        if (isVolumeBoostOn()) getVolumeBoostLabel() else getString(R.string.status_off)
    )
    return currentVolumeBoostState()
}

internal fun MPVActivity.adjustDownmix(delta: Int, wrap: Boolean = false): MediaPickerDialog.ValueState {
    val maxLevel = downmixPresetLabelIds.lastIndex
    val nextLevel = when {
        wrap -> {
            when {
                audioFilters.downmixLevel + delta > maxLevel -> 0
                audioFilters.downmixLevel + delta < 0 -> maxLevel
                else -> audioFilters.downmixLevel + delta
            }
        }
        else -> (audioFilters.downmixLevel + delta).coerceIn(0, maxLevel)
    }
    audioFilters.downmixLevel = nextLevel
    rebuildAudioFilters()
    writeSettings()
    val state = currentDownmixState()
    showToast(
        getString(R.string.btn_dialogue_downmix),
        state.label
    )
    return state
}

internal fun MPVActivity.adjustCenterBoost(delta: Int, wrap: Boolean = false): MediaPickerDialog.ValueState {
    val maxLevel = centerBoostMixLevels.lastIndex
    val nextLevel = when {
        wrap -> {
            when {
                audioFilters.centerBoostLevel + delta > maxLevel -> 0
                audioFilters.centerBoostLevel + delta < 0 -> maxLevel
                else -> audioFilters.centerBoostLevel + delta
            }
        }
        else -> (audioFilters.centerBoostLevel + delta).coerceIn(0, maxLevel)
    }
    audioFilters.centerBoostLevel = nextLevel
    rebuildAudioFilters()
    writeSettings()
    showToast(
        getString(R.string.btn_center_boost),
        if (isCenterBoostOn()) getCenterBoostLabel() else getString(R.string.status_off)
    )
    return currentCenterBoostState()
}
