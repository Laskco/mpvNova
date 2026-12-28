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

internal fun MPVActivity.applyPlayerDialogChrome(
    chrome: PlayerDialogChrome,
    animate: Boolean = false,
) {
    fadeHandler.removeCallbacks(fadeRunnable)
    cancelSkipButtonAutoHide()
    val hiddenViews = buildList {
        add(binding.topControls)
        add(binding.statsTextView)
        add(binding.skipSegmentBtn)
        add(binding.updatePromptBtn)
        if (chrome != PlayerDialogChrome.CONTROLS_PREVIEW) {
            add(binding.controls)
            add(binding.controlsScrim)
        }
        if (chrome != PlayerDialogChrome.TITLE_AND_CLOCK_PREVIEW) {
            add(binding.playerTitleOverlay)
            add(binding.timeInfoPanel)
            playerTitleCombinedSurface()?.let(::add)
        }
    }
    hiddenViews.forEach { view ->
        view.animate().setListener(null).cancel()
        if (animate && view !== binding.controlsScrim && view.visibility == View.VISIBLE) {
            view.animate()
                .alpha(0f)
                .setDuration(PLAYER_CHROME_FADE_DURATION_MS)
                .withLayer()
                .withEndAction {
                    view.visibility = View.GONE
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
            view.visibility = View.GONE
            view.alpha = 1f
            if (view === binding.controls) syncTimelineOverlayVisible()
        }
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
        overlayChrome.trackPanelChildTransition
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
    listOfNotNull(
        binding.controls,
        binding.controlsScrim,
        binding.topControls,
        binding.playerTitleOverlay,
        binding.timeInfoPanel,
        binding.statsTextView,
        binding.skipSegmentBtn,
        binding.updatePromptBtn,
        playerTitleCombinedSurface(),
    ).forEach { view ->
        view.animate().setListener(null).cancel()
        if (view.alpha != 1f) view.alpha = 1f
    }
    binding.controls.visibility = snapshot.controlsVisibility
    syncTimelineOverlayVisible()
    if (filterTintsDirty && binding.controls.visibility == View.VISIBLE) {
        refreshAllFilterTints()
    }
    binding.controlsScrim.visibility = snapshot.controlsScrimVisibility
    binding.topControls.visibility = snapshot.topControlsVisibility
    binding.playerTitleOverlay.visibility = snapshot.titleVisibility
    binding.timeInfoPanel.visibility = snapshot.timeInfoVisibility
    binding.statsTextView.visibility = snapshot.statsVisibility
    binding.skipSegmentBtn.visibility = if (skipSegments.currentButtonSegment != null) {
        snapshot.skipVisibility
    } else {
        View.GONE
    }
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
