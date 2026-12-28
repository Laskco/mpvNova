package app.mpvnova.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.view.View
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

internal fun MPVActivity.createControlsFadeRunnable(): ControlsFadeRunnable = object : ControlsFadeRunnable() {
    override var hasStarted = false
    private val listener = object : AnimatorListenerAdapter() {
        override fun onAnimationStart(animation: Animator) { hasStarted = true }

        override fun onAnimationCancel(animation: Animator) { hasStarted = false }

        override fun onAnimationEnd(animation: Animator) {
            if (hasStarted)
                hideControls()
            hasStarted = false
        }
    }

    // Accelerate-out so overlay doesn't linger at half-opacity.
    private val accelerate = androidx.interpolator.view.animation.FastOutLinearInInterpolator()

    override fun run() {
        // Only animate the compact bar. Creating hardware layers for every
        // overlay, including the full-width scrim, competes with video output.
        binding.topControls.visibility = View.GONE
        binding.updatePromptBtn.visibility = View.GONE
        if (!shouldShowTitleWhileControlsHidden())
            binding.playerTitleOverlay.visibility = View.GONE
        binding.controlsScrim.visibility = View.GONE
        if (!shouldShowClockWhileControlsHidden()) binding.timeInfoPanel.visibility = View.GONE
        syncPlayerTitleCombinedPanel()
        binding.statsTextView.visibility = View.GONE
        hasStarted = true
        binding.controls.animate()
            .alpha(0f)
            .setDuration(CONTROLS_FADE_DURATION)
            .withLayer()
            .setInterpolator(accelerate)
            .setListener(listener)
    }
}

internal fun MPVActivity.controlsShouldBeVisible(): Boolean {
    return userIsOperatingSeekbar
}

internal fun MPVActivity.shouldAutoHideControls(): Boolean {
    return controlsDisplayTimeoutMs > 0L &&
            !controlsShouldBeVisible() &&
            !(keepControlsVisibleWhilePaused && psc.pause)
}

private fun MPVActivity.controlsOverlayIsFullyVisible(): Boolean {
    return binding.controls.visibility == View.VISIBLE &&
        (topActionsInPlayerBar || binding.topControls.visibility == View.VISIBLE) &&
        !fadeRunnable.hasStarted
}

internal fun MPVActivity.showControls(allowAutoPause: Boolean = true) {
    if (overlayChrome.hasOpenDialog) return
    val overlayNeedsRestore = !controlsOverlayIsFullyVisible()
    fadeHandler.removeCallbacks(fadeRunnable)
    resetControlsAlphaIfNeeded()
    if (overlayNeedsRestore) {
        performFirstShowSetup(allowAutoPause = allowAutoPause)
    } else {
        updateClockInfo(force = false)
    }
    // Defer the dpad selection refresh only when layout visibility changed.
    // Posting for every key event would starve SW Hi10p decode during fast navigation.
    if (overlayNeedsRestore && btnSelected != -1) {
        binding.controls.post {
            if (btnSelected != -1 && binding.controls.visibility == View.VISIBLE) {
                updateSelectedDpadButton()
            }
        }
    }
    if (shouldAutoHideControls())
        fadeHandler.postDelayed(fadeRunnable, controlsDisplayTimeoutMs)
}

private fun MPVActivity.resetControlsAlphaIfNeeded() {
    // Only cancel animators on views that actually faded so untouched views do not
    // lazily allocate ViewPropertyAnimators on every bar open.
    val controls = binding.controls
    if (fadeRunnable.hasStarted || controls.alpha < 1f) {
        controls.animate().setListener(null).cancel()
        if (controls.alpha != 1f) controls.alpha = 1f
    }
    resetAlphaIfFaded(binding.topControls)
    resetAlphaIfFaded(binding.updatePromptBtn)
    resetAlphaIfFaded(binding.playerTitleOverlay)
    resetAlphaIfFaded(binding.timeInfoPanel)
    resetAlphaIfFaded(binding.controlsScrim)
    resetAlphaIfFaded(binding.statsTextView)
    fadeRunnable.hasStarted = false
}

private fun resetAlphaIfFaded(view: View) {
    if (view.alpha < 1f) {
        view.animate().setListener(null).cancel()
        view.alpha = 1f
    }
}

private fun MPVActivity.performFirstShowSetup(allowAutoPause: Boolean = true) {
    // hidden → visible. Autopause first so the decoder gets full CPU/GPU
    // for the overlay composition (Hi10p SW + alpha over SurfaceView drifts).
    hideMinimalSeekOverlay()
    if (allowAutoPause) maybeAutoPauseForControlsOverlay()
    binding.controls.setVisibilityIfChanged(View.VISIBLE)
    syncTimelineOverlayVisible()
    binding.topControls.setVisibilityIfChanged(
        if (topActionsInPlayerBar) View.GONE else View.VISIBLE,
    )
    // The player panel already supplies its own contrast. A second, full-width
    // translucent scrim forces the Shield to blend a large region over video.
    binding.controlsScrim.setVisibilityIfChanged(
        if (playerControlsScrimEnabled()) View.VISIBLE else View.GONE,
    )
    refreshTimeInfoPanelVisibility()
    updatePlayerTitleOverlay()
    if (filterTintsDirty) refreshAllFilterTints()
    if (statsFPS) {
        if (userIsOperatingSeekbar || pendingDpadSeekPreviewMs != null) {
            updateStats(force = true)
        }
        binding.statsTextView.setVisibilityIfChanged(View.VISIBLE)
    }
    // TV has no system bars — the call is semantically a no-op but still
    // triggers a window-decor update → SurfaceFlinger hitch → Hi10p underrun.
    if (!isTvUiMode) {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.show(WindowInsetsCompat.Type.navigationBars())
    }
    updatePlaybackTimeline(psc.position, forceTextUpdate = true)
    scheduleSubtitleControlsPositionUpdate()
    if (hasActivePlayerToast()) {
        updatePlayerToastPlacement()
        binding.outside.post { updatePlayerToastPlacement() }
    }
    refreshSkipButtonVisibility()
    syncUpdatePromptVisibility()
    triggerSilentAppUpdateCheckNow()
}

internal fun MPVActivity.refreshVisibleControlsTimeout() {
    fadeHandler.removeCallbacks(fadeRunnable)
    if (shouldAutoHideControls())
        fadeHandler.postDelayed(fadeRunnable, controlsDisplayTimeoutMs)
}

internal fun MPVActivity.keepVisibleControlsFresh(allowAutoPause: Boolean = true) {
    if (overlayChrome.hasOpenDialog) return
    val controlsAreOpaque =
        binding.controls.alpha >= 1f &&
        (topActionsInPlayerBar || binding.topControls.alpha >= 1f) &&
        binding.playerTitleOverlay.alpha >= 1f &&
        (!playerControlsScrimEnabled() || binding.controlsScrim.alpha >= 1f)
    if (controlsOverlayIsFullyVisible() && controlsAreOpaque) {
        refreshVisibleControlsTimeout()
    } else {
        showControls(allowAutoPause = allowAutoPause)
    }
}

internal fun MPVActivity.hideControls() {
    if (controlsShouldBeVisible())
        return
    // No auto-resume — overlay autopause requires a manual play press.
    controlsOverlayAutoPaused = false
    if (btnSelected != -1) {
        btnSelected = -1
        updateSelectedDpadButton()
    }
    binding.playbackSeekbar.clearFocus()
    // use GONE here instead of INVISIBLE (which makes more sense) because of Android bug with surface views
    // see http://stackoverflow.com/a/12655713/2606891
    binding.controls.setVisibilityIfChanged(View.GONE)
    syncTimelineOverlayVisible()
    binding.topControls.setVisibilityIfChanged(View.GONE)
    updatePlayerTitleOverlay()
    binding.controlsScrim.setVisibilityIfChanged(View.GONE)
    binding.statsTextView.setVisibilityIfChanged(View.GONE)
    subtitleState.cancelControlsPositionUpdate(binding.controls)
    updateSubtitleControlsPosition()
    refreshTimeInfoPanelVisibility()
    updatePlayerToastPlacement()
    refreshSkipButtonVisibility()
    syncUpdatePromptVisibility()

    // Skip on TV — see performFirstShowSetup() for the SurfaceFlinger hitch.
    if (!isTvUiMode) {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }
}

internal fun MPVActivity.hideControlsFade() {
    fadeHandler.removeCallbacks(fadeRunnable)
    fadeHandler.post(fadeRunnable)
}

internal fun MPVActivity.syncTimelineOverlayVisible() {
    isTimelineOverlayVisible =
        binding.controls.visibility == View.VISIBLE || binding.seekOverlay.visibility == View.VISIBLE
}

internal fun MPVActivity.toggleControls(): Boolean {
    return if (controlsShouldBeVisible()) {
        true
    } else if (controlsOverlayIsFullyVisible()) {
            hideControlsFade()
            false
    } else {
        showControls()
        true
    }
}
