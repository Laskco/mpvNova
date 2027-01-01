package app.mpvnova.player

import android.app.Dialog
import android.view.View
import androidx.appcompat.app.AlertDialog

internal fun MPVActivity.capturePlayerChrome() = PlayerChromeSnapshot(
    controlsVisibility = binding.controls.visibility,
    controlsScrimVisibility = binding.controlsScrim.visibility,
    topControlsVisibility = binding.topControls.visibility,
    titleVisibility = binding.playerTitleOverlay.visibility,
    timeInfoVisibility = binding.timeInfoPanel.visibility,
    statsVisibility = binding.statsTextView.visibility,
    skipVisibility = binding.skipSegmentBtn.visibility,
    selectedControlId = selectedDpadView(dpadButtons())?.id,
)

internal fun MPVActivity.cancelChromeFadeIfActive(
    view: View,
    resetAlpha: Boolean = true,
): Boolean {
    val wasDialogFading = overlayChrome.fadingDialogChromeViews.remove(view)
    val wasControlsFading = view === binding.controls && fadeRunnable.hasStarted
    val alphaWasReduced = view.alpha < 1f
    if (wasDialogFading || wasControlsFading || alphaWasReduced) {
        view.animate().setListener(null).cancel()
        if (wasControlsFading) fadeRunnable.hasStarted = false
    }
    val alphaChanged = resetAlpha && view.alpha != 1f
    if (alphaChanged) view.alpha = 1f
    return wasDialogFading || wasControlsFading || alphaChanged
}

private fun MPVActivity.hideDialogChromeView(view: View, animate: Boolean) {
    if (animate && view !== binding.controlsScrim && view.visibility == View.VISIBLE) {
        cancelChromeFadeIfActive(view, resetAlpha = false)
        overlayChrome.fadingDialogChromeViews.add(view)
        view.animate()
            .alpha(0f)
            .setDuration(PLAYER_CHROME_FADE_DURATION_MS)
            .withLayer()
            .withEndAction {
                overlayChrome.fadingDialogChromeViews.remove(view)
                if (activityIsDestroying) return@withEndAction
                view.setVisibilityIfChanged(View.GONE)
                view.alpha = 1f
                if (view === binding.controls) {
                    syncTimelineOverlayVisible()
                    updateSubtitleControlsPosition()
                }
                if (view === binding.playerTitleOverlay || view === binding.timeInfoPanel) {
                    syncPlayerTitleCombinedPanel()
                }
            }
            .start()
    } else {
        cancelChromeFadeIfActive(view, resetAlpha = true)
        view.setVisibilityIfChanged(View.GONE)
        if (view === binding.controls) syncTimelineOverlayVisible()
    }
}

internal fun MPVActivity.cancelAllDialogChromeFades() {
    overlayChrome.fadingDialogChromeViews.toList().forEach(::cancelChromeFadeIfActive)
    cancelChromeFadeIfActive(binding.controls)
    cancelChromeFadeIfActive(binding.controlsScrim)
    cancelChromeFadeIfActive(binding.topControls)
    cancelChromeFadeIfActive(binding.playerTitleOverlay)
    cancelChromeFadeIfActive(binding.timeInfoPanel)
    cancelChromeFadeIfActive(binding.statsTextView)
    cancelChromeFadeIfActive(binding.skipSegmentBtn)
    cancelChromeFadeIfActive(binding.updatePromptBtn)
    playerTitleCombinedSurface()?.let(::cancelChromeFadeIfActive)
    overlayChrome.fadingDialogChromeViews.clear()
}

internal fun MPVActivity.applyPlayerDialogChrome(
    chrome: PlayerDialogChrome,
    animate: Boolean = false,
) {
    fadeHandler.removeCallbacks(fadeRunnable)
    cancelSkipButtonAutoHide()
    hideDialogChromeView(binding.topControls, animate)
    hideDialogChromeView(binding.statsTextView, animate)
    hideDialogChromeView(binding.skipSegmentBtn, animate)
    hideDialogChromeView(binding.updatePromptBtn, animate)
    if (chrome != PlayerDialogChrome.CONTROLS_PREVIEW) {
        hideDialogChromeView(binding.controls, animate)
        hideDialogChromeView(binding.controlsScrim, animate)
    } else {
        cancelChromeFadeIfActive(binding.controls)
        cancelChromeFadeIfActive(binding.controlsScrim)
    }
    if (chrome != PlayerDialogChrome.TITLE_AND_CLOCK_PREVIEW) {
        hideDialogChromeView(binding.playerTitleOverlay, animate)
        hideDialogChromeView(binding.timeInfoPanel, animate)
        playerTitleCombinedSurface()?.let { hideDialogChromeView(it, animate) }
    } else {
        cancelChromeFadeIfActive(binding.playerTitleOverlay)
        cancelChromeFadeIfActive(binding.timeInfoPanel)
        playerTitleCombinedSurface()?.let(::cancelChromeFadeIfActive)
    }
    syncPlayerTitleCombinedPanel()
    updateSubtitleControlsPosition()
}

internal fun MPVActivity.syncStackedPlayerDialogVisibility() {
    overlayChrome.pruneDismissedDialogs()
    StackedDialogManager.sync(this)
}

internal fun MPVActivity.registerStackedChildDialog(dialog: Dialog) {
    if (activityIsDestroying || isFinishing || isDestroyed || !dialog.isShowing) return
    overlayChrome.pruneDismissedDialogs()
    if (!overlayChrome.hasOpenDialog) return
    if (dialog !in overlayChrome.playerDialogStack) {
        overlayChrome.playerDialogStack += dialog
    }
    overlayChrome.topPlayerDialog = dialog
    dialog.setOnKeyListener { _, _, _ -> noteScreensaverActivity(); false }
    StackedDialogManager.register(
        context = this,
        dialog = dialog,
        onClosed = { onPlayerDialogDetached(dialog) },
        onTopRestored = { repositionOverlayToast() },
    )
    rehostActivePlayerToast()
}

internal fun MPVActivity.onPlayerDialogDetached(dialog: Dialog) {
    overlayChrome.playerDialogStack.remove(dialog)
    if (overlayChrome.topPlayerDialog === dialog) {
        overlayChrome.topPlayerDialog = null
    }
    overlayChrome.pruneDismissedDialogs()
    if (overlayChrome.hasOpenDialog ||
        overlayChrome.drawerReopenPending ||
        overlayChrome.trackPanelChildTransition ||
        overlayChrome.choicePanelReturnActive
    ) {
        if (overlayChrome.hasOpenDialog) {
            syncStackedPlayerDialogVisibility()
            rehostActivePlayerToast()
        }
        return
    }

    restorePlayerChromeSnapshotIfIdle()
    rehostActivePlayerToast()
}

internal fun MPVActivity.restorePlayerChromeSnapshotIfIdle() {
    val snapshot = overlayChrome.playerChromeSnapshot ?: return
    overlayChrome.playerChromeSnapshot = null
    cancelAllDialogChromeFades()
    binding.controls.setVisibilityIfChanged(snapshot.controlsVisibility)
    syncTimelineOverlayVisible()
    if (filterTintsDirty && binding.controls.visibility == View.VISIBLE) {
        refreshAllFilterTints()
    }
    binding.controlsScrim.setVisibilityIfChanged(snapshot.controlsScrimVisibility)
    binding.topControls.setVisibilityIfChanged(snapshot.topControlsVisibility)
    binding.playerTitleOverlay.setVisibilityIfChanged(snapshot.titleVisibility)
    binding.timeInfoPanel.setVisibilityIfChanged(snapshot.timeInfoVisibility)
    binding.statsTextView.setVisibilityIfChanged(snapshot.statsVisibility)
    binding.skipSegmentBtn.setVisibilityIfChanged(
        if (skipSegments.currentButtonSegment != null) snapshot.skipVisibility else View.GONE,
    )
    applyPlayerControlOrderAndVisibility()
    parkPlayerFrameworkFocus()
    updateSubtitleControlsPosition()
    refreshTimeInfoPanelVisibility()
    updatePlayerTitleOverlay()
    syncPlayerTitleCombinedPanel()
    refreshSkipButtonVisibility()
    syncUpdatePromptVisibility()
    // Track updates can clear the selection while the controls are hidden by a panel.
    btnSelected = when {
        snapshot.selectedControlId == binding.skipSegmentBtn.id &&
            binding.skipSegmentBtn.visibility == View.VISIBLE -> SKIP_BUTTON_SELECTION_INDEX
        snapshot.selectedControlId == binding.updatePromptBtn.id &&
            binding.updatePromptBtn.visibility == View.VISIBLE -> UPDATE_BUTTON_SELECTION_INDEX
        else -> dpadButtons().indexOfFirst { it.id == snapshot.selectedControlId }
    }
    updateSelectedDpadButton()
    refreshVisibleControlsTimeout()
}

internal fun MPVActivity.reopenDrawerIfNoParentDialog(dialog: AlertDialog) {
    if (overlayChrome.playerDialogStack.any { it !== dialog && it.isShowing }) return
    reopenDrawerIfPending()
}
private const val PLAYER_CHROME_FADE_DURATION_MS = 90L
