package app.mpvnova.player

import android.util.Log
import android.view.Display
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import java.util.Locale

private const val AFR_SETTLE_DEBOUNCE_MS = 180L
private const val AFR_ACTUAL_RATE_SYNC_DELAY_MS = 1500L
private const val AFR_TOAST_DURATION_MS = 2200L
private const val AFR_MIN_FPS = 15.0
private const val AFR_MAX_FPS = 120.5

internal fun MPVActivity.autoRefreshRateModeDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val mode = prefs.autoRefreshRateMode()
    val base = getString(mode.compactLabelRes)
    if (mode == AutoRefreshRateMode.OFF) return base
    val hz = runCatching { ContextCompat.getDisplayOrDefault(this).mode.refreshRate }.getOrNull()
        ?.takeIf { it > 0f } ?: return base
    return "$base · ${formatRefreshRateHz(hz)}"
}

internal fun MPVActivity.autoRefreshRateDelayDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return formatRefreshRateDelayLabel(this, prefs.autoRefreshRateDelayMs())
}

internal fun MPVActivity.pickAutoRefreshRateMode() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val current = prefs.autoRefreshRateMode()
    val seamlessSupported = isSeamlessRefreshRateSupported()
    val choices = AutoRefreshRateMode.entries.map { mode ->
        val detail = if (mode == AutoRefreshRateMode.SEAMLESS && !seamlessSupported) {
            getString(R.string.afr_mode_seamless_requires_android12)
        } else {
            getString(mode.detailRes)
        }
        PlayerPanelChoice(
            value = mode.prefValue,
            title = getString(mode.titleRes),
            detail = detail,
        )
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_video,
        titleRes = R.string.pref_auto_refresh_rate_title,
        summaryRes = R.string.pref_auto_refresh_rate_summary,
        choices = choices,
        selectedValue = current.prefValue,
        dismissOnSelection = true,
    ) { value ->
        if (value == AutoRefreshRateMode.SEAMLESS.prefValue && !seamlessSupported) {
            showToast(getString(R.string.afr_mode_seamless_requires_android12))
            return@openPlayerChoicePanel
        }
        prefs.edit().putString(PREF_AUTO_REFRESH_RATE_MODE, value).apply()
        val updated = prefs.autoRefreshRateMode()
        if (updated != current) {
            restoreDisplayRefreshRate(
                updateMpvOverride = updated == AutoRefreshRateMode.OFF,
                resumeIfPausedForSwitch = true,
            )
        }
        if (updated != AutoRefreshRateMode.OFF) {
            refreshRateController.clearAppliedFps()
            scheduleAutoRefreshRateMatch(immediate = true)
        }
        refreshAllFilterTints()
        refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
        showToast(getString(R.string.pref_auto_refresh_rate_title), getString(updated.compactLabelRes))
    }
}

internal fun MPVActivity.pickAutoRefreshRateDelay() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val current = prefs.autoRefreshRateDelayMs()
    val choices = AUTO_REFRESH_RATE_DELAY_OPTIONS_MS.map { delayMs ->
        PlayerPanelChoice(
            value = delayMs.toString(),
            title = formatRefreshRateDelayLabel(this, delayMs),
            detail = if (delayMs == 0) {
                getString(R.string.afr_delay_off_detail)
            } else {
                getString(R.string.afr_delay_pause_detail)
            },
        )
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_video,
        titleRes = R.string.pref_auto_refresh_rate_delay_title,
        summaryRes = R.string.pref_auto_refresh_rate_delay_summary,
        choices = choices,
        selectedValue = current.toString(),
        dismissOnSelection = true,
    ) { value ->
        val delayMs = value.toIntOrNull() ?: DEFAULT_AUTO_REFRESH_RATE_DELAY_MS
        prefs.edit().putInt(PREF_AUTO_REFRESH_RATE_DELAY_MS, delayMs).apply()
        refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
        showToast(
            getString(R.string.pref_auto_refresh_rate_delay_title),
            formatRefreshRateDelayLabel(this, delayMs),
        )
    }
}

private fun MPVActivity.canApplyAutoRefreshRate(): Boolean =
    !activityIsDestroying && !isFinishing && activityIsForeground && !inPictureInPicture()

internal fun MPVActivity.shouldScheduleAutoRefreshRateForEvent(): Boolean {
    if (!canApplyAutoRefreshRate()) return false
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    if (prefs.autoRefreshRateMode() == AutoRefreshRateMode.OFF) return false
    return !isRefreshRateControllerInitialized || !refreshRateController.isStableForVideo(psc.vid)
}

internal fun MPVActivity.scheduleAutoRefreshRateMatch(immediate: Boolean = false) {
    if (!canApplyAutoRefreshRate()) return
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    if (prefs.autoRefreshRateMode() == AutoRefreshRateMode.OFF) return
    val delay = if (immediate) 0L else AFR_SETTLE_DEBOUNCE_MS
    refreshRateController.scheduleApply(delay) {
        applyAutoRefreshRateForCurrentVideo()
    }
}

internal fun MPVActivity.cancelRefreshRateAutoResume() {
    if (isRefreshRateControllerInitialized) {
        refreshRateController.cancelAutoResume()
    }
}

internal fun MPVActivity.resetRefreshRateForStartFile() {
    if (!isRefreshRateControllerInitialized) return
    refreshRateController.cancelPendingWork(
        resumeIfPaused = if (!activityIsDestroying && !isFinishing && activityIsForeground) {
            { mpvSetPropertyBoolean("pause", false) }
        } else {
            null
        },
    )
    refreshRateController.clearAppliedFps()
}

internal fun MPVActivity.applyAutoRefreshRateForCurrentVideo() {
    if (!canApplyAutoRefreshRate()) return
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val mode = prefs.autoRefreshRateMode()
    if (mode == AutoRefreshRateMode.OFF) return
    val vid = psc.vid
    if (vid == -1 || isPlayingAudioOnly()) {
        restoreDisplayRefreshRate(updateMpvOverride = true, resumeIfPausedForSwitch = true)
        return
    }
    val resolved = resolveVideoContentFps() ?: return
    if (refreshRateController.shouldSkipRedundantFps(resolved.fps, vid, resolved.fromContainerFps)) return

    val display = runCatching { ContextCompat.getDisplayOrDefault(this) }.getOrNull() ?: return
    refreshRateController.registerListener(display.displayId, display.mode.refreshRate)

    if (mode == AutoRefreshRateMode.SEAMLESS) {
        if (refreshRateController.applySeamlessSurfaceFrameRate(player.holder?.surface, resolved.fps.toFloat())) {
            refreshRateController.recordAppliedFps(resolved.fps, vid, resolved.fromContainerFps)
            updateMpvDisplayFpsOverride(display.mode.refreshRate)
            refreshRateController.scheduleSyncActualDisplayRate(AFR_ACTUAL_RATE_SYNC_DELAY_MS) {
                syncMpvDisplayFpsFromActiveDisplay()
            }
        }
        return
    }
    refreshRateController.recordAppliedFps(resolved.fps, vid, resolved.fromContainerFps)
    switchDisplayModeForVideo(display, resolved.fps, prefs.autoRefreshRateDelayMs())
}

private fun MPVActivity.switchDisplayModeForVideo(
    display: Display,
    contentFps: Double,
    switchDelayMs: Int,
) {
    refreshRateController.clearSurfaceFrameRate(player.holder?.surface)
    val currentMode = display.mode
    val targetMode = selectBestDisplayMode(currentMode, display.supportedModes, contentFps)
    if (targetMode == null || targetMode.modeId == currentMode.modeId) {
        updateMpvDisplayFpsOverride(currentMode.refreshRate)
        return
    }

    Log.i(
        MPV_ACTIVITY_TAG,
        "AFR: switching display mode ${currentMode.modeId} (${currentMode.refreshRate} Hz) -> " +
            "${targetMode.modeId} (${targetMode.refreshRate} Hz) for ${formatRefreshRateHz(contentFps.toFloat())}",
    )
    pauseBrieflyForDisplaySwitchIfNeeded(switchDelayMs)

    // Use only preferredDisplayModeId here: calling Surface.setFrameRate on mpv's active
    // EGL/Vulkan SurfaceView alongside a mode switch causes double pacing/glitches on Android 11 TVs.
    val attrs = window.attributes
    attrs.preferredDisplayModeId = targetMode.modeId
    window.attributes = attrs
    refreshRateController.isModeSwitched = true
    refreshRateController.switchToastPending = true
    // Wait for onDisplayChanged to confirm the real HDMI refresh rate before updating mpv's
    // display-fps-override, with a delayed fallback read in case the driver omits the callback.
    val fallbackDelayMs = maxOf(AFR_ACTUAL_RATE_SYNC_DELAY_MS, switchDelayMs.toLong())
    refreshRateController.scheduleSyncActualDisplayRate(fallbackDelayMs) {
        syncMpvDisplayFpsFromActiveDisplay()
    }
    refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
}

private fun MPVActivity.pauseBrieflyForDisplaySwitchIfNeeded(switchDelayMs: Int) {
    if (switchDelayMs <= 0 || psc.pause || playbackSession.playbackEnded) return
    refreshRateController.schedulePauseResumeForSwitch(
        delayMs = switchDelayMs,
        pauseNow = { mpvSetPropertyBoolean("pause", true) },
        resumeAfterDelay = {
            if (!activityIsDestroying && !isFinishing && activityIsForeground && !playbackSession.playbackEnded) {
                mpvSetPropertyBoolean("pause", false)
            }
        },
    )
}

internal fun MPVActivity.pauseDisplayRefreshRate(
    updateMpvOverride: Boolean,
    resumeIfPausedForSwitch: Boolean,
) {
    if (!isRefreshRateControllerInitialized) return
    restoreDisplayRefreshRate(
        updateMpvOverride = updateMpvOverride,
        resumeIfPausedForSwitch = resumeIfPausedForSwitch,
    )
    refreshRateController.unregisterListener()
}

internal fun MPVActivity.restoreDisplayRefreshRate(
    updateMpvOverride: Boolean = false,
    resumeIfPausedForSwitch: Boolean = false,
) {
    if (!isRefreshRateControllerInitialized) return
    refreshRateController.cancelPendingWork(
        resumeIfPaused = if (resumeIfPausedForSwitch) {
            { mpvSetPropertyBoolean("pause", false) }
        } else {
            null
        },
    )
    refreshRateController.clearAppliedFps()
    val clearedSurfaceRate = refreshRateController.clearSurfaceFrameRate(player.holder?.surface)
    var modeRestored = false
    if (refreshRateController.isModeSwitched || window.attributes.preferredDisplayModeId != 0) {
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId != 0) {
            attrs.preferredDisplayModeId = 0
            window.attributes = attrs
        }
        refreshRateController.isModeSwitched = false
        modeRestored = true
    }
    if ((modeRestored || clearedSurfaceRate) && updateMpvOverride && !activityIsDestroying) {
        refreshRateController.scheduleSyncActualDisplayRate(AFR_ACTUAL_RATE_SYNC_DELAY_MS) {
            syncMpvDisplayFpsFromActiveDisplay()
        }
    }
}

internal fun MPVActivity.onDisplayRefreshRateChanged(hz: Float) {
    if (activityIsDestroying || isFinishing || !activityIsForeground) return
    refreshRateController.cancelSyncActualDisplayRate()
    updateMpvDisplayFpsOverride(hz)
    maybeShowConfirmedRefreshRateToast(hz)
    refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
}

private fun MPVActivity.syncMpvDisplayFpsFromActiveDisplay() {
    if (activityIsDestroying || isFinishing || !activityIsForeground) return
    val hz = runCatching { ContextCompat.getDisplayOrDefault(this).mode.refreshRate }.getOrNull()
    if (hz != null && hz > 0f) {
        updateMpvDisplayFpsOverride(hz)
        maybeShowConfirmedRefreshRateToast(hz)
        refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
    }
}

private fun MPVActivity.maybeShowConfirmedRefreshRateToast(hz: Float) {
    if (!refreshRateController.switchToastPending) return
    refreshRateController.switchToastPending = false
    if (inPictureInPicture()) return
    showToast(
        getString(R.string.afr_switched_toast_title),
        formatRefreshRateHz(hz),
        cancel = true,
        durationMs = AFR_TOAST_DURATION_MS,
    )
}

private fun MPVActivity.updateMpvDisplayFpsOverride(hz: Float) {
    if (hz <= 0f || activityIsDestroying) return
    if (isRefreshRateControllerInitialized && !refreshRateController.shouldUpdateMpvDisplayFps(hz)) return
    setRuntimeOption("display-fps-override", hz.toString())
}

private data class ResolvedVideoFps(
    val fps: Double,
    val fromContainerFps: Boolean,
)

private fun MPVActivity.resolveVideoContentFps(): ResolvedVideoFps? {
    val containerFps = mpvGetPropertyDouble("container-fps")
        ?.takeIf { it.isFinite() && it in AFR_MIN_FPS..AFR_MAX_FPS }
    if (containerFps != null) return ResolvedVideoFps(containerFps, fromContainerFps = true)
    val estimatedFps = mpvGetPropertyDouble("estimated-vf-fps")
        ?.takeIf { it.isFinite() && it in AFR_MIN_FPS..AFR_MAX_FPS }
        ?: return null
    return ResolvedVideoFps(estimatedFps, fromContainerFps = false)
}

internal fun formatRefreshRateHz(hz: Float): String {
    val rounded = kotlin.math.round(hz * 100f) / 100f
    return if (rounded % 1f == 0f) {
        String.format(Locale.US, "%.0f Hz", rounded)
    } else {
        String.format(Locale.US, "%.2f Hz", rounded)
    }
}
