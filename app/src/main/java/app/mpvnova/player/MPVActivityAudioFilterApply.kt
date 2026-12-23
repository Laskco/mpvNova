package app.mpvnova.player

import android.util.Log

internal fun MPVActivity.refreshAllFilterTints() {
    refreshFilterTint(binding.voiceBoostBtn, isVoiceBoostOn())
    refreshFilterTint(binding.volumeBoostBtn, isVolumeBoostOn())
    refreshFilterTint(binding.nightModeBtn, isNightModeOn())
}

internal fun MPVActivity.buildAudioFilterChain(preInit: Boolean = false): String {
    val filters = mutableListOf<String>()
    if (isDownmixOn()) {
        surroundDialogueDownmixFilter(preInit)?.let { filters += it }
    }
    if (isNightModeOn()) {
        filters += buildNightModeAudioStageFilter(preInit)
    }
    if (isVoiceBoostOn()) {
        val useDrcVoiceEq = audioFilters.nightModeLevel >= NIGHT_MODE_DRC_LEVEL
        val voicePresets = activeVoiceBoostPresets(audioFilters.betaAudioFilters, useDrcVoiceEq)
        filters += voicePresets[audioFilters.voiceBoostLevel]
        if (audioFilters.betaAudioFilters && isNightModeOn() && !isVolumeBoostOn()) {
            filters += "@betavoicepeak:lavfi=[$betaSafetyLimiterFilterBody]"
        } else if (
            !audioFilters.betaAudioFilters &&
            audioFilters.nightModeLevel == NIGHT_MODE_DRC_VOICE_LEVEL &&
            !isVolumeBoostOn()
        ) {
            filters += "@drcvoicepeak:lavfi=[$drcVoiceLimiterFilterBody]"
        }
    }
    if (isVolumeBoostOn()) {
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
    // Track metadata is unavailable before initialization; recording the pre-init
    // chain lets post-load reconciliation skip redundant writes when unchanged
    // while still applying codec- or channel-dependent updates.
    audioFilters.lastAppliedAudioFilterChain = if (result >= 0) filterChain else null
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

internal fun MPVActivity.toggleBetaAudioFilters(): Boolean {
    audioFilters.betaAudioFilters = !audioFilters.betaAudioFilters
    audioFilters.resetLevelsToOff()
    rebuildAudioFilters(force = true)
    refreshAllFilterTints()
    writeSettings()
    val statusRes = if (audioFilters.betaAudioFilters) {
        R.string.beta_audio_filters_toast_on
    } else {
        R.string.beta_audio_filters_toast_off
    }
    showToast(getString(R.string.pref_beta_audio_filters_title), getString(statusRes))
    return audioFilters.betaAudioFilters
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
        if (isVoiceBoostOn()) getVoiceBoostLabel() else getString(R.string.status_off),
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
        if (isVolumeBoostOn()) getVolumeBoostLabel() else getString(R.string.status_off),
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
        state.label.replace("\n", " · "),
    )
    return state
}
