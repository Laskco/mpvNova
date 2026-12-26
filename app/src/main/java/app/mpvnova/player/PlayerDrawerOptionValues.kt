package app.mpvnova.player

@Suppress("CyclomaticComplexMethod")
internal fun MPVActivity.drawerOptionValue(option: PlayerDrawerOption): String = when (option) {
    PlayerDrawerOption.VIDEO_EDGE_CLEANUP -> videoEdgeCleanupLabel()
    PlayerDrawerOption.VIDEO_ZOOM -> videoZoomDrawerValue()
    PlayerDrawerOption.AUTO_REFRESH_RATE -> autoRefreshRateModeDrawerValue()
    PlayerDrawerOption.AUTO_REFRESH_RATE_DELAY -> autoRefreshRateDelayDrawerValue()
    PlayerDrawerOption.HDR_TONE_MAPPING -> hdrToneMappingDrawerValue()
    PlayerDrawerOption.SLEEP_TIMER -> sleepTimerDrawerValue()
    PlayerDrawerOption.AB_LOOP -> abLoopDrawerValue()
    PlayerDrawerOption.PREFERRED_DECODER -> {
        val mode = normalizedPreferredDecoderMode(decoderFallback.preferredDecoderMode)
        decoderModeCompactLabel(mode)
    }
    PlayerDrawerOption.SOFTWARE_FALLBACKS -> softwareFallbackCompactValue(
        this,
        SoftwareFallbackState(
            mpeg2 = decoderFallback.mpeg2SoftwareFallbackEnabled,
            mpeg4 = decoderFallback.mpeg4SoftwareFallbackEnabled,
            interlaced = decoderFallback.interlacedSoftwareFallbackEnabled,
        ),
    )
    PlayerDrawerOption.FILTER_PRESETS -> videoFilterPresetLabel()
    PlayerDrawerOption.UPSCALING_FILTER -> videoScalerDrawerValue(VideoScalerSetting.UPSCALING)
    PlayerDrawerOption.DOWNSCALING_FILTER -> videoScalerDrawerValue(VideoScalerSetting.DOWNSCALING)
    PlayerDrawerOption.DEBANDING -> videoDebandingDrawerValue()
    PlayerDrawerOption.DEINTERLACING -> videoDeinterlaceDrawerValue()
    PlayerDrawerOption.INTERPOLATION -> videoInterpolationDrawerValue()
    PlayerDrawerOption.TEMPORAL_FILTER -> videoScalerDrawerValue(VideoScalerSetting.TEMPORAL)
    PlayerDrawerOption.SHADERS -> {
        val shaders = UserShaderManager.shaders(this)
        if (UserShaderManager.isEnabled(this)) {
            getString(R.string.shader_status, shaders.count { it.enabled }, shaders.size)
        } else {
            getString(R.string.shader_status_manager_off, shaders.size)
        }
    }
    PlayerDrawerOption.AUDIO_PASSTHROUGH_MODE -> audioPassthroughModeDrawerValue()
    PlayerDrawerOption.AUDIO_PASSTHROUGH_CODECS -> audioPassthroughCodecsDrawerValue()
    PlayerDrawerOption.SEEK_STEP -> seekStepLabel(seekStepMs)
    PlayerDrawerOption.SCREENSAVER -> screensaverDrawerSummary()
    PlayerDrawerOption.UI_FONT -> UiFont.currentLabel(this)
    PlayerDrawerOption.APPEARANCE_COLORS -> colorThemeDrawerValue()
    PlayerDrawerOption.TITLE_STYLE -> getString(R.string.player_title_style_drawer_value)
    PlayerDrawerOption.PLAYER_UI_STYLE -> getString(R.string.player_ui_customization_drawer_value)
}

private fun MPVActivity.colorThemeDrawerValue(): String {
    val style = AppearanceTheme.currentCustomization(this)
    ColorThemeBuiltInPreset.matching(style)?.let { return getString(it.labelRes) }
    val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(applicationContext)
    ColorThemeCustomPresetStore.read(prefs).firstOrNull { it.style == style }?.let { return it.name }
    return getString(appearanceColorChoice(style.accentId).labelRes)
}
