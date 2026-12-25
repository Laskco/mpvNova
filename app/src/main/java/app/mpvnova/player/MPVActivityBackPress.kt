package app.mpvnova.player

import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import app.mpvnova.player.databinding.DialogSettingsConfirmationBinding
import app.mpvnova.player.preferences.styleAsTvPanel

internal fun MPVActivity.onBackPressedImpl() {
    val notYetPlayed = psc.playlistCount - psc.playlistPos - 1
    val playlistConfirmsExit = notYetPlayed > 0 && playbackSession.playlistExitWarning
    val decision = decidePlayerBackPress(
        backHidesControlsFirst = backHidesControlsFirst,
        controlsVisible = hasDismissiblePlayerControls(),
        exitWithDoubleBack = exitWithDoubleBack,
        playlistConfirmsExit = playlistConfirmsExit,
        lastBackPressMs = lastBackPressMs,
        nowMs = android.os.SystemClock.uptimeMillis(),
    )
    lastBackPressMs = decision.nextLastBackPressMs
    if (!handlePlayerBackDecision(decision)) {
        continuePlayerExit(notYetPlayed, playlistConfirmsExit)
    }
}

private fun MPVActivity.handlePlayerBackDecision(decision: PlayerBackDecision): Boolean {
    return when (decision.action) {
        PlayerBackAction.HIDE_CONTROLS -> {
            commitPendingSeekbarSeek()
            userIsOperatingSeekbar = false
            hideControls()
            true
        }
        PlayerBackAction.SHOW_EXIT_HINT -> {
            showToast(getString(R.string.exit_double_back_hint))
            true
        }
        PlayerBackAction.CONTINUE_EXIT -> false
    }
}

private fun MPVActivity.continuePlayerExit(notYetPlayed: Int, playlistConfirmsExit: Boolean) {
    if (!playlistConfirmsExit) {
        recordPlaybackDiagnostic("quit-request source=back")
        finishWithResult(RESULT_OK, true)
    } else {
        showPlaylistExitConfirmation(notYetPlayed)
    }
}

private fun MPVActivity.showPlaylistExitConfirmation(notYetPlayed: Int) {
    val restore = pauseForDialog()
    var restored = false
    val restoreOnce = {
        if (!restored) {
            restored = true
            restore()
        }
    }
    val confirmationBinding = DialogSettingsConfirmationBinding.inflate(LayoutInflater.from(this))
    confirmationBinding.confirmationTitle.setText(R.string.pref_playlist_exit_warning_title)
    confirmationBinding.confirmationMessage.text = getString(R.string.exit_warning_playlist, notYetPlayed)
    confirmationBinding.confirmationCancelBtn.setText(R.string.dialog_no)
    confirmationBinding.confirmationConfirmBtn.setText(R.string.dialog_yes)
    val dialog = AlertDialog.Builder(this)
        .setView(confirmationBinding.root)
        .setOnDismissListener { restoreOnce() }
        .create()
    confirmationBinding.confirmationCancelBtn.setOnClickListener {
        dialog.dismiss()
        restoreOnce()
    }
    confirmationBinding.confirmationConfirmBtn.setOnClickListener {
        restored = true
        dialog.dismiss()
        recordPlaybackDiagnostic("quit-request source=playlist-confirmation")
        finishWithResult(RESULT_OK, true)
    }
    showPlayerDialog(dialog)
    dialog.styleAsTvPanel(applyDepth = true, registerAsStackedChild = false)
    confirmationBinding.confirmationCancelBtn.requestFocus()
}

private fun MPVActivity.hasDismissiblePlayerControls(): Boolean =
    binding.controls.visibility == View.VISIBLE ||
        binding.topControls.visibility == View.VISIBLE ||
        binding.controlsScrim.visibility == View.VISIBLE ||
        (binding.playerTitleOverlay.visibility == View.VISIBLE && !shouldShowTitleWhileControlsHidden()) ||
        binding.statsTextView.visibility == View.VISIBLE

internal enum class PlayerBackAction { HIDE_CONTROLS, SHOW_EXIT_HINT, CONTINUE_EXIT }

internal data class PlayerBackDecision(
    val action: PlayerBackAction,
    val nextLastBackPressMs: Long,
)

internal fun decidePlayerBackPress(
    backHidesControlsFirst: Boolean,
    controlsVisible: Boolean,
    exitWithDoubleBack: Boolean,
    playlistConfirmsExit: Boolean,
    lastBackPressMs: Long,
    nowMs: Long,
): PlayerBackDecision {
    val hideControls = backHidesControlsFirst && controlsVisible
    val exitWindowExpired = lastBackPressMs <= 0L ||
        nowMs - lastBackPressMs > DOUBLE_BACK_WINDOW_MS
    val showExitHint = exitWithDoubleBack && !playlistConfirmsExit && exitWindowExpired
    return when {
        hideControls -> PlayerBackDecision(PlayerBackAction.HIDE_CONTROLS, 0L)
        showExitHint -> PlayerBackDecision(PlayerBackAction.SHOW_EXIT_HINT, nowMs)
        else -> PlayerBackDecision(PlayerBackAction.CONTINUE_EXIT, 0L)
    }
}
