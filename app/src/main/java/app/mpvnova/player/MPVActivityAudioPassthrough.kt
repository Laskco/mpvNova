package app.mpvnova.player

import android.util.Log
import androidx.preference.PreferenceManager

private const val AUDIO_PASSTHROUGH_HOTPLUG_DEBOUNCE_MS = 350L

internal fun MPVActivity.scheduleAudioPassthroughRouteReconcile() {
    if (!activityIsForeground && !didResumeBackgroundPlayback) return
    eventUiHandler.removeCallbacks(audioPassthroughRouteReconcileRunnable)
    eventUiHandler.postDelayed(
        audioPassthroughRouteReconcileRunnable,
        AUDIO_PASSTHROUGH_HOTPLUG_DEBOUNCE_MS,
    )
}

internal fun MPVActivity.reconcileAudioPassthroughRouteOrPreference(
    fromUserChange: Boolean = false,
) {
    if (activityIsDestroying || isFinishing || isDestroyed) return
    eventUiHandler.removeCallbacks(audioPassthroughRouteReconcileRunnable)
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val mode = audioPassthroughMode(prefs)
    val targetSpdif: String
    val targetAo: String
    if (mode == AUDIO_PASSTHROUGH_OFF) {
        targetSpdif = player.configuredAudioSpdif
        targetAo = player.configuredAudioOutput
    } else {
        val codecs = applicationContext.audioPassthroughMpvCodecs(prefs)
        targetSpdif = codecs.joinToString(",")
        targetAo = if (codecs.isNotEmpty()) "audiotrack" else player.configuredAudioOutput
    }
    val currentSpdif = mpvGetPropertyString("options/audio-spdif").orEmpty().trim()
    val currentAo = mpvGetPropertyString("options/ao").orEmpty().trim()
    val hasAudio = hasSelectedAudioTrack()
    if (targetSpdif == currentSpdif && targetAo == currentAo) {
        if (!fromUserChange && playbackSession.playbackHasStarted && isAudioPassthroughActive() && hasAudio) {
            Log.i(MPV_ACTIVITY_TAG, "Audio passthrough hotplug reload on active bitstream")
            mpvCommand(arrayOf("ao-reload"))
        }
        return
    }

    Log.i(
        MPV_ACTIVITY_TAG,
        "Audio passthrough live update (user=$fromUserChange): spdif='$targetSpdif' ao='$targetAo'",
    )
    recordPlaybackDiagnostic(
        "audio-passthrough-live user=$fromUserChange spdif=$targetSpdif ao=$targetAo",
    )
    setRuntimeOption("audio-spdif", targetSpdif)
    setRuntimeOption("ao", targetAo)
    if (hasAudio) {
        if (hasConfiguredAudioSpdifOption(targetSpdif)) {
            prepareAudioPassthroughForFileLoad()
        } else {
            audioPassthroughBypass.clearPendingForLoad()
        }
        reinitActiveAudioTrackForPassthroughChange()
        if (targetAo != currentAo) {
            mpvCommand(arrayOf("ao-reload"))
        }
    } else {
        audioPassthroughBypass.clearPendingForLoad()
        reconcileAudioPassthroughForCurrentTrack()
    }
    refreshAllFilterTints()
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
    val entered = audioPassthroughBypass.enter(
        playbackSpeed = player.playbackSpeed ?: AUDIO_PASSTHROUGH_NORMAL_SPEED,
        playbackPitch = mpvGetPropertyDouble("pitch") ?: 1.0,
        videoSync = player.getOptionString("video-sync").ifBlank { AUDIO_PASSTHROUGH_VIDEO_SYNC },
        interpolation = player.getOptionString("interpolation").ifBlank { "no" },
    )
    if (player.playbackSpeed != AUDIO_PASSTHROUGH_NORMAL_SPEED) {
        mpvSetPropertyDouble("speed", AUDIO_PASSTHROUGH_NORMAL_SPEED)
    }
    if ((mpvGetPropertyDouble("pitch") ?: 1.0) != 1.0) {
        mpvSetPropertyDouble("pitch", 1.0)
    }
    if (player.getOptionString("video-sync") != AUDIO_PASSTHROUGH_VIDEO_SYNC) {
        setRuntimeOption("video-sync", AUDIO_PASSTHROUGH_VIDEO_SYNC)
    }
    if (player.getOptionString("interpolation") != "no") {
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

internal fun MPVActivity.prepareAudioPassthroughForFileLoad(): Boolean {
    if (!audioPassthroughMayBeActive()) return false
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
    prepareAudioPassthroughForFileLoad()
}

internal fun MPVActivity.hasSelectedAudioTrack(): Boolean =
    mpvGetPropertyInt("current-tracks/audio/id") != null

internal fun MPVActivity.clearPassthroughPendingIfSettled() {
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
    eventUiHandler.post { refreshAllFilterTints() }
    val bypassed = isAudioProcessingBypassed()
    recordPlaybackDiagnostic(
        "audio-passthrough format=${currentAudioDecoderFormat() ?: "unknown"} " +
            "bypass=$bypassed speed=${player.playbackSpeed ?: AUDIO_PASSTHROUGH_NORMAL_SPEED}"
    )
}
