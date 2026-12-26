package app.mpvnova.player

import android.util.Log
import androidx.preference.PreferenceManager

private const val AUDIO_PASSTHROUGH_HOTPLUG_DEBOUNCE_MS = 350L

internal fun MPVActivity.scheduleAudioPassthroughRouteReconcile(fromHotplug: Boolean = false) {
    if (!activityIsForeground && !didResumeBackgroundPlayback) return
    val shouldSkip = !fromHotplug &&
        !applicationContext.audioPassthroughConfigured() &&
        !hasConfiguredAudioSpdifOption(player.configuredAudioSpdif) &&
        !audioPassthroughNeedsRuntimeReconcile()
    if (shouldSkip) return
    if (fromHotplug) {
        pendingPassthroughHotplugReload = true
    }
    eventUiHandler.removeCallbacks(audioPassthroughRouteReconcileRunnable)
    eventUiHandler.postDelayed(
        audioPassthroughRouteReconcileRunnable,
        AUDIO_PASSTHROUGH_HOTPLUG_DEBOUNCE_MS,
    )
}

private data class PassthroughRouteTarget(
    val spdif: String,
    val ao: String,
)

internal fun MPVActivity.reconcileAudioPassthroughRouteOrPreference(
    fromUserChange: Boolean = false,
) {
    if (activityIsDestroying || isFinishing || isDestroyed) return
    eventUiHandler.removeCallbacks(audioPassthroughRouteReconcileRunnable)
    val fromHotplug = pendingPassthroughHotplugReload
    pendingPassthroughHotplugReload = false
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val mode = audioPassthroughMode(prefs)
    if (canSkipOffModePassthroughReconcile(mode, fromUserChange)) return

    val target = resolvePassthroughRouteTarget(mode, prefs)
    val currentSpdif = mpvGetPropertyString("options/audio-spdif").orEmpty().trim()
    val currentAo = mpvGetPropertyString("options/ao").orEmpty().trim()
    player.activeAudioSpdif = currentSpdif
    val hasAudio = hasSelectedAudioTrack()
    if (target.spdif == currentSpdif && target.ao == currentAo) {
        if (shouldReloadActivePassthroughOnHotplug(fromHotplug, fromUserChange, hasAudio)) {
            Log.i(MPV_ACTIVITY_TAG, "Audio passthrough hotplug reload on active bitstream")
            mpvCommand(arrayOf("ao-reload"))
        }
        return
    }
    applyPassthroughRouteUpdate(target, currentAo, hasAudio, fromUserChange)
}

private fun MPVActivity.canSkipOffModePassthroughReconcile(
    mode: String,
    fromUserChange: Boolean,
): Boolean = mode == AUDIO_PASSTHROUGH_OFF &&
    !fromUserChange &&
    !hasConfiguredAudioSpdifOption(player.configuredAudioSpdif) &&
    !audioPassthroughNeedsRuntimeReconcile()

private fun MPVActivity.resolvePassthroughRouteTarget(
    mode: String,
    prefs: android.content.SharedPreferences,
): PassthroughRouteTarget {
    if (mode == AUDIO_PASSTHROUGH_OFF) {
        return PassthroughRouteTarget(
            spdif = player.configuredAudioSpdif,
            ao = player.configuredAudioOutput,
        )
    }
    val codecs = applicationContext.audioPassthroughMpvCodecs(prefs)
    return PassthroughRouteTarget(
        spdif = codecs.joinToString(","),
        ao = if (codecs.isNotEmpty()) "audiotrack" else player.configuredAudioOutput,
    )
}

private fun MPVActivity.shouldReloadActivePassthroughOnHotplug(
    fromHotplug: Boolean,
    fromUserChange: Boolean,
    hasAudio: Boolean,
): Boolean = fromHotplug &&
    !fromUserChange &&
    playbackSession.playbackHasStarted &&
    hasAudio &&
    isAudioPassthroughActive()

private fun MPVActivity.applyPassthroughRouteUpdate(
    target: PassthroughRouteTarget,
    currentAo: String,
    hasAudio: Boolean,
    fromUserChange: Boolean,
) {
    Log.i(
        MPV_ACTIVITY_TAG,
        "Audio passthrough live update (user=$fromUserChange): spdif='${target.spdif}' ao='${target.ao}'",
    )
    recordPlaybackDiagnostic(
        "audio-passthrough-live user=$fromUserChange spdif=${target.spdif} ao=${target.ao}",
    )
    player.activeAudioSpdif = target.spdif
    setRuntimeOption("audio-spdif", target.spdif)
    setRuntimeOption("ao", target.ao)
    if (hasAudio) {
        if (hasConfiguredAudioSpdifOption(target.spdif)) {
            prepareAudioPassthroughForFileLoad(forceReenter = true)
        } else {
            audioPassthroughBypass.clearPendingForLoad()
        }
        reinitActiveAudioTrackForPassthroughChange()
        if (target.ao != currentAo) {
            mpvCommand(arrayOf("ao-reload"))
        }
    } else {
        audioPassthroughBypass.clearPendingForLoad()
        reconcileAudioPassthroughForCurrentTrack()
    }
    refreshAllFilterTintsIfVisible()
    refreshDrawerRowsIfVisible(DrawerTab.AUDIO)
}

internal fun MPVActivity.rejectAudioFilterWhilePassthrough(): Boolean {
    if (!isAudioProcessingBypassed()) return false
    showToast(
        getString(R.string.audio_passthrough_title),
        getString(R.string.audio_passthrough_filters_bypassed),
    )
    return true
}

/**
 * Temporarily disables filters and resampling while a bitstream is active or
 * pending, preserving the user's speed and video-sync/interpolation state.
 */
internal fun MPVActivity.enterAudioPassthroughBypass() {
    val currentSpeed = player.playbackSpeed ?: AUDIO_PASSTHROUGH_NORMAL_SPEED
    val currentPitch = mpvGetPropertyDouble("pitch") ?: 1.0
    val currentVideoSync = player.getOptionString("video-sync")
    val currentInterpolation = player.getOptionString("interpolation")
    val entered = audioPassthroughBypass.enter(
        playbackSpeed = currentSpeed,
        playbackPitch = currentPitch,
        videoSync = currentVideoSync.ifBlank { AUDIO_PASSTHROUGH_VIDEO_SYNC },
        interpolation = currentInterpolation.ifBlank { "no" },
    )
    if (currentSpeed != AUDIO_PASSTHROUGH_NORMAL_SPEED) {
        mpvSetPropertyDouble("speed", AUDIO_PASSTHROUGH_NORMAL_SPEED)
    }
    if (currentPitch != 1.0) {
        mpvSetPropertyDouble("pitch", 1.0)
    }
    if (currentVideoSync != AUDIO_PASSTHROUGH_VIDEO_SYNC) {
        setRuntimeOption("video-sync", AUDIO_PASSTHROUGH_VIDEO_SYNC)
    }
    if (currentInterpolation != "no") {
        setRuntimeOption("interpolation", "no")
    }
    if (entered) {
        recordPlaybackDiagnostic("audio-passthrough bypass=on")
    }
}

internal fun MPVActivity.restoreAudioPassthroughBypassIfNeeded() {
    val restore = audioPassthroughBypass.leave() ?: return
    mpvSetPropertyDouble("speed", restore.playbackSpeed)
    mpvSetPropertyDouble("pitch", restore.playbackPitch)
    setRuntimeOption("video-sync", restore.videoSync)
    setRuntimeOption("interpolation", restore.interpolation)
    recordPlaybackDiagnostic(
        "audio-passthrough bypass=off speed=${restore.playbackSpeed} " +
            "pitch=${restore.playbackPitch} video-sync=${restore.videoSync} " +
            "interpolation=${restore.interpolation}"
    )
}

internal fun MPVActivity.prepareAudioPassthroughForFileLoad(forceReenter: Boolean = false): Boolean {
    if (!audioPassthroughMayBeActive()) return false
    if (!forceReenter && audioPassthroughBypass.pendingForLoad && audioPassthroughBypass.active) {
        return true
    }
    // Filters (including mpv.conf af=), speed and resampling must be out of
    // the way before mpv picks ad_spdif for the next track. Keep bypass latched
    // until the new track's format, audio-reconfig, or playback-restart event arrives.
    enterAudioPassthroughBypass()
    audioPassthroughBypass.markPendingForLoad()
    applyPassthroughAudioFilterBypass(force = true)
    return true
}

internal fun MPVActivity.prepareAudioPassthroughForTrackSwitch(targetTrackId: Int? = null) {
    if (!audioPassthroughNeedsRuntimeReconcile()) return
    if (targetTrackId == -1) {
        audioPassthroughBypass.clearPendingForLoad()
        return
    }
    prepareAudioPassthroughForFileLoad(forceReenter = true)
}

internal fun MPVActivity.hasSelectedAudioTrack(): Boolean =
    mpvGetPropertyInt("current-tracks/audio/id") != null

internal fun MPVActivity.clearPassthroughPendingIfSettled() {
    if (!audioPassthroughBypass.pendingForLoad) return
    if (currentAudioDecoderFormat() != null || !hasSelectedAudioTrack()) {
        audioPassthroughBypass.clearPendingForLoad()
    }
}

internal fun MPVActivity.reconcileAudioPassthroughBypass(force: Boolean = false): Boolean {
    val audioFormat = currentAudioDecoderFormat()
    val awaitingAudioFormat = audioPassthroughBypass.pendingForLoad ||
        (audioPassthroughMayBeActive() && hasSelectedAudioTrack())
    if (audioPassthroughBypass.pendingForLoad || shouldBypassAudioProcessing(awaitingAudioFormat, audioFormat)) {
        enterAudioPassthroughBypass()
        applyPassthroughAudioFilterBypass(force = force)
        return true
    }
    restoreAudioPassthroughBypassIfNeeded()
    return false
}

internal fun MPVActivity.applyPassthroughAudioFilterBypass(force: Boolean = false) {
    synchronized(audioFilters) {
        if (!force && audioFilters.lastAppliedAudioFilterChain == "") return
        val result = mpvSetOptionString("af", "")
        if (result < 0) {
            Log.w(MPV_ACTIVITY_TAG, "Failed to clear audio filters for passthrough (code=$result)")
            return
        }
        audioFilters.lastAppliedAudioFilterChain = ""
        audioFilters.lastAppliedManagedChain = ""
        audioFilters.audioFilterRecoveryAttemptedForChain = null
    }
}

internal fun MPVActivity.reconcileAudioPassthroughForCurrentTrack() {
    if (!audioPassthroughNeedsRuntimeReconcile()) return
    rebuildAudioFilters()
    val bypassed = isAudioProcessingBypassed()
    if (bypassed != lastRefreshedAudioBypassed) {
        eventUiHandler.post { refreshAllFilterTintsIfVisible() }
    }
    recordPlaybackDiagnostic(
        "audio-passthrough format=${player.observedAudioFormat ?: "unknown"} " +
            "bypass=$bypassed speed=${player.playbackSpeed ?: AUDIO_PASSTHROUGH_NORMAL_SPEED}"
    )
}
