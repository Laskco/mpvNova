package app.mpvnova.player

import android.os.SystemClock
import android.util.Log

internal fun MPVActivity.refreshAllFilterTintsIfVisible() {
    val controlsVisible = isBindingInitialized && binding.controls.visibility == android.view.View.VISIBLE
    val drawerVisible = overlayChrome.currentDrawerDialog?.isShowing == true
    if (controlsVisible || drawerVisible) {
        refreshAllFilterTints()
    } else {
        filterTintsDirty = true
    }
}

internal fun MPVActivity.refreshAllFilterTints() {
    filterTintsDirty = false
    val bypassed = isAudioProcessingBypassed()
    lastRefreshedAudioBypassed = bypassed
    refreshFilterTint(binding.voiceBoostBtn, !bypassed && isVoiceBoostOn())
    refreshFilterTint(binding.volumeBoostBtn, !bypassed && isVolumeBoostOn())
    refreshFilterTint(binding.nightModeBtn, !bypassed && isNightModeOn())
    val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(applicationContext)
    refreshFilterTint(binding.refreshRateBtn, prefs.autoRefreshRateMode() != AutoRefreshRateMode.OFF)
    refreshFilterTint(binding.hdrToneMappingBtn, prefs.hasCustomHdrToneMapping())
    refreshFilterTint(binding.sleepTimerBtn, isSleepTimerActive())
    refreshFilterTint(binding.videoZoomBtn, isVideoZoomActive())
    refreshFilterTint(binding.abLoopBtn, isAbLoopActive())
}

internal fun MPVActivity.buildAudioFilterChain(preInit: Boolean = false): String {
    if (isAudioProcessingBypassed()) return ""
    val filters = mutableListOf<String>()
    if (isDownmixOn()) {
        surroundDialogueDownmixFilter(preInit)?.let { filters += it }
    }
    if (isNightModeOn()) {
        filters += buildNightModeAudioStageFilter(preInit)
    }
    if (isVoiceBoostOn()) {
        val useDrcVoiceEq = audioFilters.nightModeLevel >= NIGHT_MODE_DRC_LEVEL
        val voicePresets = activeVoiceBoostPresets(audioFilters.alternativeAudioFilters, useDrcVoiceEq)
        val clampedLevel = audioFilters.voiceBoostLevel.coerceIn(0, voicePresets.lastIndex)
        filters += voicePresets[clampedLevel]
        if (audioFilters.alternativeAudioFilters && !isVolumeBoostOn()) {
            filters += "@altvoicepeak:lavfi=[$alternativeSafetyLimiterFilterBody]"
        } else if (
            !audioFilters.alternativeAudioFilters &&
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
    // Only configure decoder DRC before mpvInit so mpv.conf's user af= stays intact.
    applyNightModeDecoderDrcScale(preInit = true)
}

internal fun MPVActivity.captureUserBaseAudioFiltersAndApplyInitial() {
    audioFilters.userConfiguredAudioFilters = mpvGetPropertyString("af")?.trim().orEmpty()
    audioFilters.lastAppliedAudioFilterChain = audioFilters.userConfiguredAudioFilters
    audioFilters.lastAppliedManagedChain = ""
    if (prepareAudioPassthroughForFileLoad()) return
    if (audioFilters.persistAudioFilters) {
        applyManagedAudioFilterChain(buildAudioFilterChain(preInit = true), force = false)
    }
}

internal fun MPVActivity.applySavedAudioFilterDefaults() {
    applyNightModeDecoderDrcScale(preInit = true)
    // A bitstream already playing (or pending load) must not receive filters.
    // New files are prepared again on START_FILE before decoder selection.
    if (audioPassthroughMayBeActive() && (audioPassthroughBypass.active || isAudioPassthroughActive())) {
        return
    }
    val managedChain = if (audioFilters.persistAudioFilters) buildAudioFilterChain(preInit = true) else ""
    applyManagedAudioFilterChain(managedChain, force = true)
}

internal fun MPVActivity.applyAudioFilterState(force: Boolean = false) {
    if (reconcileAudioPassthroughBypass(force = force)) return
    val needsDecoderReinit = applyNightModeDecoderDrcScale()
    applyManagedAudioFilterChain(buildAudioFilterChain(), force = force)
    if (needsDecoderReinit) {
        reinitActiveAudioTrackForDecoderChange()
    }
}

internal fun MPVActivity.applyManagedAudioFilterChain(
    managedChain: String,
    force: Boolean = false,
) {
    synchronized(audioFilters) {
        val fullChain = listOf(audioFilters.userConfiguredAudioFilters, managedChain)
            .filter { it.isNotBlank() }
            .joinToString(",")
        if (!force && fullChain == audioFilters.lastAppliedAudioFilterChain) return
        val result = mpvSetOptionString("af", fullChain)
        if (result < 0) {
            Log.w(MPV_ACTIVITY_TAG, "Failed to apply audio filters (code=$result); keeping base af")
            mpvSetPropertyString("af", audioFilters.userConfiguredAudioFilters)
            audioFilters.lastAppliedAudioFilterChain = audioFilters.userConfiguredAudioFilters
            audioFilters.lastAppliedManagedChain = ""
            return
        }
        audioFilters.lastAppliedAudioFilterChain = fullChain
        audioFilters.lastAppliedManagedChain = managedChain
        audioFilters.audioFilterRecoveryAttemptedForChain = null
        audioFilters.markAudioFilterTransition(SystemClock.elapsedRealtime())
    }
}

internal fun MPVActivity.recoverFromAudioFilterInitFailure() {
    val failedChain = audioFilters.lastAppliedAudioFilterChain
    if (audioFilters.lastAppliedManagedChain.isBlank()) return
    if (audioFilters.audioFilterRecoveryAttemptedForChain == failedChain) return
    audioFilters.audioFilterRecoveryAttemptedForChain = failedChain
    Log.w(MPV_ACTIVITY_TAG, "Audio filter init failed; clearing managed filters to restore audio")
    mpvSetPropertyString("af", audioFilters.userConfiguredAudioFilters)
    audioFilters.lastAppliedAudioFilterChain = audioFilters.userConfiguredAudioFilters
    audioFilters.lastAppliedManagedChain = ""
    reinitActiveAudioTrackForDecoderChange()
}

internal fun MPVActivity.rebuildAudioFilters(force: Boolean = false) {
    applyAudioFilterState(force)
}

internal fun MPVActivity.toggleAlternativeAudioFilters(): Boolean {
    if (rejectAudioFilterWhilePassthrough()) return audioFilters.alternativeAudioFilters
    audioFilters.alternativeAudioFilters = !audioFilters.alternativeAudioFilters
    audioFilters.resetLevelsToOff()
    rebuildAudioFilters(force = true)
    refreshAllFilterTints()
    writeSettings()
    val statusRes = if (audioFilters.alternativeAudioFilters) {
        R.string.alternative_audio_filters_toast_on
    } else {
        R.string.alternative_audio_filters_toast_off
    }
    showToast(getString(R.string.pref_alternative_audio_filters_title), getString(statusRes))
    return audioFilters.alternativeAudioFilters
}

internal fun MPVActivity.adjustVoiceBoost(delta: Int, wrap: Boolean = false): MediaPickerDialog.ValueState {
    if (rejectAudioFilterWhilePassthrough()) return currentVoiceBoostState()
    val maxLevel = activeVoiceBoostPresetLabelIds(audioFilters.alternativeAudioFilters).lastIndex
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
    if (rejectAudioFilterWhilePassthrough()) return currentVolumeBoostState()
    val steps = activeVolumeBoostStepsDb(audioFilters.alternativeAudioFilters)
    val currentIndex = steps.indexOf(audioFilters.volumeBoostDb).takeIf { it >= 0 } ?: 0
    val maxIndex = steps.lastIndex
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
    audioFilters.volumeBoostDb = steps[nextIndex]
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
    if (rejectAudioFilterWhilePassthrough()) return currentDownmixState()
    val maxLevel = activeDownmixPresetLabelIds(audioFilters.alternativeAudioFilters).lastIndex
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
