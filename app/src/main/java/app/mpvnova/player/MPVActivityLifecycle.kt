package app.mpvnova.player

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.util.Log
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import app.mpvnova.player.network.NetworkStreamProxy

/** Lifecycle-stage helpers for [MPVActivity] — keeps the override bodies short. */

internal fun MPVActivity.setupRootView() {
    binding = app.mpvnova.player.databinding.PlayerBinding.inflate(layoutInflater)
    setContentView(binding.root)
    isTvUiMode = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
        Configuration.UI_MODE_TYPE_TELEVISION
    hideControls()
}

@Suppress("DEPRECATION")
internal fun MPVActivity.suppressPlayerActivityTransition() {
    window.setWindowAnimations(0)
    overridePendingTransition(0, 0)
}

internal fun MPVActivity.setupImmersiveWindow() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val insetsController = WindowCompat.getInsetsController(window, window.decorView)
    insetsController.systemBarsBehavior =
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    // Drop the PiP icon on devices without the feature (Fire TV, older AOSP), and for external
    // launches where PiP conflicts with the caller's trampoline handoff and traps remote input.
    if (!isPictureInPictureActionAvailable())
        binding.topPiPBtn.visibility = View.GONE
}

internal fun MPVActivity.startPlayerForFile(filepath: String) {
    // Begin DNS/TLS/redirect + 256 KiB header pre-warm in parallel with asset copy and libmpv init.
    prewarmPlaybackPathBeforeInit(intent, filepath)
    // Wait for background asset prefetch if still running before libmpv reads fonts/cacert/scripts.
    Utils.copyAssets(this)
    val initialized = player.initialize(filesDir.path, cacheDir.path) {
        player.addObserver(mpvEventObserver)
        addMpvLogObserver(mpvLogObserver)
        applyInitialAudioFilterDefaults()
    }
    if (!initialized) {
        Log.e(MPV_ACTIVITY_TAG, "Another screen already owns the libmpv runtime")
        showToast(getString(R.string.error_player_already_active))
        finishWithResult(RESULT_CANCELED)
        return
    }
    captureUserBaseAudioFiltersAndApplyInitial()
    applySavedSubFilterDefaults()
    applySavedDelayDefaults()
    prepareLocalAutoNext(filepath)
    prepareStreamLoading(filepath)
    prepareDecoderForFileLoad(filepath)
    applyPreLoadResumePlaybackPolicy()
    val effectivePath = resolvePlaybackPathWithHttpAccelerator(intent, filepath)
    val queuedPrevUrls = validatedNetworkPlaylistUrls(intent, EXTRA_NETWORK_AUTO_PREV_URLS)
    val queuedNextUrls = validatedNetworkPlaylistUrls(intent, EXTRA_NETWORK_AUTO_NEXT_URLS)
    player.playFile(effectivePath, followingPaths = queuedNextUrls, precedingPaths = queuedPrevUrls)
    mediaSession = initMediaSession()
    with(BackgroundPlaybackService) {
        mediaToken = mediaSession?.sessionToken
        thumbnailChanged = { updateMediaSessionNow() }
    }
    setupAudioSessionId()
    audioSession.registerBluetoothAudioDelayWatcher(
        handler = eventUiHandler,
        onBluetoothRouteChanged = { applyBluetoothAudioDelayForRoute() },
        onOutputDevicesChanged = { scheduleAudioPassthroughRouteReconcile(fromHotplug = true) },
    )
    volumeControlStream = STREAM_TYPE
}

private fun MPVActivity.setupAudioSessionId() {
    val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
    audioSession.audioManager = manager
    val audioSessionId = manager.generateAudioSessionId()
    if (audioSessionId != AudioManager.ERROR)
        player.setAudioSessionId(audioSessionId)
    else
        Log.w(MPV_ACTIVITY_TAG, "AudioManager.generateAudioSessionId() returned error")
}

/** onDestroy: drop scheduled callbacks + clear coalescing flags. */
internal fun MPVActivity.cancelAllScheduledWork() {
    cancelTrackListUiRefresh()
    cancelSkipButtonAutoHide()
    skipSegments.onDestroy(eventUiHandler)
    cancelPendingDpadLongClick()
    decoderFallback.onDestroy(eventUiHandler)
    overlayChrome.onDestroy(fadeHandler)
    dialogCache.invalidateAll()
    subtitleState.cancelControlsPositionUpdate(binding.controls)
    playbackSession.onDestroy()
    screensaver.onDestroy(eventUiHandler)
    sleepTimer.onDestroy()
    if (isRefreshRateControllerInitialized) {
        refreshRateController.cancelPendingWork()
    }
    cancelAutoSyncAndCleanupCache()
    pendingPassthroughHotplugReload = false
    eventUiHandler.removeCallbacksAndMessages(null)
    fadeHandler.removeCallbacksAndMessages(null)
    // Self-reposting — if controls are visible at destroy it would otherwise
    // tick (and pin the activity) for the rest of the process lifetime.
    clockHandler.removeCallbacks(clockRunnable)
    stopServiceHandler.removeCallbacks(stopServiceRunnable)
    timePosUiPending = false
    bufferUiPending = false
    metadataUiPending = false
    mediaSessionUpdatePending = false
}

internal fun MPVActivity.validatedNetworkPlaylistUrls(
    sourceIntent: Intent?,
    extraKey: String,
): List<String> {
    if (playbackSession.recentOrigin != RecentOrigin.NETWORK) return emptyList()
    return sourceIntent?.getStringArrayListExtra(extraKey)
        ?.filter { url -> NetworkStreamProxy.lookupMetadataForProxyUrl(url) != null }
        .orEmpty()
}

internal fun MPVActivity.appendNetworkAutoNextQueue(sourceIntent: Intent?) {
    val prevUrls = validatedNetworkPlaylistUrls(sourceIntent, EXTRA_NETWORK_AUTO_PREV_URLS)
    val nextUrls = validatedNetworkPlaylistUrls(sourceIntent, EXTRA_NETWORK_AUTO_NEXT_URLS)
    if (prevUrls.isEmpty() && nextUrls.isEmpty()) return
    queuePlaylistNeighbors(prevUrls, nextUrls)
}

internal fun queuePlaylistNeighbors(
    precedingPaths: List<String>,
    followingPaths: List<String>,
) {
    var insertIndex = 0
    var tailIndex = 1
    precedingPaths.forEach { prevPath ->
        mpvCommand(arrayOf("loadfile", prevPath, "append"))
        mpvCommand(arrayOf("playlist-move", tailIndex.toString(), insertIndex.toString()))
        insertIndex++
        tailIndex++
    }
    followingPaths.forEach { nextPath ->
        mpvCommand(arrayOf("loadfile", nextPath, "append"))
    }
}

/** Clear service state while this player still owns the native runtime. */
internal fun MPVActivity.releaseMediaSession() {
    if (MPVRuntimeOwnership.isOwnedBy(player)) {
        with(BackgroundPlaybackService) {
            mediaToken = null
            thumbnailChanged = null
            thumbnail = null
        }
    }
    mediaSession?.let {
        it.isActive = false
        it.release()
    }
    mediaSession = null
}

internal fun MPVActivity.handleNewIntent(intent: Intent) {
    playbackSession.pendingResumeToastMs = 0L
    playbackSession.newIntentReplace = androidx.preference.PreferenceManager
        .getDefaultSharedPreferences(applicationContext)
        .getBoolean("new_intent_replace", false)
    val filepath = parsePathFromIntent(intent) ?: return
    resetPlaybackResultState()
    val nextResumeSource = resumeSourceFromIntent(intent, filepath)
    val willReplaceCurrentFile =
        activityIsForeground || !didResumeBackgroundPlayback || playbackSession.newIntentReplace
    if (willReplaceCurrentFile) {
        if (!playbackSession.suppressEndFileFinishForReplace) {
            val outgoingPositionMs = currentRecentPositionMs()
            val outgoingDurationMs = currentRecentDurationMs()
            val outgoingComplete = playbackSession.initialFileLoadApplied &&
                isPlaybackCompleteForResult(outgoingPositionMs, outgoingDurationMs)
            if (outgoingComplete) {
                clearFinishedPositions()
            }
            recordRecentHistoryProgress(
                fromEndFile = false,
                allowDuringFinish = true,
                positionMsOverride = outgoingPositionMs,
                durationMsOverride = outgoingDurationMs,
            )
        }
        applyNewIntentReplacement(intent, filepath, nextResumeSource)
        synchronized(playbackSession.fileReplacementLock) {
            prepareRecentHistoryFromIntent(intent, filepath)
        }
    } else {
        playbackSession.onloadCommands.clear()
        playbackSession.disableRecentOnPlaylistAdvance = true
    }

    if (!activityIsForeground && didResumeBackgroundPlayback) {
        applySavedAudioFilterDefaults()
        applySavedSubFilterDefaults()
        applySavedDelayDefaults()
        prepareStreamLoading(filepath)
        if (playbackSession.newIntentReplace) {
            prepareDecoderForFileLoad(filepath)
            loadReplacementFile(intent, filepath)
            showToast(getString(R.string.notice_file_play))
        } else {
            prepareLocalAutoNext(filepath, appending = true)
            val effectivePath = resolvePlaybackPathWithHttpAccelerator(intent, filepath, prewarm = false)
            mpvCommand(arrayOf("loadfile", effectivePath, "append"))
            showToast(getString(R.string.notice_file_appended))
        }
        moveTaskToBack(true)
    } else {
        applySavedAudioFilterDefaults()
        applySavedSubFilterDefaults()
        applySavedDelayDefaults()
        prepareStreamLoading(filepath)
        prepareDecoderForFileLoad(filepath)
        loadReplacementFile(intent, filepath)
    }
}

internal fun MPVActivity.handleConfigurationChanged() {
    binding.controls.updateLayoutParams<MarginLayoutParams> {
        bottomMargin = if (!controlsAtBottom) {
            Utils.convertDp(this@handleConfigurationChanged, FLOATING_CONTROLS_BOTTOM_MARGIN_DP)
        } else {
            0
        }
        leftMargin = if (!controlsAtBottom) {
            Utils.convertDp(
                this@handleConfigurationChanged,
                FLOATING_CONTROLS_SIDE_MARGIN_LANDSCAPE_DP,
            )
        } else {
            0
        }
        rightMargin = leftMargin
    }
    applyPlayerPanelLayout()
    updatePlayerTitleWidth()
    scheduleSubtitleControlsPositionUpdate()
    updateSkipButtonPlacement()
    updateUpdatePromptPlacement()
    binding.outside.post { updatePlayerToastPlacement(animateMove = false) }
}
