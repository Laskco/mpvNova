package app.mpvnova.player

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import app.mpvnova.player.network.NetworkStreamProxy
import android.util.Log
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager.getDefaultSharedPreferences

internal fun MPVActivity.isPlayingAudioOnly(): Boolean {
    if (!isPlayingAudio)
        return false
    val image = mpvGetPropertyString("current-tracks/video/image")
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
    playbackSession.recentHistoryEndRecorded = false
    playbackSession.recentHistoryFinishRecorded = false
    playbackSession.disableRecentOnPlaylistAdvance = false
    if (origin == null || intent == null) {
        playbackSession.recentLaunchTarget = null
        playbackSession.recentSourceLabel = null
        playbackSession.recentDisplayTitle = null
        playbackSession.recentTreeUri = null
        playbackSession.recentWatchLaterPath = null
        return
    }
    val launchTarget = when (origin) {
        RecentOrigin.OPEN_FOLDER -> intent.data?.toString() ?: filepath
        RecentOrigin.NETWORK -> intent.getStringExtra(EXTRA_RECENT_LAUNCH_TARGET) ?: filepath
        RecentOrigin.STORAGE, RecentOrigin.OPEN_URL -> filepath ?: intent.data?.toString()
    }?.takeIf { it.isNotBlank() }
    playbackSession.recentLaunchTarget = launchTarget
    playbackSession.recentSourceLabel = intent.getStringExtra(EXTRA_RECENT_SOURCE_LABEL)
        ?.takeIf { it.isNotBlank() }
    playbackSession.recentDisplayTitle = intent.getStringExtra(EXTRA_RECENT_DISPLAY_TITLE)
        ?.takeIf { it.isNotBlank() }
    playbackSession.recentTreeUri = intent.getStringExtra(EXTRA_RECENT_TREE_URI)
        ?.takeIf { it.isNotBlank() }
    playbackSession.recentWatchLaterPath = filepath?.takeIf { it.isNotBlank() }
}

internal fun MPVActivity.updateRecentSessionOnStartFile(startedMpvPath: String?) {
    val origin = playbackSession.recentOrigin ?: return
    val newPath = startedMpvPath?.takeIf { it.isNotBlank() } ?: return
    val previousPath = playbackSession.recentWatchLaterPath
    if (previousPath != null && newPath != previousPath) {
        if (playbackSession.disableRecentOnPlaylistAdvance) {
            prepareRecentHistoryFromIntent(null, null)
            return
        }
        if (origin == RecentOrigin.STORAGE || origin == RecentOrigin.OPEN_FOLDER) {
            playbackSession.recentDisplayTitle = null
            playbackSession.recentLaunchTarget = newPath
            playbackSession.recentWatchLaterPath = newPath
        } else if (origin == RecentOrigin.NETWORK) {
            val meta = NetworkStreamProxy.lookupMetadataForProxyUrl(newPath)
            if (meta != null) {
                playbackSession.recentLaunchTarget = meta.networkRef
                playbackSession.recentDisplayTitle = meta.fileName
                playbackSession.recentWatchLaterPath = newPath
                playbackSession.currentResumeSource = newPath
                pendingFileName = meta.fileName
                meta.sidecarSubUrls.forEachIndexed { index, subUrl ->
                    val mode = if (index == 0) "select" else "auto"
                    mpvCommand(arrayOf("async", "sub-add", subUrl, mode))
                }
            }
        }
    }
}

internal fun MPVActivity.recordRecentHistoryOnFileLoaded(resumedStartPositionMs: Long) {
    val origin = playbackSession.recentOrigin ?: return
    updateRecentSessionOnStartFile(currentMpvPath())
    if (playbackSession.recentOrigin == null) return
    val durationMs = currentRecentDurationMs().coerceAtLeast(0L)
    val livePos = currentRecentPositionMs().coerceAtLeast(0L)
    val nearEndRestarted = durationMs > 0L && resumedStartPositionMs >= durationMs - RESUME_NEAR_END_MS
    val positionMs = when {
        !playbackSession.shouldSavePosition -> 0L
        nearEndRestarted -> 0L
        livePos >= RecentHistoryStore.MIN_RESUME_POSITION_MS -> livePos.boundedBy(durationMs)
        resumedStartPositionMs >= RecentHistoryStore.MIN_RESUME_POSITION_MS ->
            resumedStartPositionMs.boundedBy(durationMs)
        else -> 0L
    }
    val preserveExisting = playbackSession.shouldSavePosition && !nearEndRestarted && positionMs == 0L
    val item = buildRecentHistoryItem(origin, positionMs, durationMs) ?: return
    RecentHistoryStore.upsertAsync(
        applicationContext,
        item,
        preserveExistingPositionIfZero = preserveExisting,
    )
}

internal fun MPVActivity.recordRecentHistoryProgress(
    fromEndFile: Boolean,
    allowDuringFinish: Boolean = false,
) {
    val origin = playbackSession.recentOrigin ?: return
    if (playbackSession.shouldSkipRecentHistorySave(fromEndFile, allowDuringFinish)) return
    val rawDurationMs = if (fromEndFile) {
        playbackSession.resultDurationMs.coerceAtLeast(0L)
    } else {
        currentRecentDurationMs().coerceAtLeast(0L)
    }
    val rawPositionMs = if (fromEndFile) {
        playbackSession.resultPositionMs.coerceAtLeast(0L)
    } else {
        currentRecentPositionMs().coerceAtLeast(0L)
    }
    val completed = (fromEndFile && playbackSession.playbackCompletionReached) ||
        (allowDuringFinish && isPlaybackCompleteForResult(rawPositionMs, rawDurationMs))
    val positionMs = resolveRecentHistoryPositionMs(
        completed = completed,
        rawPositionMs = rawPositionMs,
        rawDurationMs = rawDurationMs,
    )
    val item = buildRecentHistoryItem(origin, positionMs, rawDurationMs) ?: return
    if (fromEndFile) {
        playbackSession.recentHistoryEndRecorded = true
    } else if (allowDuringFinish) {
        playbackSession.recentHistoryFinishRecorded = true
    }
    if (completed) {
        RecentHistoryStore.removeAsync(applicationContext, item.id)
    } else {
        RecentHistoryStore.upsertAsync(
            applicationContext,
            item,
            preserveExistingPositionIfZero = false,
        )
    }
}

private fun PlaybackSessionState.shouldSkipRecentHistorySave(
    fromEndFile: Boolean,
    allowDuringFinish: Boolean,
): Boolean {
    if (recentHistoryEndRecorded) return true
    return if (fromEndFile) {
        (!initialFileLoadApplied && resultDurationMs <= 0L) ||
            (recentHistoryFinishRecorded && !playbackCompletionReached)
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
        treeUri = playbackSession.recentTreeUri,
        title = title,
        sourceLabel = sourceLabel,
        containerTag = containerTag,
        positionMs = positionMs,
        durationMs = durationMs,
        lastPlayedAtMs = System.currentTimeMillis(),
        watchLaterKey = watchLaterKey,
    )
}

private fun MPVActivity.currentRecentPositionMs(): Long {
    return mpvGetPropertyDouble("time-pos/full")
        ?.times(MPV_MILLIS_PER_SECOND_DOUBLE)
        ?.toLong()
        ?: psc.position
}

private fun MPVActivity.currentRecentDurationMs(): Long {
    return mpvGetPropertyDouble("duration/full")
        ?.times(MPV_MILLIS_PER_SECOND_DOUBLE)
        ?.toLong()
        ?: psc.duration
}

private fun Long.boundedBy(durationMs: Long): Long =
    if (durationMs > 0L) coerceAtMost(durationMs) else this

internal fun MPVActivity.savePosition(sync: Boolean = true) {
    if (!playbackSession.shouldSavePosition || cachedResumeIdentity() != null) return
    val eofReached = mpvGetPropertyBoolean("eof-reached")
    if (eofReached != true) {
        // Never persist the temporary player-bar subtitle lift into mpv's watch-later config.
        val liftedForControls = subtitleState.subtitleControlsOffsetPercent != 0
        if (liftedForControls) {
            if (!sync) return
            val basePosition = SUB_POSITION_STEPS[subtitleState.subPosLevel]
                .coerceIn(SUB_POSITION_MIN_PERCENT, SUB_POSITION_MAX_PERCENT)
            mpvSetPropertyInt("sub-pos", basePosition)
        }
        mpvCommand(arrayOf("write-watch-later-config"))
        if (liftedForControls && !isFinishing) {
            applySubPosProperty()
        }
    } else {
        Log.d(MPV_ACTIVITY_TAG, "player indicates EOF, not saving watch-later config")
    }
}
