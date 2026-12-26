package app.mpvnova.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.preference.PreferenceManager
import kotlin.math.ceil

private const val PREF_SLEEP_TIMER_ACTION = "sleep_timer_action"
private const val SLEEP_ACTION_PAUSE = "pause"
private const val SLEEP_ACTION_EXIT = "exit"
private const val SLEEP_CHOICE_OFF = "off"
private const val SLEEP_CHOICE_EXTEND_15 = "extend_15"
private const val SLEEP_CHOICE_END_OF_VIDEO = "end_of_video"
private const val SLEEP_CHOICE_TOGGLE_ACTION = "toggle_action"
private const val MILLIS_PER_MINUTE = 60_000L
private const val WARNING_BEFORE_END_MS = 60_000L
private const val EXTEND_MINUTES = 15
private val SLEEP_TIMER_PRESET_MINUTES = intArrayOf(15, 30, 45, 60, 90, 120)

internal enum class SleepTimerMode { OFF, TIMED, END_OF_VIDEO }

internal class SleepTimerState {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    var mode: SleepTimerMode = SleepTimerMode.OFF
        private set
    @Volatile
    var endUptimeMs: Long = 0L
        private set
    @Volatile
    var savedKeepOpen: String? = null

    private var warningRunnable: Runnable? = null
    private var fireRunnable: Runnable? = null

    val isActive: Boolean
        get() = mode != SleepTimerMode.OFF

    fun remainingMinutes(): Int {
        if (mode != SleepTimerMode.TIMED) return 0
        val remainingMs = (endUptimeMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        return ceil(remainingMs / MILLIS_PER_MINUTE.toDouble()).toInt().coerceAtLeast(1)
    }

    @Synchronized
    fun startTimed(
        durationMs: Long,
        onWarning: () -> Unit,
        onFire: () -> Unit,
    ) {
        clearLocked()
        mode = SleepTimerMode.TIMED
        endUptimeMs = SystemClock.uptimeMillis() + durationMs
        if (durationMs > WARNING_BEFORE_END_MS) {
            val warn = Runnable { onWarning() }
            warningRunnable = warn
            handler.postDelayed(warn, durationMs - WARNING_BEFORE_END_MS)
        }
        val fire = Runnable {
            synchronized(this) { clearLocked() }
            onFire()
        }
        fireRunnable = fire
        handler.postDelayed(fire, durationMs)
    }

    @Synchronized
    fun startEndOfVideo() {
        clearLocked()
        mode = SleepTimerMode.END_OF_VIDEO
    }

    @Synchronized
    fun clear() {
        clearLocked()
    }

    private fun clearLocked() {
        warningRunnable?.let(handler::removeCallbacks)
        fireRunnable?.let(handler::removeCallbacks)
        warningRunnable = null
        fireRunnable = null
        mode = SleepTimerMode.OFF
        endUptimeMs = 0L
    }

    fun onDestroy() {
        clear()
        savedKeepOpen = null
    }
}

internal fun MPVActivity.isSleepTimerActive(): Boolean = sleepTimer.isActive

internal fun MPVActivity.sleepTimerDrawerValue(): String = when (sleepTimer.mode) {
    SleepTimerMode.OFF -> getString(R.string.status_off)
    SleepTimerMode.END_OF_VIDEO -> getString(R.string.sleep_timer_end_of_video_short)
    SleepTimerMode.TIMED -> getString(R.string.sleep_timer_remaining_minutes, sleepTimer.remainingMinutes())
}

private fun MPVActivity.isSleepTimerExitAction(): Boolean {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return prefs.getString(PREF_SLEEP_TIMER_ACTION, SLEEP_ACTION_PAUSE) == SLEEP_ACTION_EXIT
}

internal fun MPVActivity.openSleepTimerDialog() {
    val selected = when (sleepTimer.mode) {
        SleepTimerMode.OFF -> SLEEP_CHOICE_OFF
        SleepTimerMode.END_OF_VIDEO -> SLEEP_CHOICE_END_OF_VIDEO
        SleepTimerMode.TIMED -> ""
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_playback,
        titleRes = R.string.sleep_timer_title,
        summaryRes = R.string.sleep_timer_summary,
        choices = buildSleepTimerChoices(),
        selectedValue = selected,
        dismissOnSelection = true,
        suppressDrawerReopenFor = { it == SLEEP_CHOICE_TOGGLE_ACTION },
    ) { value ->
        handleSleepTimerChoice(value)
    }
}

private fun MPVActivity.buildSleepTimerChoices(): List<PlayerPanelChoice> {
    val actionLabel = getString(
        if (isSleepTimerExitAction()) R.string.sleep_timer_action_exit else R.string.sleep_timer_action_pause,
    )
    return buildList {
        if (sleepTimer.mode == SleepTimerMode.TIMED) {
            val detail = getString(
                R.string.sleep_timer_remaining_detail,
                sleepTimer.remainingMinutes(),
                actionLabel,
            )
            add(PlayerPanelChoice(SLEEP_CHOICE_EXTEND_15, getString(R.string.sleep_timer_extend_15), detail))
        }
        add(
            PlayerPanelChoice(
                SLEEP_CHOICE_OFF,
                getString(R.string.status_off),
                getString(R.string.sleep_timer_off_detail),
            ),
        )
        SLEEP_TIMER_PRESET_MINUTES.forEach { minutes ->
            add(
                PlayerPanelChoice(
                    minutes.toString(),
                    getString(R.string.sleep_timer_minutes_option, minutes),
                    actionLabel,
                ),
            )
        }
        add(
            PlayerPanelChoice(
                SLEEP_CHOICE_END_OF_VIDEO,
                getString(R.string.sleep_timer_end_of_video),
                getString(R.string.sleep_timer_end_of_video_detail, actionLabel),
            ),
        )
        add(
            PlayerPanelChoice(
                SLEEP_CHOICE_TOGGLE_ACTION,
                getString(R.string.sleep_timer_action_toggle_title, actionLabel),
                getString(R.string.sleep_timer_action_toggle_detail),
            ),
        )
    }
}

private fun MPVActivity.handleSleepTimerChoice(value: String) {
    when (value) {
        SLEEP_CHOICE_OFF -> {
            clearSleepTimerAndRestoreKeepOpen()
            refreshAllFilterTints()
            refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
            showToast(getString(R.string.sleep_timer_title), getString(R.string.status_off))
        }
        SLEEP_CHOICE_EXTEND_15 -> {
            val remainingMs = (sleepTimer.endUptimeMs - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            startTimedSleepTimer(remainingMs + EXTEND_MINUTES * MILLIS_PER_MINUTE)
        }
        SLEEP_CHOICE_END_OF_VIDEO -> {
            enableEndOfVideoSleepTimer()
            refreshAllFilterTints()
            refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
            showToast(getString(R.string.sleep_timer_title), getString(R.string.sleep_timer_end_of_video))
        }
        SLEEP_CHOICE_TOGGLE_ACTION -> {
            val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            val next = if (isSleepTimerExitAction()) SLEEP_ACTION_PAUSE else SLEEP_ACTION_EXIT
            prefs.edit().putString(PREF_SLEEP_TIMER_ACTION, next).apply()
            val label = getString(
                if (next == SLEEP_ACTION_EXIT) R.string.sleep_timer_action_exit else R.string.sleep_timer_action_pause,
            )
            showToast(getString(R.string.sleep_timer_title), label)
            openSleepTimerDialog()
        }
        else -> {
            val minutes = value.toIntOrNull() ?: return
            startTimedSleepTimer(minutes * MILLIS_PER_MINUTE)
        }
    }
}

private fun MPVActivity.enableEndOfVideoSleepTimer() {
    if (sleepTimer.savedKeepOpen == null) {
        val baseline = overlayChrome.keepOpenSavedValue
            ?: psc.keepOpen.takeIf { it.isNotBlank() }
            ?: mpvGetPropertyString("keep-open")?.takeIf { it.isNotBlank() }
            ?: "no"
        sleepTimer.savedKeepOpen = baseline
    }
    // keep-open=always pauses cleanly on the final frame before advancing playlists or quitting.
    mpvSetPropertyString("keep-open", "always")
    sleepTimer.startEndOfVideo()
}

private fun MPVActivity.clearSleepTimerAndRestoreKeepOpen() {
    sleepTimer.clear()
    restoreKeepOpenIfSaved()
}

private fun MPVActivity.restoreKeepOpenIfSaved() {
    val previous = sleepTimer.savedKeepOpen ?: return
    sleepTimer.savedKeepOpen = null
    if (activityIsDestroying) return
    if (overlayChrome.keepOpenDialogDepth > 0) {
        overlayChrome.keepOpenSavedValue = previous
        mpvSetPropertyString("keep-open", "yes")
    } else {
        mpvSetPropertyString("keep-open", previous)
    }
}

private fun MPVActivity.startTimedSleepTimer(durationMs: Long) {
    restoreKeepOpenIfSaved()
    sleepTimer.startTimed(
        durationMs = durationMs,
        onWarning = {
            if (!activityIsDestroying && !isFinishing) {
                showToast(getString(R.string.sleep_timer_title), getString(R.string.sleep_timer_one_min_warning))
            }
        },
        onFire = { triggerSleepTimerAction() },
    )
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    showToast(
        getString(R.string.sleep_timer_title),
        getString(R.string.sleep_timer_remaining_minutes, sleepTimer.remainingMinutes()),
    )
}

internal fun MPVActivity.onSleepTimerEofReached(eofReached: Boolean) {
    if (!eofReached || sleepTimer.mode != SleepTimerMode.END_OF_VIDEO) return
    val exitAction = isSleepTimerExitAction()
    clearSleepTimerAndRestoreKeepOpen()
    runOnUiThread {
        if (activityIsDestroying || isFinishing) return@runOnUiThread
        cancelRefreshRateAutoResume()
        refreshAllFilterTints()
        refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
        if (exitAction) {
            finishFromSleepTimer("sleep-timer-eof")
        } else {
            showToast(getString(R.string.sleep_timer_title), getString(R.string.sleep_timer_paused))
        }
    }
}

internal fun MPVActivity.handleSleepTimerOnEndFile(endFileReason: Long?): Boolean {
    if (sleepTimer.mode != SleepTimerMode.END_OF_VIDEO) return false
    if (endFileReason != END_REASON_EOF) return false
    val exitAction = isSleepTimerExitAction()
    clearSleepTimerAndRestoreKeepOpen()
    if (exitAction) {
        mpvSetPropertyBoolean("pause", true)
        mpvCommand(arrayOf("stop"))
        runOnUiThread {
            if (!activityIsDestroying && !isFinishing) {
                finishFromSleepTimer("sleep-timer-eof")
            }
        }
        return true
    }
    return false
}

private fun MPVActivity.triggerSleepTimerAction() {
    if (activityIsDestroying || isFinishing) return
    cancelRefreshRateAutoResume()
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    if (isSleepTimerExitAction()) {
        finishFromSleepTimer("sleep-timer")
    } else {
        mpvSetPropertyBoolean("pause", true)
        showToast(getString(R.string.sleep_timer_title), getString(R.string.sleep_timer_paused))
    }
}

private fun MPVActivity.finishFromSleepTimer(source: String) {
    recordPlaybackDiagnostic("quit-request source=$source")
    if (!activityIsForeground && playbackSession.initialFileLoadApplied) {
        val exitPositionMs = currentRecentPositionMs()
        val exitDurationMs = currentRecentDurationMs()
        if (isPlaybackCompleteForResult(exitPositionMs, exitDurationMs)) {
            clearFinishedPositions()
        } else {
            savePosition()
            saveResumePosition()
        }
        recordRecentHistoryProgress(
            fromEndFile = false,
            allowDuringFinish = true,
            positionMsOverride = exitPositionMs,
            durationMsOverride = exitDurationMs,
        )
        capturePlaybackResultSnapshot(updateCompletion = true)
        mpvCommand(arrayOf("stop"))
    }
    showToast(getString(R.string.sleep_timer_title), getString(R.string.sleep_timer_exiting))
    finishWithResult(RESULT_OK, includeTimePos = true)
}
