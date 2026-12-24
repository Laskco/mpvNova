package app.mpvnova.player

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import app.mpvnova.player.network.JellyfinPlaybackReporter
import app.mpvnova.player.network.NetworkProtocol
import app.mpvnova.player.network.NetworkStreamProxy
import java.util.UUID
import android.util.Log
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager.getDefaultSharedPreferences

internal const val EXTRA_KEEP_NETWORK_PROGRESS = "app.mpvnova.player.extra.KEEP_NETWORK_PROGRESS"

internal fun MPVActivity.isPlayingAudioOnly(): Boolean {
    if (!isPlayingAudio)
        return false
    val image = psc.videoIsImage
    return image.isNullOrEmpty() || image == "yes"
}

internal fun MPVActivity.shouldBackground(): Boolean {
    if (isFinishing) // about to exit?
        return false
    return when (backgroundPlayMode) {
        "always" -> true
        "audio-only" -> isPlayingAudioOnly()
        else -> false // "never"
    }
}

internal fun MPVActivity.tryStartForegroundService(intent: Intent): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.w(MPV_ACTIVITY_TAG, e)
            return false
        }
    } else {
        ContextCompat.startForegroundService(this, intent)
    }
    return true
}

internal fun MPVActivity.readSettings() {
    val prefs = getDefaultSharedPreferences(applicationContext)
    val values = prefs.all
    val getString: (String, Int) -> String = { key, defaultRes ->
        prefs.getString(key, null) ?: resources.getString(defaultRes)
    }

    readPlaybackSettings(prefs, values, getString)
    playerUiCustomization = PlayerUiCustomizationStore.read(values)
    readAudioFilterSettings(prefs)
    audioFilters.clampLevels()
    readSubFilterSettings(prefs)
    subtitleState.clampFilterLevels()
    readSubtitleStyleSettings(values)
    player.applyNetworkSettings()
}

private const val SETTINGS_WRITE_DEBOUNCE_MS = 250L

internal fun MPVActivity.writeSettings() {
    settingsWriteDirty = true
    eventUiHandler.removeCallbacks(writeSettingsRunnable)
    eventUiHandler.postDelayed(writeSettingsRunnable, SETTINGS_WRITE_DEBOUNCE_MS)
}

internal fun MPVActivity.writeSettingsNow(force: Boolean = false) {
    eventUiHandler.removeCallbacks(writeSettingsRunnable)
    if (!force && !settingsWriteDirty) return
    settingsWriteDirty = false
    val prefs = getDefaultSharedPreferences(applicationContext)

    with (prefs.edit()) {
        putBoolean("use_time_remaining", useTimeRemaining)
        putBoolean("persist_audio_filters", audioFilters.persistAudioFilters)
        putBoolean("alternative_audio_filters", audioFilters.alternativeAudioFilters)
        putInt("audio_filters_schema_version", AUDIO_FILTERS_SCHEMA_VERSION)
        putBoolean("voice_boost_on", persistedAudioFilterEnabled(isVoiceBoostOn()))
        putInt("voice_boost_level", persistedAudioFilterLevel(audioFilters.voiceBoostLevel))
        putInt("volume_boost_db", persistedAudioFilterLevel(audioFilters.volumeBoostDb))
        putBoolean("night_mode_on", persistedAudioFilterEnabled(isNightModeOn()))
        putInt("night_mode_level", persistedAudioFilterLevel(audioFilters.nightModeLevel))
        putBoolean("downmix_on", persistedAudioFilterEnabled(isDownmixOn()))
        putInt("downmix_level", persistedAudioFilterLevel(audioFilters.downmixLevel))

        putBoolean("persist_sub_filters", subtitleState.persistSubFilters)
        putInt(
            "sub_scale_level",
            persistedSubFilterLevel(subtitleState.subScaleLevel, DEFAULT_SUB_SCALE_INDEX)
        )
        putInt("sub_scale_steps_version", SUB_SCALE_STEPS_VERSION)
        putInt(
            "sub_pos_pct",
            persistedSubPositionLevel(
                SUB_POSITION_STEPS[subtitleState.subPosLevel],
                DEFAULT_SUB_POSITION_PERCENT
            )
        )
        putInt(
            "secondary_sub_pos_pct",
            persistedSubPositionLevel(
                SUB_POSITION_STEPS[subtitleState.secondaryPosLevel],
                DEFAULT_SECONDARY_SUB_POSITION_PERCENT
            )
        )
        putInt(
            "sub_width_pct",
            persistedSubPositionLevel(
                SUB_WIDTH_STEPS[subtitleState.subWidthLevel],
                DEFAULT_SUB_WIDTH_PERCENT
            )
        )
        apply()
    }
}

internal fun MPVActivity.flushPendingSettingsWrites(forceSettings: Boolean = false) {
    writeSettingsNow(force = forceSettings)
    writeSubtitleStyleSettingsNow()
}

internal fun MPVActivity.onPeriodicSaveTick() {
    val currentSec = psc.positionSec
    if (!psc.pause || currentSec != playbackSession.lastPeriodicSavedPositionSec) {
        // Both writes no-op when there's nothing to save.
        savePosition(sync = false)
        saveResumePosition()
        recordRecentHistoryProgress(fromEndFile = false)
        playbackSession.lastPeriodicSavedPositionSec = currentSec
    }
}

internal fun MPVActivity.prepareRecentHistoryFromIntent(intent: Intent?, filepath: String?) {
    val isExternalLaunch = intent == null ||
        intent.getBooleanExtra(EXTRA_EXTERNAL_PLAYER_RESULT, false) ||
        callingActivity?.className == ExternalPlayerActivity::class.java.name
    val origin = if (isExternalLaunch) {
        null
    } else {
        RecentOrigin.fromWireValue(intent.getStringExtra(EXTRA_RECENT_ORIGIN))
    }
    playbackSession.recentOrigin = origin
    playbackSession.keepNetworkProgress =
        (origin == RecentOrigin.NETWORK || origin == RecentOrigin.STORAGE) &&
        intent?.getBooleanExtra(EXTRA_KEEP_NETWORK_PROGRESS, false) == true
    playbackSession.recentHistoryEndRecorded = false
    playbackSession.recentHistoryFinishRecorded = false
    playbackSession.disableRecentOnPlaylistAdvance = false
    if (origin == null || intent == null) {
        playbackSession.recentLaunchTarget = null
        playbackSession.recentSourceLabel = null
        playbackSession.recentDisplayTitle = null
        playbackSession.recentWatchLaterPath = null
        return
    }
    val launchTarget = when (origin) {
        RecentOrigin.NETWORK -> intent.getStringExtra(EXTRA_RECENT_LAUNCH_TARGET) ?: filepath
        RecentOrigin.STORAGE, RecentOrigin.OPEN_URL -> filepath ?: intent.data?.toString()
    }?.takeIf { it.isNotBlank() }
    playbackSession.recentLaunchTarget = launchTarget
    playbackSession.recentSourceLabel = intent.getStringExtra(EXTRA_RECENT_SOURCE_LABEL)
        ?.takeIf { it.isNotBlank() }
    playbackSession.recentDisplayTitle = intent.getStringExtra(EXTRA_RECENT_DISPLAY_TITLE)
        ?.takeIf { it.isNotBlank() }
    playbackSession.recentWatchLaterPath = filepath?.takeIf { it.isNotBlank() }
}

internal fun MPVActivity.applyNetworkStreamMetadataOnStartFile(startedMpvPath: String?) =
    synchronized(playbackSession.fileReplacementLock) {
        val newPath = startedMpvPath?.takeIf { it.isNotBlank() } ?: return@synchronized
        val meta = NetworkStreamProxy.lookupMetadataForProxyUrl(newPath) ?: return@synchronized
        val isNewNetworkItem = playbackSession.currentResumeSource != null &&
            playbackSession.currentResumeSource != newPath
        if (isNewNetworkItem || pendingFileName.isNullOrBlank()) {
            pendingFileName = meta.fileName
        }
        if (isNewNetworkItem) {
            playbackSession.keepNetworkProgress = false
            playbackSession.currentResumeSource = newPath
            applyNetworkAutoNextResumePosition()
        }
        if (meta.sidecarSubUrls.isNotEmpty()) {
            val existingSubUrls = playbackSession.onloadCommands
                .filter { it.firstOrNull() == "sub-add" }
                .mapNotNull { it.getOrNull(1) }
                .toHashSet()
            val hasSelectedSub = playbackSession.onloadCommands.any {
                it.firstOrNull() == "sub-add" && it.getOrNull(2) == "select"
            }
            meta.sidecarSubUrls.forEachIndexed { index, subUrl ->
                if (subUrl !in existingSubUrls) {
                    val mode = if (index == 0 && !hasSelectedSub) "select" else "auto"
                    playbackSession.onloadCommands.add(arrayOf("sub-add", subUrl, mode))
                    existingSubUrls.add(subUrl)
                }
            }
        }
    }

internal fun MPVActivity.updateRecentSessionOnStartFile(startedMpvPath: String?) =
    synchronized(playbackSession.fileReplacementLock) {
        val origin = playbackSession.recentOrigin ?: return@synchronized
        val newPath = startedMpvPath?.takeIf { it.isNotBlank() } ?: return@synchronized
        val previousPath = playbackSession.recentWatchLaterPath
        if (previousPath != null && newPath != previousPath) {
            if (playbackSession.disableRecentOnPlaylistAdvance) {
                prepareRecentHistoryFromIntent(null, null)
                return@synchronized
            }
            if (origin == RecentOrigin.STORAGE) {
                playbackSession.keepNetworkProgress = false
                playbackSession.explicitStartFromBeginning = false
                playbackSession.recentDisplayTitle = null
                playbackSession.recentLaunchTarget = newPath
                playbackSession.recentWatchLaterPath = newPath
            } else if (origin == RecentOrigin.NETWORK) {
                val meta = NetworkStreamProxy.lookupMetadataForProxyUrl(newPath)
                if (meta != null) {
                    playbackSession.recentLaunchTarget = meta.networkRef
                    playbackSession.recentDisplayTitle = meta.fileName
                    playbackSession.recentWatchLaterPath = newPath
                }
            }
        }
    }

internal fun MPVActivity.recordRecentHistoryOnFileLoaded(resumedStartPositionMs: Long) =
    synchronized(playbackSession.fileReplacementLock) {
        val origin = playbackSession.recentOrigin ?: return@synchronized
        updateRecentSessionOnStartFile(currentMpvPath())
        if (playbackSession.recentOrigin == null || playbackSession.keepNetworkProgress) {
            playbackSession.explicitStartFromBeginning = false
            return@synchronized
        }
        val durationMs = currentRecentDurationMs().coerceAtLeast(0L)
        val livePos = currentRecentPositionMs().coerceAtLeast(0L)
        val nearEndRestarted = durationMs > 0L && resumedStartPositionMs >= durationMs - RESUME_NEAR_END_MS
        val explicitFromStart = playbackSession.explicitStartFromBeginning
        playbackSession.explicitStartFromBeginning = false
        val positionMs = when {
            !playbackSession.shouldSavePosition -> 0L
            nearEndRestarted || explicitFromStart -> 0L
            livePos >= RecentHistoryStore.MIN_RESUME_POSITION_MS -> livePos.boundedBy(durationMs)
            resumedStartPositionMs >= RecentHistoryStore.MIN_RESUME_POSITION_MS ->
                resumedStartPositionMs.boundedBy(durationMs)
            else -> 0L
        }
        val preserveExisting = playbackSession.shouldSavePosition &&
            !nearEndRestarted &&
            !explicitFromStart &&
            positionMs == 0L
        val item = buildRecentHistoryItem(origin, positionMs, durationMs) ?: return@synchronized
        RecentHistoryStore.upsertAsync(
            applicationContext,
            item,
            preserveExistingPositionIfZero = preserveExisting,
        )
        if (positionMs >= RecentHistoryStore.MIN_RESUME_POSITION_MS) {
            WatchedStatusStore.recordProgressAsync(applicationContext, item, completed = false)
        }
        if (origin == RecentOrigin.NETWORK &&
            NetworkStreamProxy.isProtocolForRef(item.launchTarget, NetworkProtocol.JELLYFIN)
        ) {
            if (playbackSession.jellyfinStartedRef != item.launchTarget) {
                val playSessionId = UUID.randomUUID().toString()
                playbackSession.jellyfinPlaySessionId = playSessionId
                playbackSession.jellyfinStartedRef = item.launchTarget
                playbackSession.jellyfinStoppedSent = false
                JellyfinPlaybackReporter.reportStartAsync(
                    context = applicationContext,
                    networkRef = item.launchTarget,
                    positionMs = positionMs,
                    isPaused = psc.pause,
                    playSessionId = playSessionId,
                )
            }
        }
    }

internal fun MPVActivity.recordRecentHistoryProgress(
    fromEndFile: Boolean,
    allowDuringFinish: Boolean = false,
    positionMsOverride: Long? = null,
    durationMsOverride: Long? = null,
) = synchronized(playbackSession.fileReplacementLock) {
    val origin = playbackSession.recentOrigin ?: return@synchronized
    if (playbackSession.shouldSkipRecentHistorySave(fromEndFile, allowDuringFinish)) return@synchronized
    val rawDurationMs = when {
        durationMsOverride != null -> durationMsOverride.coerceAtLeast(0L)
        fromEndFile -> playbackSession.resultDurationMs.coerceAtLeast(0L)
        allowDuringFinish -> currentRecentDurationMs().coerceAtLeast(0L)
        else -> psc.duration.coerceAtLeast(0L)
    }
    val rawPositionMs = when {
        positionMsOverride != null -> positionMsOverride.coerceAtLeast(0L)
        fromEndFile -> playbackSession.resultPositionMs.coerceAtLeast(0L)
        allowDuringFinish -> currentRecentPositionMs().coerceAtLeast(0L)
        else -> psc.position.coerceAtLeast(0L)
    }
    val completed = (fromEndFile && playbackSession.playbackCompletionReached) ||
        (allowDuringFinish && isPlaybackCompleteForResult(rawPositionMs, rawDurationMs))
    val positionMs = resolveRecentHistoryPositionMs(
        completed = completed,
        rawPositionMs = rawPositionMs,
        rawDurationMs = rawDurationMs,
    )
    val item = buildRecentHistoryItem(origin, positionMs, rawDurationMs) ?: return@synchronized
    if (fromEndFile) {
        playbackSession.recentHistoryEndRecorded = true
    } else if (allowDuringFinish) {
        playbackSession.recentHistoryFinishRecorded = true
    }
    if (completed && origin != RecentOrigin.OPEN_URL) {
        RecentHistoryStore.removeAsync(applicationContext, item.id)
    } else {
        RecentHistoryStore.upsertAsync(
            applicationContext,
            item,
            preserveExistingPositionIfZero = false,
        )
    }
    WatchedStatusStore.recordProgressAsync(applicationContext, item, completed = completed)
    if (origin == RecentOrigin.NETWORK) {
        syncJellyfinProgressOrStop(
            networkRef = item.launchTarget,
            positionMs = rawPositionMs.coerceAtLeast(0L),
            isStop = fromEndFile || allowDuringFinish,
            completed = completed,
        )
    }
}

private fun PlaybackSessionState.shouldSkipRecentHistorySave(
    fromEndFile: Boolean,
    allowDuringFinish: Boolean,
): Boolean {
    if (keepNetworkProgress || recentHistoryEndRecorded) return true
    return if (fromEndFile) {
        !initialFileLoadApplied || (recentHistoryFinishRecorded && !playbackCompletionReached)
    } else {
        val blockedByFinish = !allowDuringFinish && playbackEnded
        !initialFileLoadApplied || blockedByFinish || recentHistoryFinishRecorded
    }
}

private fun MPVActivity.resolveRecentHistoryPositionMs(
    completed: Boolean,
    rawPositionMs: Long,
    rawDurationMs: Long,
): Long = when {
    completed || !playbackSession.shouldSavePosition -> 0L
    rawPositionMs < RecentHistoryStore.MIN_RESUME_POSITION_MS -> 0L
    else -> rawPositionMs.boundedBy(rawDurationMs)
}

private fun MPVActivity.buildRecentHistoryItem(
    origin: RecentOrigin,
    positionMs: Long,
    durationMs: Long,
): RecentHistoryItem? {
    val mpvPath = playbackSession.lastStartedMpvPath?.takeIf { it.isNotBlank() }
        ?: playbackSession.recentWatchLaterPath
        ?: currentMpvPath()
    val launchTarget = playbackSession.recentLaunchTarget?.takeIf { it.isNotBlank() }
        ?: mpvPath
        ?: return null
    val title = playbackSession.recentDisplayTitle?.takeIf { it.isNotBlank() }
        ?: currentVideoTitle?.takeIf { it.isNotBlank() }
        ?: MediaTitleResolver.resolve(
            itemTitle = currentItemTitle,
            mediaTitle = psc.meta.mediaTitle,
            fileName = currentFileName ?: MediaTitleResolver.fileNameFromPathLike(launchTarget),
            isStream = isNetworkStreamPath(launchTarget),
        )
        ?: Utils.fileBasename(launchTarget).ifBlank { launchTarget }
    val sourceLabel = playbackSession.recentSourceLabel?.takeIf { it.isNotBlank() }
        ?: recentDefaultSourceLabel(origin, launchTarget)
    val containerTag = recentContainerTag(origin, mpvPath ?: launchTarget)
    val watchLaterKey = RecentHistoryStore.watchLaterKeyForPath(mpvPath ?: launchTarget)
    return RecentHistoryItem(
        id = launchTarget,
        origin = origin,
        launchTarget = launchTarget,
        title = title,
        sourceLabel = sourceLabel,
        containerTag = containerTag,
        positionMs = positionMs,
        durationMs = durationMs,
        lastPlayedAtMs = System.currentTimeMillis(),
        watchLaterKey = watchLaterKey,
    )
}

internal fun MPVActivity.currentRecentPositionMs(): Long {
    return mpvGetPropertyDouble("time-pos/full")
        ?.times(MPV_MILLIS_PER_SECOND_DOUBLE)
        ?.toLong()
        ?: psc.position
}

internal fun MPVActivity.currentRecentDurationMs(): Long {
    return mpvGetPropertyDouble("duration/full")
        ?.times(MPV_MILLIS_PER_SECOND_DOUBLE)
        ?.toLong()
        ?: psc.duration
}

private fun Long.boundedBy(durationMs: Long): Long =
    if (durationMs > 0L) coerceAtMost(durationMs) else this

internal fun MPVActivity.savePosition(sync: Boolean = true) {
    if (playbackSession.keepNetworkProgress) return
    if (!playbackSession.shouldSavePosition || cachedResumeIdentity() != null) return
    val eofReached = if (sync) mpvGetPropertyBoolean("eof-reached") == true else psc.eofReached
    if (!eofReached) {
        // Never persist the temporary player-bar subtitle lift into mpv's watch-later config.
        val liftedForControls = subtitleState.subtitleControlsOffsetPercent != 0
        if (liftedForControls) {
            if (!sync) return
            val basePosition = SUB_POSITION_STEPS[subtitleState.subPosLevel]
                .coerceIn(SUB_POSITION_MIN_PERCENT, SUB_POSITION_MAX_PERCENT)
            mpvSetPropertyInt("sub-pos", basePosition)
        }
        if (sync) {
            mpvCommand(arrayOf("write-watch-later-config"))
        } else {
            mpvCommandFireAndForget("write-watch-later-config")
        }
        if (liftedForControls && !isFinishing) {
            applySubPosProperty()
        }
    } else {
        Log.d(MPV_ACTIVITY_TAG, "player indicates EOF, not saving watch-later config")
    }
}
