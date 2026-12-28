package app.mpvnova.player

import android.os.SystemClock
import android.util.Log

internal fun MPVActivity.handleMpvEvent(eventId: Int, endFileReason: Long? = null) {
    when (eventId) {
        MpvEvent.MPV_EVENT_END_FILE -> handleMpvEndFile(endFileReason)
        MpvEvent.MPV_EVENT_SHUTDOWN -> {
            resetChapterCache()
            recordPlaybackDiagnostic("shutdown")
            markPlaybackEnded()
            finishWithResult(
                if (playbackSession.playbackHasStarted) RESULT_OK else RESULT_CANCELED,
                includeTimePos = true,
            )
        }
        MpvEvent.MPV_EVENT_START_FILE -> handleMpvStartFile()
        MpvEvent.MPV_EVENT_FILE_LOADED -> handleMpvFileLoaded()
        MpvEvent.MPV_EVENT_AUDIO_RECONFIG -> handleMpvAudioReconfig()
        MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> handleMpvPlaybackRestart()
    }
    if (eventId in STREAM_LOADING_DONE_EVENTS &&
        !(eventId == MpvEvent.MPV_EVENT_END_FILE && playbackSession.suppressEndFileFinishForReplace)
    )
        clearStreamLoading()
}

private fun MPVActivity.handleMpvAudioReconfig() {
    clearPassthroughPendingIfSettled()
    reconcileAudioPassthroughForCurrentTrack()
    if (shouldScheduleAutoRefreshRateForEvent()) {
        eventUiHandler.post { scheduleAutoRefreshRateMatch() }
    }
}

private fun MPVActivity.handleMpvPlaybackRestart() {
    audioFilters.markAudioFilterTransition(SystemClock.elapsedRealtime())
    // Ignore pre-load time-pos notifications until mpv has applied the requested start position.
    if (!skipSegments.playbackReady) {
        mpvGetPropertyDouble("time-pos/full")?.let { psc.update("time-pos/full", it) }
        skipSegments.playbackReady = true
    }
    if (firstPlaybackRestartMs == 0L) {
        firstPlaybackRestartMs = SystemClock.uptimeMillis()
        eventUiHandler.post { clearOpaqueWindowBackgroundAfterFirstFrame() }
        schedulePlayerPanelPrewarm()
    }
    // First frame from the rebuilt decoder — flush A/V/subs via tiny seek, then unpause.
    decoderFallback.onPlaybackRestart(eventUiHandler)
    // Decoder/AO format is now known (or there is no selected audio track):
    // keep bitstream processing bypassed or restore PCM filters, speed, pitch,
    // video-sync and interpolation.
    clearPassthroughPendingIfSettled()
    reconcileAudioPassthroughForCurrentTrack()
    if (shouldScheduleAutoRefreshRateForEvent()) {
        eventUiHandler.post { scheduleAutoRefreshRateMatch() }
    }
}

private fun MPVActivity.handleMpvEndFile(endFileReason: Long?) {
    skipSegments.cancelOutroEofFinish(eventUiHandler)
    player.trackSnapshot = emptyList()
    player.observedAudioFormat = null
    resetChapterCache()
    // A new external intent that replaced the file stops the outgoing one with an
    // END_FILE. Its progress was saved before switching to the incoming identity.
    val replacedOutgoingFile = synchronized(playbackSession.fileReplacementLock) {
        val replaced = playbackSession.suppressEndFileFinishForReplace
        if (!replaced) {
            playbackSession.clearOnloadQueues()
            capturePlaybackResultSnapshot(updateCompletion = true, endFileReason = endFileReason)
            if (playbackSession.playbackCompletionReached) {
                clearFinishedPositions()
            } else {
                saveResumePosition(playbackSession.resultPositionMs, playbackSession.resultDurationMs)
            }
            recordRecentHistoryProgress(fromEndFile = true)
            playbackSession.lastStartedMpvPath = null
        }
        psc.eof()
        replaced
    }
    updateMediaSession()
    if (!replacedOutgoingFile) {
        restoreWatchLaterResumeAfterLoad()
        markPlaybackEnded()
    }
    if (!replacedOutgoingFile && handleSleepTimerOnEndFile(endFileReason)) {
        return
    }
    if (!replacedOutgoingFile && shouldFinishExternalPlaybackOnEndFile()) {
        Log.v(
            MPV_ACTIVITY_TAG,
            "external-result: finishing on end-file position=${playbackSession.resultPositionMs} " +
                "duration=${playbackSession.resultDurationMs} " +
                "completion=${playbackSession.playbackCompletionReached}"
        )
        finishWithResult(RESULT_OK, includeTimePos = true)
    }
}

private fun MPVActivity.resetSkipSegmentsForStartFile() {
    skipSegments.playbackReady = false
    introDbController.cancel()
    eventUiHandler.post {
        if (!skipSegments.hasExternalSegments) {
            skipSegments.cancelOutroEofFinish(eventUiHandler)
            skipSegments.resetDynamicSegments()
            hideSkipButton()
        }
    }
}

private fun MPVActivity.handleMpvStartFile() {
    player.trackSnapshot = emptyList()
    player.observedAudioFormat = null
    val path = currentMpvPath()
    val restoreDecoderAfterFailure = decoderFallback.onStartFile(path, eventUiHandler, player)
    resetChapterCache()
    resetSkipSegmentsForStartFile()
    psc.update("demuxer-cache-time")
    psc.update("eof-reached", false)
    eventUiHandler.post {
        updatePlaybackBuffer()
        closeOpenSubtitlesSearch(restorePlayback = false)
        releaseOpenSubtitlesPlaybackFiles()
    }
    playbackSession.preloadedTracksApplied = false
    playbackSession.prePlaybackSetupApplied = false
    playbackSession.initialFileLoadApplied = false
    playbackSession.diagnosticAudioTrack = "unavailable"
    recordPlaybackDiagnostic("start-file")
    restoreLocalAutoNextLaunchTitle()
    val startedMpvPath = mpvGetPropertyString("path")?.takeIf { it.isNotBlank() } ?: path
    playbackSession.lastStartedMpvPath = startedMpvPath
    applyNetworkStreamMetadataOnStartFile(startedMpvPath)
    updateRecentSessionOnStartFile(startedMpvPath)
    playbackSession.playbackEnded = false
    playbackSession.recentHistoryEndRecorded = false
    playbackSession.recentHistoryFinishRecorded = false
    playbackSession.jellyfinStartedRef = null
    playbackSession.jellyfinPlaySessionId = null
    playbackSession.jellyfinStoppedSent = false
    playbackSession.lastPeriodicSavedPositionSec = Int.MIN_VALUE
    currentTrackSeriesKey = null
    currentAspectSeriesKey = null
    currentSubDelaySeriesKey = null
    cancelAutoSyncAndCleanupCache()
    resetPlaybackResultState()
    audioFilters.onStartFile(SystemClock.elapsedRealtime())
    controlsOverlayAutoPaused = false
    resetPlaybackSeekState()
    resetAbLoopForFileLoad()
    if (isRefreshRateControllerInitialized) {
        refreshRateController.cancelPendingWork()
        refreshRateController.clearAppliedFps()
    }
    clearFireTvVideoEdgeCrop()
    consumePendingStartFileTitles(path)
    playbackSession.streamOpenLoading = isNetworkStreamPath(path)
    playbackSession.streamCacheLoading = false
    eventUiHandler.post {
        refreshLoadingOverlay()
        updateMetadataDisplay()
        refreshTimeInfoPanelVisibility()
    }
    reconcileDecoderStateForStartFile(path, restoreDecoderAfterFailure)
    // Clear filters/speed/resampling before the new track selects ad_spdif;
    // PCM tracks restore the captured values after format detection.
    prepareAudioPassthroughForFileLoad()
    addAutomaticSubtitleOptions(path)
    runOnloadCommands()
    applyRememberedVideoAdjustments()
    playbackSession.playbackHasStarted = true
}

private fun MPVActivity.reconcileDecoderStateForStartFile(
    path: String?,
    restoreDecoderAfterFailure: Boolean,
) {
    player.onStartFileSurfaceVoReset()
    if (decoderFallback.automaticHi10pFallbackPath != null &&
        decoderFallback.automaticHi10pFallbackPath != path
    ) {
        restoreDecoderAfterAutomaticHi10pFallback()
    } else if (restoreDecoderAfterFailure) {
        player.applyDefaultDecoderForFileLoad()
    }
    applySessionDecoderModeIfNeeded()
    syncSoftwareFallbackCodecSettings()
}

private fun MPVActivity.consumePendingStartFileTitles(path: String?) {
    currentPlayerTitleSource = pendingPlayerTitleSource
    currentItemTitle = pendingItemTitle
    currentFileName = pendingFileName ?: MediaTitleResolver.fileNameFromPathLike(path)
    currentVideoTitle = resolveVideoTitle()
    pendingPlayerTitleSource = null
    pendingItemTitle = null
    pendingFileName = null
}

private fun MPVActivity.runOnloadCommands() {
    // Defer automatically discovered local tracks until the real media loads: a
    // generated playlist can redirect and START_FILE again for the same filename.
    val commands = playbackSession.onloadCommands.filterNot {
        it.firstOrNull() == "sub-add" && it in playbackSession.automaticSubtitleCommands
    }.toTypedArray()
    // Keep launch options through playlist redirects; mpv resets file-local
    // options between the redirecting entry and its actual media target.
    for (command in commands) {
        // A remote subtitle must not block event delivery or replacement intents.
        // mpv cancels these asynchronous sub-add jobs when their file ends.
        mpvCommand(if (command.firstOrNull() == "sub-add") arrayOf("async", *command) else command)
    }
    if (statsLuaMode > 0 && !playbackSession.playbackHasStarted)
        showConfiguredStatsPage()
}

internal fun MPVActivity.handleMpvOnPreloadedHook() = synchronized(playbackSession.fileReplacementLock) {
    if (playbackSession.suppressEndFileFinishForReplace) return@synchronized
    val preserveForwardedSubtitles = playbackSession.preferExternalForwardedSubtitles &&
        playbackSession.onloadCommands.any {
            it.firstOrNull() == "sub-add" && it.getOrNull(2) == "select"
        }
    val localSubtitles = playbackSession.automaticSubtitleCommands.filter {
        it.firstOrNull() == "sub-add"
    }
    playbackSession.automaticSubtitleCommands.clear()
    // Add confined local subtitle files before mpv selects tracks so track selection runs once.
    localSubtitles.forEach { mpvCommand(it) }
    player.trackSnapshot = emptyList()
    applyFileTrackSelections(preserveForwardedSubtitles, preSelect = true)
    probeH264CharacteristicsOnPreload()
    playbackSession.preloadedTracksApplied = true
}

private const val OSD_STATS_PREWARM_CHARS =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.:/%()-_+[],;=|<> \u279C"
private const val OSD_STATS_PREWARM_ASS =
    "{\\r\\an7\\fs8\\bord0.66\\alpha&HFE&}$OSD_STATS_PREWARM_CHARS\\N" +
        "{\\b1}$OSD_STATS_PREWARM_CHARS{\\b0}\\N" +
        "{\\i1}abcdefghijklmnopqrstuvwxyz{\\i0}\\N" +
        "{\\fnmonospace}$OSD_STATS_PREWARM_CHARS{\\fn}\\N" +
        "{\\fs5.28}$OSD_STATS_PREWARM_CHARS"

internal fun MPVActivity.handleMpvOnLoadedHook() = synchronized(playbackSession.fileReplacementLock) {
    if (playbackSession.suppressEndFileFinishForReplace) return@synchronized
    applySeriesAspectRatio()
    applySeriesSubDelay()
    applyRememberedVerticalScale()
    applyRememberedVideoZoom()
    // The loaded hook runs after watch-later loads and before mpv reinitializes the audio chain.
    prepareAudioPassthroughForFileLoad(forceReenter = true)
    refreshAudioFiltersAfterFileLoad()
    applyCustomSubtitleStyleOnFileLoad(preLoad = true)
    // Reconcile sub-pos after watch-later loads so a previously saved controls lift cannot stick.
    applySubPosProperty()
    prewarmStatsOsdOnce()
    playbackSession.prePlaybackSetupApplied = true
}

private fun MPVActivity.prewarmStatsOsdOnce() {
    if (playbackSession.osdPrewarmed || statsLuaMode > 0 || activeStatsPage != 0) return
    val assStart = mpvGetPropertyString("osd-ass-cc/0").orEmpty()
    val assStop = mpvGetPropertyString("osd-ass-cc/1").orEmpty()
    if (assStart.isEmpty() || assStop.isEmpty()) return
    playbackSession.osdPrewarmed = true
    // Warm mpv's lazy OSD libass renderer, stats font faces, and OSD shader before playback starts.
    mpvCommand(arrayOf("show-text", "$assStart$OSD_STATS_PREWARM_ASS$assStop", "1"))
}

private fun MPVActivity.handleMpvFileLoaded() {
    playbackSession.chapterCache.fileLoaded = true
    restoreWatchLaterResumeAfterLoad()
    playbackSession.localAutoNextLaunch = null
    val preserveForwardedSubtitles = playbackSession.preferExternalForwardedSubtitles &&
        playbackSession.onloadCommands.any {
            it.firstOrNull() == "sub-add" && it.getOrNull(2) == "select"
        }
    val localSubtitles = playbackSession.automaticSubtitleCommands.filter {
        it.firstOrNull() == "sub-add"
    }
    playbackSession.clearOnloadQueues()
    if (!playbackSession.preloadedTracksApplied) {
        // Fallback when hooks did not run (e.g. legacy runtime).
        localSubtitles.forEach { mpvCommand(it) }
        applyFileTrackSelections(preserveForwardedSubtitles)
    }
    applyFireTvVideoEdgeCropIfNeeded()
    if (!playbackSession.prePlaybackSetupApplied) {
        applySeriesAspectRatio()
        applySeriesSubDelay()
        applyRememberedVerticalScale()
        applyRememberedVideoZoom()
    }
    val resumedStartPositionMs = playbackSession.pendingStartPositionMs
    guardNearEndStartPosition()
    showResumeToastIfNeeded()
    if (!playbackSession.prePlaybackSetupApplied) {
        refreshAudioFiltersAfterFileLoad()
        applyCustomSubtitleStyleOnFileLoad()
        // Reconcile sub-pos after watch-later loads so a previously saved controls lift cannot stick.
        applySubPosProperty()
    }
    psc.setSidOptimistic(player.sid)
    playbackSession.initialFileLoadApplied = true
    // Warm Hi10P detection off the UI thread so controls-overlay autopause never blocks UI.
    player.isHi10pH264Video()
    scheduleHttpH264InterlacedProbeIfNeeded(currentMpvPath())
    recordRecentHistoryOnFileLoaded(resumedStartPositionMs)
    eventUiHandler.post {
        updateSubtitleControlsPosition()
        refreshCompanionSubtitleStyle()
        refreshSubWidthAssOverrides()
        scheduleIntroDbLookupIfEligible()
        scheduleAutoRefreshRateMatch()
        refreshAllFilterTintsIfVisible()
    }
}

private fun MPVActivity.guardNearEndStartPosition() {
    val startPositionMs = playbackSession.pendingStartPositionMs
    if (startPositionMs <= 0L)
        return
    val fileDurationMs = mpvGetPropertyDouble("duration/full")
        ?.times(MPV_MILLIS_PER_SECOND_DOUBLE)
        ?.toLong() ?: 0L
    if (fileDurationMs > 0L && startPositionMs >= fileDurationMs - RESUME_NEAR_END_MS) {
        Log.v(
            MPV_ACTIVITY_TAG,
            "resume: start position ${startPositionMs}ms is near " +
                "end of ${fileDurationMs}ms, restarting from beginning"
        )
        mpvCommand(arrayOf("seek", "0", "absolute"))
        playbackSession.pendingResumeToastMs = 0L
    }
    playbackSession.pendingStartPositionMs = 0L
}

private fun MPVActivity.showResumeToastIfNeeded() {
    val toastPositionMs = playbackSession.pendingResumeToastMs
    if (toastPositionMs <= 0L)
        return
    val resumedFrom = formatResumeTime(toastPositionMs)
    Log.v(MPV_ACTIVITY_TAG, "resume: showing toast for $resumedFrom")
    playbackSession.pendingResumeToastMs = 0L
    eventUiHandler.post {
        showToast(
            getString(R.string.resume_toast_title),
            getString(R.string.resume_toast_detail, resumedFrom),
            cancel = true,
            durationMs = RESUME_TOAST_DURATION_MS,
        )
    }
}

private fun MPVActivity.refreshAudioFiltersAfterFileLoad() {
    val filterStateChanged = !audioFilters.persistAudioFilters && audioFilters.hasAnyActive()
    if (!audioFilters.persistAudioFilters) {
        audioFilters.resetLevelsToOff()
    }
    rebuildAudioFilters(force = false)
    audioFilters.markAudioFilterTransition(SystemClock.elapsedRealtime())
    if (audioFilters.persistAudioFilters || filterStateChanged) {
        eventUiHandler.post { refreshAllFilterTintsIfVisible() }
    }
    audioFilters.audioFiltersAwaitingPostLoadReconcile = false
}

private fun MPVActivity.clearStreamLoading() {
    if (!playbackSession.streamOpenLoading && !playbackSession.streamCacheLoading) return
    playbackSession.streamOpenLoading = false
    playbackSession.streamCacheLoading = false
    eventUiHandler.post { refreshLoadingOverlay() }
}

private val STREAM_LOADING_DONE_EVENTS = setOf(
    MpvEvent.MPV_EVENT_PLAYBACK_RESTART,
    MpvEvent.MPV_EVENT_END_FILE,
    MpvEvent.MPV_EVENT_SHUTDOWN,
)
