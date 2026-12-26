package app.mpvnova.player

import android.view.ViewGroup.MarginLayoutParams
import androidx.activity.addCallback
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal fun MPVActivity.bindClickListeners() = with(binding) {
    prevBtn.setOnClickListener { playlistPrev() }
    nextBtn.setOnClickListener { playlistNext() }
    cycleAudioBtn.setOnClickListener { pickAudio() }
    cycleSubsBtn.setOnClickListener { pickSub() }
    playBtn.setOnClickListener { togglePauseFromUser() }
    cycleDecoderBtn.setOnClickListener { pickDecoder() }
    videoFiltersBtn.setOnClickListener { pickVideoFilterPreset() }
    bindOptionalQuickButtonListeners()
    statsToggleBtn.setOnClickListener { toggleStatsFromButton() }
    cycleSpeedBtn.setOnClickListener { cycleSpeed() }
    voiceBoostBtn.setOnClickListener { adjustVoiceBoost(1, wrap = true) }
    volumeBoostBtn.setOnClickListener { adjustVolumeBoost(1, wrap = true) }
    nightModeBtn.setOnClickListener { adjustNightMode(1, wrap = true) }
    nextChapterBtn.setOnClickListener { seekChapterRelative(1) }
    updatePromptBtn.setOnClickListener { openInPlayerUpdateFromPrompt() }
    topPiPBtn.setOnClickListener { goIntoPiP() }
    topMenuBtn.setOnClickListener { openPlayerDrawer() }
    playbackDurationTxt.setOnClickListener { toggleTimeRemainingDisplay() }
    bindSkipButton()
}

private fun MPVActivity.bindOptionalQuickButtonListeners() = with(binding) {
    verticalScaleBtn.setOnClickListener { showVerticalScaleDialog() }
    TooltipCompat.setTooltipText(verticalScaleBtn, getString(R.string.vertical_scale))
    subAdjustBtn.setOnClickListener { showSubtitleAdjustDialog() }
    TooltipCompat.setTooltipText(subAdjustBtn, getString(R.string.subtitle_adjust))
    shadersBtn.setOnClickListener { openShaderManagerPanel() }
    TooltipCompat.setTooltipText(shadersBtn, getString(R.string.shader_manager_title))
    aspectRatioBtn.setOnClickListener { openAspectMenu { /* aspect dialog owns its restore */ } }
    TooltipCompat.setTooltipText(aspectRatioBtn, getString(R.string.aspect_ratio))
    subDelayBtn.setOnClickListener { showSubDelayPicker(keepPlaybackForDialog()) }
    TooltipCompat.setTooltipText(subDelayBtn, getString(R.string.sub_delay))
    audioDelayBtn.setOnClickListener { showAudioDelayPicker(pauseForDialog()) }
    TooltipCompat.setTooltipText(audioDelayBtn, getString(R.string.audio_delay))
    screenshotBtn.setOnClickListener { takeScreenshot() }
    TooltipCompat.setTooltipText(screenshotBtn, getString(R.string.btn_screenshot))
    playlistBtn.setOnClickListener { openPlaylistMenu(pauseForDialog()) }
    TooltipCompat.setTooltipText(playlistBtn, getString(R.string.action_playlist))
    debandingBtn.setOnClickListener { pickVideoDebanding() }
    TooltipCompat.setTooltipText(debandingBtn, getString(R.string.pref_video_debanding_title))
    subStyleBtn.setOnClickListener { openSubtitleStyleDialog() }
    TooltipCompat.setTooltipText(subStyleBtn, getString(R.string.sub_style_title))
    searchSubtitlesBtn.setOnClickListener { openOpenSubtitlesSearch() }
    TooltipCompat.setTooltipText(searchSubtitlesBtn, getString(R.string.opensubtitles_search_title))
    screensaverBtn.setOnClickListener { triggerScreensaverNow() }
    TooltipCompat.setTooltipText(screensaverBtn, getString(R.string.pref_screensaver_title))
    refreshRateBtn.setOnClickListener { pickAutoRefreshRateMode() }
    TooltipCompat.setTooltipText(refreshRateBtn, getString(R.string.pref_auto_refresh_rate_title))
    hdrToneMappingBtn.setOnClickListener { openHdrToneMappingPanel() }
    TooltipCompat.setTooltipText(hdrToneMappingBtn, getString(R.string.pref_hdr_tone_mapping_title))
    sleepTimerBtn.setOnClickListener { openSleepTimerDialog() }
    TooltipCompat.setTooltipText(sleepTimerBtn, getString(R.string.sleep_timer_title))
    videoZoomBtn.setOnClickListener { showVideoZoomDialog() }
    TooltipCompat.setTooltipText(videoZoomBtn, getString(R.string.video_zoom_title))
    abLoopBtn.setOnClickListener { cycleAbLoopFromButton() }
    TooltipCompat.setTooltipText(abLoopBtn, getString(R.string.ab_loop_title))
    frameStepBackBtn.setOnClickListener { stepVideoFrame(forward = false) }
    TooltipCompat.setTooltipText(frameStepBackBtn, getString(R.string.btn_frame_step_back))
    frameStepForwardBtn.setOnClickListener { stepVideoFrame(forward = true) }
    TooltipCompat.setTooltipText(frameStepForwardBtn, getString(R.string.btn_frame_step_forward))
}

internal fun MPVActivity.bindLongClickListeners() = with(binding) {
    cycleAudioBtn.setOnLongClickListener { cycleAudio(); true }
    cycleSpeedBtn.setOnLongClickListener { pickSpeed(); true }
    cycleSubsBtn.setOnLongClickListener { cycleSub(); true }
    prevBtn.setOnLongClickListener { openPlaylistMenu(pauseForDialog()); true }
    nextBtn.setOnLongClickListener { openPlaylistMenu(pauseForDialog()); true }
    cycleDecoderBtn.setOnLongClickListener { cycleDecoderMode(); true }
    statsToggleBtn.setOnLongClickListener { showStatsPickerDialog(); true }
    voiceBoostBtn.setOnLongClickListener { adjustVoiceBoost(-1, wrap = true); true }
    volumeBoostBtn.setOnLongClickListener { adjustVolumeBoost(-1, wrap = true); true }
    nightModeBtn.setOnLongClickListener { adjustNightMode(-1, wrap = true); true }
    nextChapterBtn.setOnLongClickListener { showChapterPickerDialog(); true }
    screensaverBtn.setOnLongClickListener { openScreensaverPanel(); true }
    abLoopBtn.setOnLongClickListener { openAbLoopDialog(); true }
}

internal fun MPVActivity.bindSeekbarListeners() = with(binding.playbackSeekbar) {
    setOnSeekBarChangeListener(seekBarChangeListener)
    keyProgressIncrement = seekbarProgressFromMillis(SEEK_BAR_DPAD_STEP_MS)
}

internal fun MPVActivity.bindTouchAndInsetsListeners() {
    ViewCompat.setOnApplyWindowInsetsListener(binding.outside) { view, windowInsets ->
        val insets = windowInsets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val lp = view.layoutParams as MarginLayoutParams
        // Skip the requestLayout cascade when nothing changed — this fires
        // on every system-bar dispatch.
        val horizMarginsChanged = lp.leftMargin != insets.left || lp.rightMargin != insets.right
        val vertMarginsChanged = lp.topMargin != insets.top || lp.bottomMargin != insets.bottom
        if (horizMarginsChanged || vertMarginsChanged) {
            lp.leftMargin = insets.left
            lp.topMargin = insets.top
            lp.rightMargin = insets.right
            lp.bottomMargin = insets.bottom
            view.layoutParams = lp
            view.post { updatePlayerToastPlacement(animateMove = false) }
        }
        WindowInsetsCompat.CONSUMED
    }
}

internal fun MPVActivity.bindActivityCallbacks() {
    onBackPressedDispatcher.addCallback(this) { onBackPressedImpl() }
    addOnPictureInPictureModeChangedListener { info ->
        onPiPModeChangedImpl(info.isInPictureInPictureMode)
    }
}

internal fun MPVActivity.toggleTimeRemainingDisplay() {
    useTimeRemaining = !useTimeRemaining
    updatePlaybackText(psc.positionSec, force = true)
    updatePlaybackDuration(psc.duration)
}
