package app.mpvnova.player

import android.util.Log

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
