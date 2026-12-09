package app.mpvnova.player

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import app.mpvnova.player.databinding.DialogPlayerPickerBinding

private const val PANEL_PREWARM_INITIAL_DELAY_MS = 1_200L
private const val PANEL_PREWARM_STEP_DELAY_MS = 250L
private const val PANEL_PREWARM_BUSY_RETRY_MS = 1_500L
private const val PANEL_PREWARM_MAX_BUSY_RETRIES = 10

private class PanelPrewarmInflaters(
    val activityInflater: LayoutInflater,
    val dialogInflater: LayoutInflater,
)

private val PANEL_PREWARM_STEPS: List<MPVActivity.(PanelPrewarmInflaters) -> Unit> = listOf(
    { inflaters ->
        if (dialogCache.subtitlePickerDialog == null) {
            dialogCache.subtitlePickerDialog = MediaPickerDialog().apply {
                preinflate(inflaters.dialogInflater, showSubFilters = true)
            }
        }
    },
    { inflaters ->
        if (dialogCache.audioPickerDialog == null) {
            dialogCache.audioPickerDialog = MediaPickerDialog().apply {
                preinflate(inflaters.dialogInflater, showFilters = true)
            }
        }
    },
    { _ ->
        if (dialogCache.drawerBinding == null) {
            ensurePlayerDrawerBinding()
        }
    },
    { inflaters ->
        if (dialogCache.decoderPickerDialog == null) {
            dialogCache.decoderPickerDialog = MediaPickerDialog().apply {
                preinflate(inflaters.dialogInflater)
            }
        }
    },
    { inflaters ->
        if (dialogCache.choicePanelBinding == null) {
            ensureChoicePanelBinding()
        }
        if (dialogCache.playerPickerBinding == null) {
            dialogCache.playerPickerBinding = DialogPlayerPickerBinding.inflate(inflaters.activityInflater).also {
                handleInsetsAsPadding(it.root)
            }
        }
    },
    { inflaters ->
        if (dialogCache.speedPickerDialog == null) {
            dialogCache.speedPickerDialog = SpeedPickerDialog().apply { buildView(inflaters.dialogInflater) }
        }
        if (dialogCache.audioDelayDialog == null) {
            dialogCache.audioDelayDialog = AudioDelayDialog().apply { buildView(inflaters.dialogInflater) }
        }
        if (dialogCache.subDelayDialog == null) {
            dialogCache.subDelayDialog = SubDelayPanelDialog().apply { buildView(inflaters.dialogInflater) }
        }
    },
    { inflaters ->
        if (dialogCache.subtitleStyleDialog == null) {
            dialogCache.subtitleStyleDialog = SubtitleStyleDialog().apply { preinflate(inflaters.dialogInflater) }
        }
        if (dialogCache.playlistDialog == null) {
            dialogCache.playlistDialog = PlaylistDialog(player).apply { preinflate(inflaters.dialogInflater) }
        }
    },
)

/**
 * Staggered post-playback pre-inflation of player panels into [PlayerDialogCache].
 * Runs only on idle UI moments (controls and dialogs hidden) after playback has settled,
 * so video startup and remote input stay completely unaffected while making first panel
 * opens instantaneous on every new stream.
 */
internal fun MPVActivity.schedulePlayerPanelPrewarm() {
    eventUiHandler.post { schedulePlayerPanelPrewarmOnUiThread() }
}

private fun MPVActivity.schedulePlayerPanelPrewarmOnUiThread() {
    if (activityIsDestroying || isFinishing || isDestroyed || !isBindingInitialized) return
    if (dialogCache.panelsPrewarmScheduled || isLowRamDevice()) return
    dialogCache.panelsPrewarmScheduled = true
    val generation = dialogCache.panelsPrewarmGeneration
    val inflaters = PanelPrewarmInflaters(
        activityInflater = LayoutInflater.from(this),
        dialogInflater = LayoutInflater.from(AlertDialog.Builder(this).context),
    )
    scheduleNextPanelPrewarmStep(
        stepIndex = 0,
        generation = generation,
        inflaters = inflaters,
        delayMs = PANEL_PREWARM_INITIAL_DELAY_MS,
        busyRetries = 0,
    )
}

private fun MPVActivity.scheduleNextPanelPrewarmStep(
    stepIndex: Int,
    generation: Int,
    inflaters: PanelPrewarmInflaters,
    delayMs: Long,
    busyRetries: Int,
) {
    if (stepIndex >= PANEL_PREWARM_STEPS.size) return
    eventUiHandler.postDelayed(
        { runPanelPrewarmStep(stepIndex, generation, inflaters, busyRetries) },
        delayMs,
    )
}

private fun MPVActivity.runPanelPrewarmStep(
    stepIndex: Int,
    generation: Int,
    inflaters: PanelPrewarmInflaters,
    busyRetries: Int,
) {
    if (isPrewarmCancelled(generation)) return
    if (isUiBusyForPanelPrewarm()) {
        if (busyRetries < PANEL_PREWARM_MAX_BUSY_RETRIES) {
            scheduleNextPanelPrewarmStep(
                stepIndex = stepIndex,
                generation = generation,
                inflaters = inflaters,
                delayMs = PANEL_PREWARM_BUSY_RETRY_MS,
                busyRetries = busyRetries + 1,
            )
        }
        return
    }
    PANEL_PREWARM_STEPS[stepIndex].invoke(this, inflaters)
    scheduleNextPanelPrewarmStep(
        stepIndex = stepIndex + 1,
        generation = generation,
        inflaters = inflaters,
        delayMs = PANEL_PREWARM_STEP_DELAY_MS,
        busyRetries = 0,
    )
}

private fun MPVActivity.isPrewarmCancelled(generation: Int): Boolean {
    if (generation != dialogCache.panelsPrewarmGeneration || !isBindingInitialized) return true
    return activityIsDestroying || isFinishing || isDestroyed
}

private fun MPVActivity.isUiBusyForPanelPrewarm(): Boolean {
    val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
    return !activityIsForeground ||
        inPip ||
        binding.controls.visibility == View.VISIBLE ||
        overlayChrome.hasOpenDialog
}

private fun MPVActivity.isLowRamDevice(): Boolean {
    val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    return am?.isLowRamDevice == true
}
