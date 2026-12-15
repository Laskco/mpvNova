package app.mpvnova.player

import android.view.View
import android.widget.RelativeLayout
import androidx.core.view.updateLayoutParams
import app.mpvnova.player.preferences.AppUpdateAvailability
import app.mpvnova.player.preferences.ReleaseInfo

private const val IN_PLAYER_UPDATE_CHECK_DELAY_MS = 20_000L
private const val UPDATE_PROMPT_BOTTOM_MARGIN_DP = 112f
private const val UPDATE_PROMPT_CONTROLS_GAP_DP = 20f
internal const val UPDATE_BUTTON_SELECTION_INDEX = -3

internal val MPVActivity.updatePromptVisible: Boolean
    get() = binding.updatePromptBtn.visibility == View.VISIBLE

internal fun MPVActivity.syncUpdatePromptHighlight() {
    val controlsVisible = binding.controls.visibility == View.VISIBLE
    binding.updatePromptBtn.isSelected = updatePromptVisible &&
        controlsVisible &&
        btnSelected == UPDATE_BUTTON_SELECTION_INDEX
}

internal fun MPVActivity.scheduleSilentAppUpdateCheck() {
    eventUiHandler.removeCallbacks(silentUpdateCheckRunnable)
    eventUiHandler.postDelayed(silentUpdateCheckRunnable, IN_PLAYER_UPDATE_CHECK_DELAY_MS)
}

internal fun MPVActivity.triggerSilentAppUpdateCheckNow() {
    if (activityIsDestroying || isFinishing || isDestroyed) return
    eventUiHandler.removeCallbacks(silentUpdateCheckRunnable)
    AppUpdateAvailability.checkSilentlyIfStale(applicationContext)
}

internal fun MPVActivity.registerAppUpdateAvailabilityObserver() {
    if (appUpdateListenerRegistered) return
    appUpdateListenerRegistered = true
    AppUpdateAvailability.addListener(appUpdateAvailabilityListener)
    refreshInPlayerUpdateUi()
}

internal fun MPVActivity.unregisterAppUpdateAvailabilityObserver() {
    if (!appUpdateListenerRegistered) return
    appUpdateListenerRegistered = false
    AppUpdateAvailability.removeListener(appUpdateAvailabilityListener)
}

internal fun MPVActivity.hasVisibleInPlayerUpdate(): Boolean {
    val release = AppUpdateAvailability.availableUpdate(this) ?: return false
    return !AppUpdateAvailability.isIgnored(this, release)
}

internal fun MPVActivity.syncUpdatePromptVisibility() {
    if (activityIsDestroying || isDestroyed || !isBindingInitialized) return
    val shouldShow = !overlayChrome.hasOpenDialog &&
        binding.controls.visibility == View.VISIBLE &&
        hasVisibleInPlayerUpdate()
    val wasVisible = updatePromptVisible
    if (!shouldShow) {
        if (btnSelected == UPDATE_BUTTON_SELECTION_INDEX) btnSelected = -1
        binding.updatePromptBtn.isSelected = false
        binding.updatePromptBtn.setVisibilityIfChanged(View.GONE)
        if (wasVisible) updatePlayerToastPlacement()
        return
    }
    binding.updatePromptBtn.setVisibilityIfChanged(View.VISIBLE)
    updateUpdatePromptPlacement()
    syncUpdatePromptHighlight()
    if (!wasVisible) {
        binding.updatePromptBtn.post { updatePlayerToastPlacement() }
    }
}

internal fun MPVActivity.updateUpdatePromptPlacement() {
    if (!isBindingInitialized || binding.updatePromptBtn.visibility != View.VISIBLE) return
    val controlsVisible = binding.controls.visibility == View.VISIBLE
    val baseMargin = Utils.convertDp(activityContext, UPDATE_PROMPT_BOTTOM_MARGIN_DP)
    val controlsGap = Utils.convertDp(activityContext, UPDATE_PROMPT_CONTROLS_GAP_DP)
    val controlsHeight = if (controlsVisible) binding.controls.height else 0
    val controlsBottomMargin = (binding.controls.layoutParams as? RelativeLayout.LayoutParams)
        ?.bottomMargin
        ?: 0
    val bottomMargin = if (controlsVisible && controlsHeight > 0) {
        controlsHeight + controlsBottomMargin + controlsGap
    } else {
        baseMargin
    }

    val lp = binding.updatePromptBtn.layoutParams as? RelativeLayout.LayoutParams
    if (lp != null && lp.bottomMargin != bottomMargin) {
        binding.updatePromptBtn.updateLayoutParams<RelativeLayout.LayoutParams> {
            this.bottomMargin = bottomMargin
        }
    }

    if (controlsVisible && controlsHeight == 0) {
        binding.controls.post {
            updateUpdatePromptPlacement()
            updatePlayerToastPlacement()
        }
    }
}

internal fun MPVActivity.openInPlayerUpdateFromPrompt() {
    val release = AppUpdateAvailability.availableUpdate(this)
    if (release != null && !AppUpdateAvailability.isIgnored(this, release)) {
        showInPlayerAppUpdatePanel(release)
    } else {
        syncUpdatePromptVisibility()
    }
}

internal fun MPVActivity.refreshInPlayerUpdateUi() {
    if (activityIsDestroying || isDestroyed || !isBindingInitialized) return
    syncUpdatePromptVisibility()
    refreshDrawerUpdateState()
}

internal fun MPVActivity.showInPlayerAppUpdatePanel(release: ReleaseInfo) {
    if (activityIsDestroying || isFinishing || isDestroyed) return
    inPlayerUpdateManager.showInPlayerUpdateDialog(release)
}

internal fun MPVActivity.onAppUpdateDialogHostStateChanged(showing: Boolean) {
    if (showing) onAppUpdateDialogShown() else onAppUpdateDialogHidden()
}

private fun MPVActivity.onAppUpdateDialogShown() {
    if (activityIsDestroying || isFinishing || isDestroyed) return
    clearActivePlayerToast()
    if (appUpdateDialogRestore == null) {
        appUpdateDialogRestore = pauseForDialog()
    }
    if (!overlayChrome.hasOpenDialog && overlayChrome.playerChromeSnapshot == null && isBindingInitialized) {
        overlayChrome.playerChromeSnapshot = capturePlayerChrome()
        applyPlayerDialogChrome(PlayerDialogChrome.HIDE_ALL, animate = false)
    }
}

private fun MPVActivity.onAppUpdateDialogHidden() {
    if (activityIsDestroying || isDestroyed || isFinishing || !activityIsForeground) {
        appUpdateDialogRestore = null
        overlayChrome.drawerReopenPending = false
        return
    }
    appUpdateDialogRestore?.let { restore ->
        appUpdateDialogRestore = null
        restore()
    }
    if (overlayChrome.drawerReopenPending) {
        reopenDrawerIfPending()
        return
    }
    if (!overlayChrome.hasOpenDialog) {
        restorePlayerChromeSnapshotIfIdle()
    }
    refreshVisibleControlsTimeout()
}
