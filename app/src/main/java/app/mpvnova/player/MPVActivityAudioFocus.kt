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
    if ((psc.pause && !psc.cachePause) || !isPlayingAudio) {
        audioSession.setNoisyReceiverRegistered(this, register = false) { activityIsDestroying }
    } else {
        audioSession.setNoisyReceiverRegistered(this, register = true) { activityIsDestroying }
        // Re-requests on every unpause — see discussion in #1066.
        if (audioSession.requestAudioFocus(activityIsDestroying)) {
            onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN, "request")
        } else {
            onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS, "request")
        }
    }
}

internal fun MPVActivity.onAudioFocusChange(type: Int, source: String) {
    Log.v(MPV_ACTIVITY_TAG, "Audio focus changed: $type ($source)")
    if (activityIsDestroying || audioSession.ignoreAudioFocus || isFinishing)
        return
    when (type) {
        AudioManager.AUDIOFOCUS_LOSS,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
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
            mpvCommand(arrayOf("multiply", "volume", AUDIO_FOCUS_DUCKING.toString()))
            audioSession.audioFocusRestore = {
                val inv = 1f / AUDIO_FOCUS_DUCKING
                mpvCommand(arrayOf("multiply", "volume", inv.toString()))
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
    if (mpvGetPropertyBoolean("eof-reached") == true) {
        recordPlaybackDiagnostic("dialog-close quit-request reason=eof-reached")
        capturePlaybackResultSnapshot(updateCompletion = true)
        mpvCommand(arrayOf("quit"))
    }
}

internal fun MPVActivity.keepPlaybackForDialog(restorePlayback: () -> Boolean = { true }): StateRestoreCallback {
    // Only the outermost dialog records the real baseline; nested ones would capture the forced "yes".
    if (overlayChrome.keepOpenDialogDepth == 0)
        overlayChrome.keepOpenSavedValue = mpvGetPropertyString("keep-open")
    overlayChrome.keepOpenDialogDepth++
    mpvSetPropertyBoolean("keep-open", true)
    var restored = false
    return {
        if (!restored) {
            restored = true
            overlayChrome.keepOpenDialogDepth = (overlayChrome.keepOpenDialogDepth - 1).coerceAtLeast(0)
            if (overlayChrome.keepOpenDialogDepth == 0 && !isFinishing && !isDestroyed) {
                if (restorePlayback()) {
                    overlayChrome.keepOpenSavedValue?.also { mpvSetPropertyString("keep-open", it) }
                    endPlaybackIfParkedAtEof()
                    // Start the screensaver idle countdown fresh from when the UI closed.
                    noteScreensaverActivity()
                } else {
                    // A replacement file still needs its baseline, without probing the old file's EOF.
                    overlayChrome.keepOpenSavedValue?.also { mpvCommand(arrayOf("async", "set", "keep-open", it)) }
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

    val wasPlayerPaused = player.paused ?: true
    player.paused = true
    return {
        if (!wasPlayerPaused)
            player.paused = false
    }
}

// Controls-overlay autopause:
//   - autoPauseControlsOverlayEnabled (general): opt-in, any file.
//   - autoPauseHi10pEnabled (default on for Shield): Hi10p H.264, where SW
//     decode is too close to real-time to share with UI work.
internal fun MPVActivity.shouldAutoPauseForControlsOverlay(): Boolean {
    val hi10pCase = autoPauseHi10pEnabled &&
        player.isHi10pH264Video()
    return autoPauseControlsOverlayEnabled || hi10pCase
}

internal fun MPVActivity.maybeAutoPauseForControlsOverlay() {
    // Opening the controls must not query a stalled decoder when autopause is off.
    if (controlsOverlayAutoPaused ||
        (!autoPauseControlsOverlayEnabled && !autoPauseHi10pEnabled)) return
    if (!shouldAutoPauseForControlsOverlay()) return
    val alreadyPausedOrUnknown = player.paused != false
    if (!alreadyPausedOrUnknown) {
        controlsOverlayAutoPaused = true
        mpvSetPropertyBoolean("pause", true)
    }
}
