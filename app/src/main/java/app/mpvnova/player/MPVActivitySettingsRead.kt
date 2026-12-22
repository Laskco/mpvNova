package app.mpvnova.player

import android.content.SharedPreferences
import kotlin.math.abs

internal fun MPVActivity.readPlaybackSettings(
    prefs: SharedPreferences,
    values: Map<String, *>,
    getString: (String, Int) -> String
) {
    val statsMode = prefs.getString("stats_mode", "") ?: ""
    statsFPS = statsMode == "native_fps"
    statsLuaMode = if (statsMode.startsWith("lua")) {
        statsMode.removePrefix("lua").toIntOrNull() ?: 0
    } else {
        0
    }
    backgroundPlayMode = getString("background_play", R.string.pref_background_play_default)
    noUIPauseMode = getString("no_ui_pause", R.string.pref_no_ui_pause_default)
    val nextSavePosition = prefs.getBoolean("save_position", true)
    val savePositionChanged = nextSavePosition != playbackSession.shouldSavePosition
    playbackSession.shouldSavePosition = nextSavePosition
    if (savePositionChanged && MpvRuntimeOwnership.isOwnedBy(player)) {
        applyPreLoadResumePlaybackPolicy()
    }
    skipSegments.modes = readSegmentSkipModes(values)
    skipSegments.introDbEnabled = prefs.getBoolean(PREF_INTRODB_LOCAL_NETWORK, true)
    skipSegments.syncHasActiveSegments()
    skipSegments.buttonDisplayMode = SkipButtonDisplayMode.fromPref(prefs.getString("skip_button_display", "segment"))
    seekStepMs = readSeekStepSeconds(prefs) * MILLIS_PER_SECOND_LONG
    seekKeysUseInputConf = prefs.getBoolean("seek_keys_use_inputconf", false)
    playbackSession.preferExternalForwardedSubtitles =
        prefs.getBoolean(PREF_PREFER_EXTERNAL_FORWARDED_SUBTITLES, false)
    readDelayDefaults(prefs)
    val nextFastSeek = prefs.getBoolean("fast_seek_enabled", false)
    if (MpvRuntimeOwnership.isOwnedBy(player) && nextFastSeek != fastSeekEnabled) {
        applyFastSeek(nextFastSeek)
    } else {
        fastSeekEnabled = nextFastSeek
    }
    readScreensaverSettings(prefs)
    readPlayerUiSettings(prefs, values)
    remoteNextChapterKeyCode = remoteButtonKeyCode(prefs.getString(
        PREF_REMOTE_NEXT_CHAPTER_BUTTON,
        REMOTE_BUTTON_DISABLED
    ))
    readVideoAdjustmentAndBrightnessSettings(prefs)
    useTimeRemaining = prefs.getBoolean("use_time_remaining", false)
    audioSession.ignoreAudioFocus = prefs.getBoolean("ignore_audio_focus", false)
    playbackSession.playlistExitWarning = prefs.getBoolean("playlist_exit_warning", true)
    playbackSession.newIntentReplace = prefs.getBoolean("new_intent_replace", false)
    readDecoderSettings(prefs)
    autoPauseControlsOverlayEnabled = prefs.getBoolean("autopause_controls_overlay", false)
    autoPauseHi10pEnabled = prefs.autoPauseHi10pEnabled()
}

private fun MPVActivity.readDecoderSettings(prefs: SharedPreferences) {
    decoderFallback.autoDecoderFallback = prefs.getBoolean("decoder_auto_fallback", true)
    decoderFallback.hi10pFallbackEnabled = prefs.hi10pFallbackEnabled()
    decoderFallback.hi10pFallbackTuning = prefs.getString(
        "shield_decoder_fallback",
        MPVView.SHIELD_DECODER_FALLBACK_DEFAULT,
    ).toHi10pFallbackTuning()
    decoderFallback.mpeg2SoftwareFallbackEnabled = prefs.mpeg2SoftwareFallbackEnabled()
    decoderFallback.mpeg4SoftwareFallbackEnabled = prefs.mpeg4SoftwareFallbackEnabled()
    decoderFallback.interlacedSoftwareFallbackEnabled = prefs.interlacedSoftwareFallbackEnabled()
    decoderFallback.preferredDecoderMode = prefs.getString("preferred_decoder_mode", "") ?: ""
    if (MpvRuntimeOwnership.isOwnedBy(player)) {
        syncSoftwareFallbackCodecSettings()
    }
}

private fun MPVActivity.readDelayDefaults(prefs: SharedPreferences) {
    audioSession.savedAudioDelayMs = prefs.getLong(PREF_AUDIO_DELAY_MS, 0L)
    audioSession.savedSubDelayMs = prefs.getLong(PREF_SUB_DELAY_MS, 0L)
    audioSession.savedSecondarySubDelayMs = prefs.getLong(PREF_SECONDARY_SUB_DELAY_MS, 0L)
    audioSession.bluetoothAudioDelayMs = prefs.getLong(PREF_BLUETOOTH_AUDIO_DELAY_MS, 0L)
}

private fun readSeekStepSeconds(prefs: SharedPreferences): Long {
    return (
        prefs.getString("seek_step_seconds", SEEK_STEP_DEFAULT_SEC.toString())?.toLongOrNull()
            ?: SEEK_STEP_DEFAULT_SEC.toLong()
        ).coerceIn(SEEK_STEP_MIN_SEC.toLong(), SEEK_STEP_MAX_SEC.toLong())
}

private const val SCREENSAVER_DEFAULT_SECONDS = "600"

private fun readScreensaverTimeoutMs(prefs: SharedPreferences): Long {
    val seconds = prefs.getString("screensaver_timeout", SCREENSAVER_DEFAULT_SECONDS)?.toLongOrNull()
        ?: SCREENSAVER_DEFAULT_SECONDS.toLong()
    return seconds.coerceAtLeast(0L) * MILLIS_PER_SECOND_LONG
}

private fun MPVActivity.readVideoAdjustmentAndBrightnessSettings(prefs: SharedPreferences) {
    videoAdjustments.rememberPlayerScreenBrightness = prefs.getBoolean("remember_player_screen_brightness", false)
    videoAdjustments.playerScreenBrightnessActive = videoAdjustments.rememberPlayerScreenBrightness
    videoAdjustments.playerScreenBrightnessPercent = prefs.getInt(
        "player_screen_brightness_percent",
        DEFAULT_PLAYER_SCREEN_BRIGHTNESS_PERCENT
    ).coerceIn(MIN_PLAYER_SCREEN_BRIGHTNESS_PERCENT, MAX_PLAYER_SCREEN_BRIGHTNESS_PERCENT)
    videoAdjustments.readAdjustments(
        getRemember = { key -> prefs.getBoolean(key, false) },
        getValue = { key -> prefs.getInt(key, VIDEO_ADJUSTMENT_DEFAULT_INT) },
    )
    val storedVideoFilterPreset = prefs.getString(
        PREF_VIDEO_FILTER_PRESET,
        VideoFilterPreset.NONE.prefValue,
    ) ?: VideoFilterPreset.NONE.prefValue
    videoAdjustments.videoFilterPresetId = when {
        !prefs.contains(PREF_VIDEO_FILTER_PRESET) &&
            VIDEO_FILTER_ADJUSTMENTS.any { prefs.getBoolean(it.rememberKey, false) } ->
            VIDEO_FILTER_PRESET_CUSTOM
        VideoFilterPreset.fromPref(storedVideoFilterPreset) != null -> storedVideoFilterPreset
        storedVideoFilterPreset == VIDEO_FILTER_PRESET_CUSTOM -> VIDEO_FILTER_PRESET_CUSTOM
        else -> VideoFilterPreset.NONE.prefValue
    }
}

private fun MPVActivity.readScreensaverSettings(prefs: SharedPreferences) {
    screensaver.timeoutMs = readScreensaverTimeoutMs(prefs)
    screensaver.mode = ScreensaverMode.fromPref(prefs.getString("screensaver_mode", "dim"))
}

internal fun MPVActivity.readAudioFilterSettings(prefs: SharedPreferences) {
    audioFilters.persistAudioFilters = prefs.getBoolean("persist_audio_filters", false)
    val storedSchema = prefs.getInt("audio_filters_schema_version", 1)
    if (storedSchema < AUDIO_FILTERS_SCHEMA_VERSION) {
        migrateLegacyAudioFilterSettings(prefs)
    }
    audioFilters.voiceBoostLevel = persistedAudioLevel(
        prefs,
        levelKey = "voice_boost_level",
        legacyToggleKey = "voice_boost_on",
        legacyEnabledLevel = 1,
    )
    audioFilters.volumeBoostDb = if (audioFilters.persistAudioFilters) {
        nearestVolumeBoostStep(prefs.getInt("volume_boost_db", 0))
    } else {
        0
    }
    audioFilters.nightModeLevel = persistedAudioLevel(
        prefs,
        levelKey = "night_mode_level",
        legacyToggleKey = "night_mode_on",
        legacyEnabledLevel = NIGHT_MODE_DRC_LEVEL,
    )
    audioFilters.downmixLevel = persistedAudioLevel(
        prefs,
        levelKey = "downmix_level",
        legacyToggleKey = "downmix_on",
        legacyEnabledLevel = DOWNMIX_BALANCED_LEVEL,
    )
}

private fun migrateLegacyAudioFilterSettings(prefs: SharedPreferences) {
    val persist = prefs.getBoolean("persist_audio_filters", false)
    val oldVoice = readLegacyLevel(prefs, "voice_boost_level", "voice_boost_on", legacyEnabled = 2)
    val newVoice = migrateLegacyVoiceLevel(oldVoice)
    val newVolume = nearestVolumeBoostStep(prefs.getInt("volume_boost_db", 0))
    val oldNight = readLegacyLevel(prefs, "night_mode_level", "night_mode_on", legacyEnabled = 1)
    val oldNorm = readLegacyLevel(prefs, "audio_norm_level", "audio_norm_on", legacyEnabled = 2)
    val newNight = migrateLegacyDynamicsLevel(oldNight, oldNorm)
    val oldDownmix = readLegacyLevel(prefs, "downmix_level", "downmix_on", legacyEnabled = 1)
    val oldCenter = readLegacyLevel(prefs, "center_boost_level", "center_boost_on", legacyEnabled = 1)
    val newDownmix = migrateLegacyDownmixLevel(oldDownmix, oldCenter)

    with(prefs.edit()) {
        putInt("audio_filters_schema_version", AUDIO_FILTERS_SCHEMA_VERSION)
        if (persist) {
            putInt("voice_boost_level", newVoice)
            putBoolean("voice_boost_on", newVoice > 0)
            putInt("volume_boost_db", newVolume)
            putInt("night_mode_level", newNight)
            putBoolean("night_mode_on", newNight > 0)
            putInt("downmix_level", newDownmix)
            putBoolean("downmix_on", newDownmix > 0)
        }
        remove("audio_norm_on")
        remove("audio_norm_level")
        remove("center_boost_on")
        remove("center_boost_level")
        apply()
    }
}

private fun readLegacyLevel(
    prefs: SharedPreferences,
    levelKey: String,
    toggleKey: String,
    legacyEnabled: Int,
): Int = when {
    prefs.contains(levelKey) -> prefs.getInt(levelKey, 0)
    prefs.getBoolean(toggleKey, false) -> legacyEnabled
    else -> 0
}

@Suppress("MagicNumber")
private fun migrateLegacyVoiceLevel(oldLevel: Int): Int = when {
    oldLevel <= 0 -> 0
    oldLevel <= 2 -> 1
    oldLevel <= 4 -> 2
    else -> 3
}

@Suppress("MagicNumber")
private fun migrateLegacyDynamicsLevel(oldNightLevel: Int, oldAudioNormLevel: Int): Int = when {
    oldNightLevel == 1 -> NIGHT_MODE_DRC_LEVEL
    oldNightLevel == 2 -> NIGHT_MODE_DRC_PLUS_LEVEL
    oldNightLevel >= 3 -> NIGHT_MODE_DRC_VOICE_LEVEL
    oldAudioNormLevel > 0 -> NIGHT_MODE_LEVELER_LEVEL
    else -> NIGHT_MODE_OFF_LEVEL
}

@Suppress("MagicNumber")
private fun migrateLegacyDownmixLevel(oldDownmixLevel: Int, oldCenterBoostLevel: Int): Int = when {
    oldDownmixLevel in 1..2 -> DOWNMIX_BALANCED_LEVEL
    oldDownmixLevel in 3..4 -> DOWNMIX_DIALOGUE_LEVEL
    oldDownmixLevel >= 5 -> DOWNMIX_STRONG_CENTER_LEVEL
    oldCenterBoostLevel > 0 -> DOWNMIX_MAX_CENTER_LEVEL
    else -> 0
}

internal fun MPVActivity.persistedAudioLevel(
    prefs: SharedPreferences,
    levelKey: String,
    legacyToggleKey: String,
    legacyEnabledLevel: Int = 2
): Int {
    return if (audioFilters.persistAudioFilters) {
        when {
            prefs.contains(levelKey) -> prefs.getInt(levelKey, 0)
            prefs.getBoolean(legacyToggleKey, false) -> legacyEnabledLevel
            else -> 0
        }
    } else {
        0
    }
}

internal fun MPVActivity.readSubFilterSettings(prefs: SharedPreferences) {
    val storedScaleVersion = prefs.getInt("sub_scale_steps_version", 1)
    val storedScaleLevel = prefs.getInt("sub_scale_level", DEFAULT_SUB_SCALE_INDEX)
    val migratedScaleLevel = migrateSubScaleLevel(storedScaleLevel, storedScaleVersion)
    if (storedScaleVersion < SUB_SCALE_STEPS_VERSION) {
        prefs.edit()
            .putInt("sub_scale_level", migratedScaleLevel)
            .putInt("sub_scale_steps_version", SUB_SCALE_STEPS_VERSION)
            .apply()
    }
    subtitleState.persistSubFilters = prefs.getBoolean("persist_sub_filters", false)
    if (subtitleState.persistSubFilters) {
        subtitleState.subScaleLevel = migratedScaleLevel
        subtitleState.subPosLevel = nearestSubPositionIndex(
            SUB_POSITION_STEPS,
            prefs.getInt("sub_pos_pct", DEFAULT_SUB_POSITION_PERCENT)
        )
        subtitleState.secondaryPosLevel = nearestSubPositionIndex(
            SUB_POSITION_STEPS,
            prefs.getInt("secondary_sub_pos_pct", DEFAULT_SECONDARY_SUB_POSITION_PERCENT)
        )
        subtitleState.subWidthLevel = nearestSubPositionIndex(
            SUB_WIDTH_STEPS,
            prefs.getInt("sub_width_pct", DEFAULT_SUB_WIDTH_PERCENT)
        )
    } else {
        subtitleState.resetFilterLevelsToDefaults()
    }
}

internal fun nearestSubPositionIndex(steps: IntArray, value: Int): Int {
    return steps.indices.minBy { index -> abs(steps[index] - value) }
}
