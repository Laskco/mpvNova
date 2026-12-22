package app.mpvnova.player

import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import app.mpvnova.player.network.JellyfinPlaybackReporter
import kotlin.math.roundToInt

internal fun MPVActivity.updatePlaybackDuration(durationMs: Long) {
    val duration = (durationMs / MPV_MILLIS_PER_SECOND_FLOAT).roundToInt()
    renderPlayerBarTime(lastDisplayedPlaybackSecond.takeIf { it >= 0 } ?: psc.positionSec, duration)

    val seekbarMax = seekbarProgressFromMillis(durationMs)
    val seekbarMaxChanged = !userIsOperatingSeekbar && binding.playbackSeekbar.max != seekbarMax
    if (seekbarMaxChanged)
        binding.playbackSeekbar.max = seekbarMax
    updatePlaybackBuffer()
    if (duration > 0 && seekbarMaxChanged)
        updateChapterMarkers()
    if (binding.timeInfoPanel.visibility == View.VISIBLE)
        updateClockInfo()
}

internal fun MPVActivity.handlePauseUi(paused: Boolean) {
    if (paused && decoderFallback.hi10pFallbackResumeAfter) return
    updatePlaybackStatus(paused)
    updateSubDelayHudPauseState(paused)
    // Unpause + overlay still up + autopause-eligible → hide overlay.
    // Otherwise the autopause condition we just left would immediately
    // re-apply. Property-driven so it covers every unpause path.
    if (!paused &&
        binding.controls.visibility == View.VISIBLE &&
        shouldAutoPauseForControlsOverlay()) {
        controlsOverlayAutoPaused = false
        hideControlsFade()
    }
    onScreensaverPauseChanged(paused)
    reportJellyfinPauseState(paused)
    if (paused) triggerSilentAppUpdateCheckNow()
}

internal fun MPVActivity.syncJellyfinProgressOrStop(
    networkRef: String,
    positionMs: Long,
    isStop: Boolean,
    completed: Boolean,
) {
    val playSessionId = playbackSession.jellyfinPlaySessionId ?: return
    if (playbackSession.jellyfinStoppedSent) return
    if (isStop) {
        playbackSession.jellyfinStoppedSent = true
        JellyfinPlaybackReporter.reportStoppedAsync(
            context = applicationContext,
            networkRef = networkRef,
            positionMs = positionMs,
            completed = completed,
            playSessionId = playSessionId,
        )
    } else {
        JellyfinPlaybackReporter.reportProgressAsync(
            context = applicationContext,
            networkRef = networkRef,
            positionMs = positionMs,
            isPaused = psc.pause,
            playSessionId = playSessionId,
        )
    }
}

private fun MPVActivity.reportJellyfinPauseState(paused: Boolean) {
    if (!playbackSession.initialFileLoadApplied ||
        playbackSession.playbackEnded ||
        playbackSession.jellyfinStoppedSent
    ) {
        return
    }
    val ref = playbackSession.jellyfinStartedRef ?: return
    val playSessionId = playbackSession.jellyfinPlaySessionId ?: return
    JellyfinPlaybackReporter.reportProgressAsync(
        context = applicationContext,
        networkRef = ref,
        positionMs = psc.position.coerceAtLeast(0L),
        isPaused = paused,
        playSessionId = playSessionId,
    )
}

internal fun MPVActivity.togglePauseFromUser() {
    controlsOverlayAutoPaused = false
    val shouldShowControlsImmediately = !psc.pause && keepControlsVisibleWhilePaused
    // Queue cycle pause asynchronously so a busy libmpv core loop can never stall
    // the UI thread, and rapid double-taps cancel out cleanly in FIFO order.
    mpvCommandFireAndForget("cycle", "pause")
    if (shouldShowControlsImmediately) {
        showControls()
    }
}

internal fun MPVActivity.updatePlaybackStatus(paused: Boolean) {
    val r = if (paused) R.drawable.ic_play_arrow_black_24dp else R.drawable.ic_pause_black_24dp
    if (lastPlayButtonIconRes != r) {
        val drawable = if (paused) {
            cachedPlayDrawable ?: ContextCompat.getDrawable(this, r).also { cachedPlayDrawable = it }
        } else {
            cachedPauseDrawable ?: ContextCompat.getDrawable(this, r).also { cachedPauseDrawable = it }
        }
        binding.playBtn.setImageDrawable(drawable)
        lastPlayButtonIconRes = r
    }

    updatePiPParams()
    if (paused) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (keepControlsVisibleWhilePaused && binding.controls.visibility == View.VISIBLE)
            fadeHandler.removeCallbacks(fadeRunnable)
        else if (keepControlsVisibleWhilePaused && !screensaver.active)
            showControls()
    } else {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (controlsDisplayTimeoutMs > 0L && binding.controls.visibility == View.VISIBLE) {
            fadeHandler.removeCallbacks(fadeRunnable)
            fadeHandler.postDelayed(fadeRunnable, controlsDisplayTimeoutMs)
        }
    }
    refreshTimeInfoPanelVisibility()
    updatePlayerTitleOverlay()
}

internal fun MPVActivity.updateDecoderButton() {
    if (activityIsDestroying || !MpvRuntimeOwnership.isOwnedBy(player)) return
    if (Looper.myLooper() != Looper.getMainLooper()) {
        eventUiHandler.post { updateDecoderButton() }
        return
    }
    val mode = currentDecoderUiMode()
    val activeHwdec = when (mode) {
        MPVView.DECODER_MODE_SW, MPVView.DECODER_MODE_MPV_CONF -> null
        else -> psc.hwdecCurrent.ifBlank { null }
    }
    val requestedHwdec = when {
        mode == MPVView.DECODER_MODE_SW || mode == MPVView.DECODER_MODE_MPV_CONF -> null
        activeHwdec.isNullOrBlank() -> normalizedHwdecOption()
        else -> null
    }
    val hardwareRejected = decoderFallback.gpuNextFallbackState.hardwareDecoderRejected
    val decoderText = when (mode) {
        MPVView.DECODER_MODE_AUTO_SAFE ->
            currentAutoSafeDecoderBadge(activeHwdec, hardwareRejected, requestedHwdec)
        MPVView.DECODER_MODE_HW_PLUS -> hardwareDecoderBadge("HW+", activeHwdec, hardwareRejected)
        MPVView.DECODER_MODE_HW -> hardwareDecoderBadge("HW", activeHwdec, hardwareRejected)
        MPVView.DECODER_MODE_GNEXT,
        MPVView.DECODER_MODE_GNEXT_DIRECT,
        MPVView.DECODER_MODE_SHIELD_H10P ->
            gpuNextDecoderBadge(activeHwdec, hardwareRejected, requestedHwdec)
        MPVView.DECODER_MODE_SW -> "SW"
        MPVView.DECODER_MODE_MPV_CONF -> "CFG"
        else -> "HW"
    }
    binding.cycleDecoderBtn.setTextIfChanged(decoderText)
}

private fun MPVActivity.currentAutoSafeDecoderBadge(
    activeHwdec: String?,
    hardwareRejected: Boolean,
    requestedHwdec: String?,
): String {
    if (player.requestedVideoOutput.trim().lowercase().startsWith(MPV_VIEW_VO_GPU_NEXT))
        return gpuNextDecoderBadge(activeHwdec, hardwareRejected, requestedHwdec)

    val badge = when (activeHwdec?.trim()?.lowercase()) {
        MPV_VIEW_HWDEC_MEDIACODEC -> "HW+"
        MPV_VIEW_HWDEC_MEDIACODEC_COPY -> "HW"
        MPV_VIEW_HWDEC_NONE -> "SW"
        else -> "AUTO"
    }
    return hardwareDecoderBadge(badge, activeHwdec, hardwareRejected)
}

private val HI10P_FALLBACK_OVERRIDDEN_DECODER_MODES = setOf(
    MPVView.DECODER_MODE_HW,
    MPVView.DECODER_MODE_HW_PLUS,
    MPVView.DECODER_MODE_AUTO_SAFE,
    // gpu-next sessions read as G-NEXT (copy). MediaCodec rejects
    // 10-bit H.264 there too, so Hi10P still needs the tuned
    // fallback — otherwise lavc silently software-decodes with
    // standard tuning and the user's fallback choice never applies.
    MPVView.DECODER_MODE_GNEXT,
    MPVView.DECODER_MODE_GNEXT_DIRECT,
)

internal fun MPVActivity.isHi10pFallbackOverridingDecoderMode(mode: String): Boolean {
    return decoderFallback.autoDecoderFallback &&
        isHi10pFallbackDeviceEnabled() &&
        player.isHi10pH264Video() &&
        mode in HI10P_FALLBACK_OVERRIDDEN_DECODER_MODES
}

private fun MPVActivity.shouldApplyHi10pFallback(currentMode: String): Boolean {
    return !decoderFallback.gpuNextFallbackState.rendererFallbackApplied &&
        isHi10pFallbackOverridingDecoderMode(currentMode)
}

private const val HI10P_FALLBACK_RESUME_TIMEOUT_MS = 2_500L

internal fun MPVActivity.clearPendingHi10pFallbackResync(resumePlayback: Boolean = false) {
    decoderFallback.clearPendingResync(eventUiHandler, resumePlayback) {
        mpvSetPropertyBoolean("pause", false)
    }
}

internal fun MPVActivity.handleHi10pFallbackResumeTimeout() {
    decoderFallback.pendingHi10pFallbackResync.set(false)
    decoderFallback.hi10pFallbackSkipResyncSeek = false
    val shouldResume = decoderFallback.hi10pFallbackResumeAfter
    decoderFallback.hi10pFallbackResumeAfter = false
    if (shouldResume && (activityIsForeground || didResumeBackgroundPlayback)) {
        Log.w(MPV_ACTIVITY_TAG, "shield fallback: timed out waiting for restart; resuming")
        mpvSetPropertyBoolean("pause", false)
    }
}

internal fun MPVActivity.handleHi10pFallbackResync() {
    eventUiHandler.removeCallbacks(decoderFallback.hi10pFallbackResumeTimeoutRunnable)
    val skipSeek = decoderFallback.hi10pFallbackSkipResyncSeek
    decoderFallback.hi10pFallbackSkipResyncSeek = false
    val shouldResume = decoderFallback.hi10pFallbackResumeAfter
    decoderFallback.hi10pFallbackResumeAfter = false
    if (!activityIsForeground && !didResumeBackgroundPlayback) return
    if (!skipSeek) {
        val pos = mpvGetPropertyDouble("time-pos/full")
        if (pos != null) {
            Log.v(MPV_ACTIVITY_TAG, "shield fallback: realigning A/V at $pos")
            mpvCommand(arrayOf("seek", pos.toString(), "absolute+exact"))
        }
    }
    if (shouldResume) {
        mpvSetPropertyBoolean("pause", false)
    }
}

private fun MPVActivity.shieldSoftwareFallbackWillReinitVideo(interlaced: Boolean): Boolean {
    val requestedHwdec = normalizedHwdecOption()
    val requestedVo = player.requestedVideoOutput.trim().lowercase()
    val applyCopyTuning = !interlaced &&
        decoderFallback.hi10pFallbackTuning.toHi10pFallbackTuning() == MPVView.SHIELD_DECODER_FALLBACK_COPY
    return requestedHwdec != MPV_VIEW_HWDEC_NONE ||
        requestedVo != MPV_VIEW_VO_GPU_NEXT ||
        applyCopyTuning
}

internal fun MPVActivity.maybeApplyHi10pFallback() {
    if (!decoderFallback.autoDecoderFallback ||
        decoderFallback.gpuNextFallbackState.rendererFallbackApplied ||
        !isHi10pFallbackDeviceEnabled()
    ) {
        return
    }
    if (decoderFallback.sessionDecoderMode == MPVView.DECODER_MODE_MPV_CONF ||
        decoderFallback.sessionDecoderMode == MPVView.DECODER_MODE_SW
    ) {
        return
    }
    if (player.isHi10pFallbackModeActive()) {
        decoderFallback.sessionDecoderMode = null
        syncSoftwareFallbackCodecSettings()
        updateDecoderButton()
        return
    }
    if (!shouldApplyHi10pFallback(player.currentDecoderMode)) return

    // If libmpv already fell back to software decode on gpu-next and default
    // tuning is active, writing hwdec=no mid-playback only triggers UPDATE_HWDEC
    // (VDCTRL_REINIT) mid-GOP without seeking when video_pts is still unset.
    if (player.isAlreadyRunningHi10pDefaultSoftwareFallback(decoderFallback.hi10pFallbackTuning)) {
        player.decoderState.implicitHi10pDefaultSoftwareActive = true
        player.applyNativeDecoderFallbackPolicy(MPVView.DECODER_MODE_SHIELD_H10P)
        decoderFallback.sessionDecoderMode = null
        syncSoftwareFallbackCodecSettings()
        updateDecoderButton()
        return
    }

    applyShieldSoftwareFallbackWithResync(interlaced = false)
}

internal fun MPVActivity.maybeApplyInterlacedFallback() {
    if (!decoderFallback.autoDecoderFallback ||
        decoderFallback.gpuNextFallbackState.rendererFallbackApplied ||
        !decoderFallback.interlacedSoftwareFallbackEnabled ||
        !player.decoderState.videoInterlaced
    ) {
        return
    }
    if (decoderFallback.sessionDecoderMode != null) {
        return
    }
    if (player.isHi10pFallbackModeActive()) {
        return
    }
    val currentMode = player.currentDecoderMode
    if (currentMode !in HI10P_FALLBACK_OVERRIDDEN_DECODER_MODES) return

    val activeHwdec = mpvGetPropertyString("hwdec-current")?.trim()?.lowercase()
    if (activeHwdec == MPV_VIEW_HWDEC_NONE) {
        return
    }

    Log.v(MPV_ACTIVITY_TAG, "shield fallback: interlaced video detected at runtime, switching to G-Next SW")
    applyShieldSoftwareFallbackWithResync(interlaced = true)
}

private fun MPVActivity.applyShieldSoftwareFallbackWithResync(interlaced: Boolean) {
    if (!playbackSession.initialFileLoadApplied) {
        if (interlaced) {
            player.applyInterlacedFallback()
        } else {
            player.applyHi10pFallback(decoderFallback.hi10pFallbackTuning)
        }
        decoderFallback.sessionDecoderMode = null
        decoderFallback.automaticHi10pFallbackPath = currentMpvPath() ?: ""
        syncSoftwareFallbackCodecSettings()
        updateDecoderButton()
        return
    }
    val willReinitVideo = shieldSoftwareFallbackWillReinitVideo(interlaced)
    val canSeek = willReinitVideo && mpvGetPropertyBoolean("seekable") != false
    // seeking == false iff playback_initialized && restart_complete (real frame rendered).
    val hasRenderedFrame = canSeek && mpvGetPropertyBoolean("seeking") == false
    val posBeforeFallback = if (canSeek && !hasRenderedFrame) {
        mpvGetPropertyDouble("time-pos/full")
    } else {
        null
    }
    clearPendingHi10pFallbackResync()
    // Pause around the swap on seekable streams so audio can't drain → no underrun → no drift.
    if (canSeek && player.paused == false) {
        decoderFallback.hi10pFallbackResumeAfter = true
        mpvSetPropertyBoolean("pause", true)
        eventUiHandler.postDelayed(
            decoderFallback.hi10pFallbackResumeTimeoutRunnable,
            HI10P_FALLBACK_RESUME_TIMEOUT_MS,
        )
    }
    val restartsBefore = decoderFallback.playbackRestartCount
    if (interlaced) {
        player.applyInterlacedFallback()
    } else {
        player.applyHi10pFallback(decoderFallback.hi10pFallbackTuning)
    }
    decoderFallback.sessionDecoderMode = null
    decoderFallback.automaticHi10pFallbackPath = currentMpvPath() ?: ""
    syncSoftwareFallbackCodecSettings()
    updateDecoderButton()
    if (!canSeek) return

    scheduleHi10pFallbackResyncAfterSwap(hasRenderedFrame, posBeforeFallback, restartsBefore)
}

private fun MPVActivity.scheduleHi10pFallbackResyncAfterSwap(
    hasRenderedFrame: Boolean,
    posBeforeFallback: Double?,
    restartsBefore: Long,
) {
    if (!hasRenderedFrame) {
        // If UPDATE_HWDEC reinitialized the decoder before frame 0 set video_pts,
        // libmpv skips its internal queue_seek; seek explicitly so the recreated
        // decoder does not wait until the next keyframe.
        decoderFallback.hi10pFallbackSkipResyncSeek = true
        decoderFallback.pendingHi10pFallbackResync.set(true)
        val seekTarget = posBeforeFallback ?: 0.0
        mpvCommand(arrayOf("seek", seekTarget.toString(), "absolute+exact"))
    } else if (decoderFallback.playbackRestartCount != restartsBefore) {
        eventUiHandler.post(decoderFallback.hi10pFallbackResyncRunnable)
    } else {
        decoderFallback.pendingHi10pFallbackResync.set(true)
        if (decoderFallback.playbackRestartCount != restartsBefore &&
            decoderFallback.pendingHi10pFallbackResync.compareAndSet(true, false)
        ) {
            eventUiHandler.post(decoderFallback.hi10pFallbackResyncRunnable)
        }
    }
}

internal fun MPVActivity.applySessionDecoderModeIfNeeded() {
    val sessionMode = decoderFallback.sessionDecoderMode
    val mode = sessionMode ?: if (!decoderFallback.autoDecoderFallback) {
        normalizedPreferredDecoderMode(decoderFallback.preferredDecoderMode)
    } else {
        null
    }
    if (mode == null) {
        return
    } else if (mode == MPVView.DECODER_MODE_MPV_CONF && sessionMode == null) {
        updateDecoderButton()
    } else {
        player.applyDecoderMode(mode)
        updateDecoderButton()
    }
}

// Top-level (not an MPVActivity extension): MPVView's startup options need it too.
internal fun isNvidiaShieldDevice(): Boolean {
    return Build.MANUFACTURER.contains("NVIDIA", ignoreCase = true) ||
            Build.MODEL.contains("SHIELD", ignoreCase = true) ||
            Build.PRODUCT.contains("shield", ignoreCase = true)
}

internal fun MPVActivity.updateSpeedButton() {
    val speed = psc.speed
    if (speed == lastDisplayedSpeed)
        return
    lastDisplayedSpeed = speed
    binding.cycleSpeedBtn.setTextIfChanged(getString(R.string.ui_speed, speed))
    if (binding.timeInfoPanel.visibility == View.VISIBLE)
        updateClockInfo(force = true)
}
