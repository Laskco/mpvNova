package app.mpvnova.player

import android.util.Log

internal fun MPVActivity.prepareAudioPassthroughForFileLoad(): Boolean {
    if (!audioPassthroughMayBeActive()) return false
    // Filters (including mpv.conf af=), speed and resampling must be out of
    // the way before mpv picks ad_spdif for the next track. Keep bypass latched
    // until the new track's format or playback-restart event arrives.
    enterAudioPassthroughBypass()
    audioPassthroughBypass.markPendingForLoad()
    applyPassthroughAudioFilterBypass(force = true)
    return true
}

internal fun MPVActivity.reconcileAudioPassthroughBypass(force: Boolean = false): Boolean {
    val pending = audioPassthroughMayBeActive()
    val audioFormat = currentAudioDecoderFormat()
    if (audioPassthroughBypass.pendingForLoad || shouldBypassAudioProcessing(pending, audioFormat)) {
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
