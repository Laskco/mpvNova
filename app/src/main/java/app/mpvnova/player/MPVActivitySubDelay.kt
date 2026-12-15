package app.mpvnova.player

import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import kotlin.math.roundToLong

internal fun MPVActivity.showSubDelayPicker(
    restoreState: StateRestoreCallback,
    onDismiss: () -> Unit = {},
) {
    val impl = dialogCache.subDelayDialog ?: SubDelayPanelDialog().also {
        dialogCache.subDelayDialog = it
    }
    val syncState = SubDelaySyncState()
    var autoSyncAvailable = canAutoSyncCurrentSubtitle()
    lateinit var dialog: AlertDialog

    fun refresh() {
        val seriesKey = resolveCurrentSubDelaySeriesKey()
        impl.update(
            SubDelayHudState(
                primaryDelayMs = currentPrimarySubDelayMs(),
                secondaryDelayMs = currentSecondarySubDelayMs(),
                rememberedPrimaryDelayMs = audioSession.savedSubDelayMs,
                rememberedSecondaryDelayMs = audioSession.savedSecondarySubDelayMs,
                hasSeriesKey = seriesKey != null,
                savedSeriesDelay = savedSeriesSubDelayForCurrentFile(),
                voiceHeardMarked = syncState.voiceHeardAtMs != null,
                textSeenMarked = syncState.textSeenAtMs != null,
                autoSyncAvailable = autoSyncAvailable,
                isPaused = psc.pause,
            ),
        )
    }

    bindSubDelayAdjustmentActions(impl, ::refresh)
    bindSubDelayPersistenceActions(impl, syncState, ::refresh)
    bindSubDelaySyncActions(impl, syncState, ::refresh)
    impl.onPlayPause = {
        val nextPaused = !psc.pause
        mpvSetPropertyAsync("pause", nextPaused)
        impl.updatePlaybackPaused(nextPaused)
    }
    impl.onAutoSync = {
        triggerExternalSubtitleAutoSync(manual = true) {
            autoSyncAvailable = canAutoSyncCurrentSubtitle()
            refresh()
        }
    }
    impl.onClose = { dialog.dismiss() }

    @Suppress("DEPRECATION")
    dialog = with(AlertDialog.Builder(this)) {
        setView(impl.buildView(layoutInflater))
        setOnDismissListener {
            restoreState()
            onDismiss()
            reopenDrawerIfNoParentDialog(dialog)
        }
        create()
    }
    refresh()
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = SUB_DELAY_HUD_WIDTH_FRACTION,
            maxWidthDp = SUB_DELAY_HUD_MAX_WIDTH_DP,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            verticalOffsetDp = SUB_DELAY_HUD_TOP_OFFSET_DP,
        ),
    )
    dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    dialog.setOnKeyListener { _, keyCode, event -> handleSubDelayHudKey(keyCode, event) }
    impl.requestInitialFocus()
}

private class SubDelaySyncState(
    var voiceHeardAtMs: Long? = null,
    var textSeenAtMs: Long? = null,
)

private fun MPVActivity.handleSubDelayHudKey(keyCode: Int, event: KeyEvent): Boolean {
    noteScreensaverActivity()
    if (event.action != KeyEvent.ACTION_DOWN) return false
    return when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_SPACE -> {
            if (event.repeatCount == 0) mpvCommandFireAndForget("cycle", "pause")
            true
        }
        KeyEvent.KEYCODE_MEDIA_PLAY -> {
            if (event.repeatCount == 0) mpvSetPropertyAsync("pause", false)
            true
        }
        KeyEvent.KEYCODE_MEDIA_PAUSE -> {
            if (event.repeatCount == 0) mpvSetPropertyAsync("pause", true)
            true
        }
        KeyEvent.KEYCODE_MEDIA_REWIND -> {
            mpvCommandFireAndForget("no-osd", "seek", (-SUB_DELAY_RECHECK_SEEK_SEC).toString(), "relative")
            true
        }
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
            mpvCommandFireAndForget("no-osd", "seek", SUB_DELAY_RECHECK_SEEK_SEC.toString(), "relative")
            true
        }
        else -> false
    }
}

private fun MPVActivity.bindSubDelayAdjustmentActions(
    impl: SubDelayPanelDialog,
    refresh: () -> Unit,
) {
    impl.onPrimaryAdjust = { deltaMs ->
        setPrimarySubDelayMs(
            (currentPrimarySubDelayMs() + deltaMs).coerceIn(
                secondsToDelayMillis(SUB_DELAY_MIN_SEC),
                secondsToDelayMillis(SUB_DELAY_MAX_SEC),
            ),
        )
        refresh()
    }
    impl.onSecondaryAdjust = secondaryAdjust@ { deltaMs ->
        val secondaryDelayMs = currentSecondarySubDelayMs() ?: return@secondaryAdjust
        setSecondarySubDelayMs(
            (secondaryDelayMs + deltaMs).coerceIn(
                secondsToDelayMillis(SUB_DELAY_MIN_SEC),
                secondsToDelayMillis(SUB_DELAY_MAX_SEC),
            ),
        )
        refresh()
    }
}

private fun MPVActivity.bindSubDelayPersistenceActions(
    impl: SubDelayPanelDialog,
    syncState: SubDelaySyncState,
    refresh: () -> Unit,
) {
    impl.onReset = {
        setPrimarySubDelayMs(0L)
        if (psc.secondarySid != -1) setSecondarySubDelayMs(0L)
        syncState.voiceHeardAtMs = null
        syncState.textSeenAtMs = null
        refresh()
    }
    impl.onSaveSeries = {
        saveSeriesSubDelay(currentPrimarySubDelayMs(), currentSecondarySubDelayMs())
        refresh()
    }
    impl.onRemember = {
        saveSubDelayDefaults(currentPrimarySubDelayMs(), currentSecondarySubDelayMs())
        refresh()
    }
    impl.onClearRemembered = {
        val clearedSeries = clearSeriesSubDelay()
        if (!clearedSeries) {
            clearSubDelayDefaults()
        }
        refresh()
    }
}

private fun MPVActivity.bindSubDelaySyncActions(
    impl: SubDelayPanelDialog,
    syncState: SubDelaySyncState,
    refresh: () -> Unit,
) {
    impl.onSyncNow = {
        if (applyOneTapSubStartSync()) {
            syncState.voiceHeardAtMs = null
            syncState.textSeenAtMs = null
        }
        refresh()
    }
    impl.onVoiceHeard = {
        syncState.voiceHeardAtMs = currentSyncTapPositionMs()
        syncState.applyIfReady { voiceMs, textMs -> applySubDelaySync(voiceMs, textMs) }
        refresh()
    }
    impl.onTextSeen = {
        syncState.textSeenAtMs = currentSyncTapPositionMs()
        syncState.applyIfReady { voiceMs, textMs -> applySubDelaySync(voiceMs, textMs) }
        refresh()
    }
}

private fun MPVActivity.currentSyncTapPositionMs(): Long {
    val posSec = mpvGetPropertyDouble("time-pos/full") ?: player.timePos
    return if (posSec != null && posSec.isFinite()) {
        secondsToDelayMillis(posSec)
    } else {
        SystemClock.uptimeMillis()
    }
}

private fun MPVActivity.applyOneTapSubStartSync(): Boolean {
    val subStartSec = mpvGetPropertyDouble("sub-start")
    val timePosSec = mpvGetPropertyDouble("time-pos/full") ?: player.timePos
    val computedMs = if (subStartSec != null && timePosSec != null) {
        computeOneTapSubStartDelayMs(
            timePosSec = timePosSec,
            subStartSec = subStartSec,
            minDelayMs = secondsToDelayMillis(SUB_DELAY_MIN_SEC),
            maxDelayMs = secondsToDelayMillis(SUB_DELAY_MAX_SEC),
        )
    } else {
        null
    }
    if (computedMs == null) {
        showToast(getString(R.string.sub_delay_sync_now), getString(R.string.sub_delay_sync_no_active_line))
        return false
    }
    setPrimarySubDelayMs(computedMs)
    showToast(getString(R.string.sub_delay_sync_now_applied), formatAudioDelayMs(computedMs))
    return true
}

private fun SubDelaySyncState.applyIfReady(applySync: (Long, Long) -> Boolean) {
    val voiceMs = voiceHeardAtMs
    val textMs = textSeenAtMs
    if (voiceMs != null && textMs != null && applySync(voiceMs, textMs)) {
        voiceHeardAtMs = null
        textSeenAtMs = null
    }
}

private fun MPVActivity.applySubDelaySync(
    voiceHeardAtMs: Long?,
    textSeenAtMs: Long?,
): Boolean {
    if (voiceHeardAtMs == null || textSeenAtMs == null) return false
    val adjustedDelayMs = currentPrimarySubDelayMs() + voiceHeardAtMs - textSeenAtMs
    setPrimarySubDelayMs(
        adjustedDelayMs.coerceIn(
            secondsToDelayMillis(SUB_DELAY_MIN_SEC),
            secondsToDelayMillis(SUB_DELAY_MAX_SEC),
        ),
    )
    return true
}

internal fun MPVActivity.updateSubDelayHudPauseState(paused: Boolean) {
    dialogCache.subDelayDialog?.updatePlaybackPaused(paused)
}

internal fun MPVActivity.currentPrimarySubDelayMs(): Long {
    return secondsToDelayMillis(psc.subDelay)
}

internal fun MPVActivity.currentSecondarySubDelayMs(): Long? {
    return if (psc.secondarySid != -1) {
        secondsToDelayMillis(player.secondarySubDelay ?: 0.0)
    } else {
        null
    }
}

internal fun MPVActivity.setPrimarySubDelayMs(delayMs: Long) {
    val seconds = delayMs / MPV_MILLIS_PER_SECOND_DOUBLE
    psc.setSubDelayOptimistic(seconds)
    mpvSetPropertyAsync("file-local-options/sub-delay", seconds)
}

internal fun MPVActivity.setSecondarySubDelayMs(delayMs: Long) {
    mpvSetPropertyAsync("file-local-options/secondary-sub-delay", delayMs / MPV_MILLIS_PER_SECOND_DOUBLE)
}

private fun secondsToDelayMillis(seconds: Double): Long {
    return (seconds * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong()
}
