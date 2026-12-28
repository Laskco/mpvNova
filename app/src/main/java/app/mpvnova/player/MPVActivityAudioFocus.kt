package app.mpvnova.player

import android.media.AudioManager
import android.util.Log

/** Audio focus + dialog pause + controls-overlay autopause. */

/**
 * Request/abandon audio focus + noisy receiver based on playback state.
 * @warning Call from event thread, not UI thread.
 */
internal fun MPVActivity.handleAudioFocus() {
    if (activityIsDestroying) return
    val shouldReleaseNoisy = (psc.pause && !psc.cachePause) || !isPlayingAudio
    audioSession.enqueueAudioFocusWork(isDestroying = { activityIsDestroying }) { generation ->
        if (shouldReleaseNoisy) {
            audioSession.setNoisyReceiverRegistered(this, register = false) { activityIsDestroying }
        } else {
            audioSession.setNoisyReceiverRegistered(this, register = true) { activityIsDestroying }
            if (!audioSession.isAudioFocusGenerationCurrent(generation)) return@enqueueAudioFocusWork
            // Re-requests on every unpause — see discussion in #1066.
            val granted = audioSession.requestAudioFocus(activityIsDestroying)
            if (!audioSession.isAudioFocusGenerationCurrent(generation)) return@enqueueAudioFocusWork
            if (granted) {
                onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN, "request")
            } else {
                onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS, "request")
            }
        }
    }
}

internal fun MPVActivity.onAudioFocusChange(type: Int, source: String) {
    Log.v(MPV_ACTIVITY_TAG, "Audio focus changed: $type ($source)")
    if (activityIsDestroying || isFinishing)
        return
    synchronized(audioSession.audioFocusStateLock) {
        MPVRuntimeOwnership.withActiveRuntimeReadLock {
            if (activityIsDestroying || isFinishing) return@withActiveRuntimeReadLock
            applyAudioFocusChangeLocked(type)
        }
    }
}

private fun MPVActivity.applyAudioFocusChangeLocked(type: Int) {
    when (type) {
        AudioManager.AUDIOFOCUS_LOSS,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
            audioSession.invalidatePendingAudioFocusRequests()
            cancelRefreshRateAutoResume()
            // Loss can occur on top of ducking — chain the old restore.
            val oldRestore = audioSession.audioFocusRestore
            val wasPlayerPaused = player.paused ?: false
            player.paused = true
            audioSession.audioFocusRestore = {
                oldRestore()
                if (!wasPlayerPaused) player.paused = false
            }
        }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
            audioSession.invalidatePendingAudioFocusRequests()
            if (isAudioProcessingBypassed()) {
                cancelRefreshRateAutoResume()
                // AVR bitstreams cannot be attenuated by mpv's PCM volume.
                // Pause instead, then resume at the original volume.
                val oldRestore = audioSession.audioFocusRestore
                val wasPlayerPaused = player.paused ?: false
                player.paused = true
                audioSession.audioFocusRestore = {
                    oldRestore()
                    if (!wasPlayerPaused) player.paused = false
                }
            } else {
                mpvCommand(arrayOf("multiply", "volume", AUDIO_FOCUS_DUCKING.toString()))
                audioSession.audioFocusRestore = {
                    val inv = 1f / AUDIO_FOCUS_DUCKING
                    mpvCommand(arrayOf("multiply", "volume", inv.toString()))
                }
            }
        }
        AudioManager.AUDIOFOCUS_GAIN -> {
            audioSession.audioFocusRestore()
            audioSession.audioFocusRestore = {}
        }
    }
}

// If a dialog held the file open past its end, mpv parks on the last frame and
// won't budge when keep-open flips back, so end it ourselves and hand back to the caller.
internal fun MPVActivity.endPlaybackIfParkedAtEof() {
    if (psc.eofReached) {
        recordPlaybackDiagnostic("dialog-close quit-request reason=eof-reached")
        capturePlaybackResultSnapshot(updateCompletion = true)
        mpvCommandFireAndForget("quit")
    }
}

internal fun MPVActivity.keepPlaybackForDialog(restorePlayback: () -> Boolean = { true }): StateRestoreCallback {
    // Capture the real baseline once from the observed property so rapid dialog
    // transitions cannot mistake an in-flight async "yes" echo for the baseline.
    if (overlayChrome.keepOpenDialogDepth == 0 && overlayChrome.keepOpenSavedValue == null)
        overlayChrome.keepOpenSavedValue = psc.keepOpen
    overlayChrome.keepOpenDialogDepth++
    if (sleepTimer.mode != SleepTimerMode.END_OF_VIDEO) {
        mpvCommandFireAndForget("set", "keep-open", "yes")
    }
    var restored = false
    return {
        if (!restored) {
            restored = true
            overlayChrome.keepOpenDialogDepth = (overlayChrome.keepOpenDialogDepth - 1).coerceAtLeast(0)
            if (overlayChrome.keepOpenDialogDepth == 0 && !isFinishing && !isDestroyed) {
                if (sleepTimer.mode == SleepTimerMode.END_OF_VIDEO) {
                    mpvCommandFireAndForget("set", "keep-open", "always")
                    if (restorePlayback()) noteScreensaverActivity()
                } else if (restorePlayback()) {
                    overlayChrome.keepOpenSavedValue?.also { mpvCommandFireAndForget("set", "keep-open", it) }
                    endPlaybackIfParkedAtEof()
                    // Start the screensaver idle countdown fresh from when the UI closed.
                    noteScreensaverActivity()
                } else {
                    // A replacement file still needs its baseline, without probing the old file's EOF.
                    overlayChrome.keepOpenSavedValue?.also { mpvCommandFireAndForget("set", "keep-open", it) }
                }
            }
        }
    }
}

internal fun MPVActivity.pauseForDialog(): StateRestoreCallback {
    val useKeepOpen = when (noUIPauseMode) {
        "always" -> true
        "audio-only" -> isPlayingAudioOnly()
        else -> false // "never"
    }
    if (useKeepOpen) {
        // Don't pause, just set keep-open so mpv doesn't exit mid-dialog.
        return keepPlaybackForDialog()
    }

    cancelRefreshRateAutoResume()
    val wasPlayerPaused = psc.pause
    mpvCommandFireAndForget("set", "pause", "yes")
    return {
        if (!wasPlayerPaused)
            mpvCommandFireAndForget("set", "pause", "no")
    }
}

// Controls-overlay autopause:
//   - autoPauseControlsOverlayEnabled (general): opt-in, any file.
//   - autoPauseHi10pEnabled (default on for Shield): Hi10p H.264, where SW
//     decode is too close to real-time to share with UI work.
internal fun MPVActivity.shouldAutoPauseForControlsOverlay(): Boolean {
    val hi10pCase = autoPauseHi10pEnabled &&
        player.isHi10pH264VideoCached()
    return autoPauseControlsOverlayEnabled || hi10pCase
}

internal fun MPVActivity.maybeAutoPauseForControlsOverlay() {
    // Opening the controls must not query a stalled decoder when autopause is off.
    if (controlsOverlayAutoPaused ||
        (!autoPauseControlsOverlayEnabled && !autoPauseHi10pEnabled)) return
    if (!shouldAutoPauseForControlsOverlay()) return
    if (!psc.pause) {
        controlsOverlayAutoPaused = true
        mpvCommandFireAndForget("set", "pause", "yes")
    }
}
