package app.mpvnova.player

import android.view.KeyEvent
import android.view.View

internal fun MPVActivity.interceptDpadWithoutControls(ev: KeyEvent): Boolean {
    return when (ev.keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
            if (ev.action == KeyEvent.ACTION_DOWN) {
                showControls()
                val controls = dpadButtons()
                if (controls.isNotEmpty()) {
                    activateDpadSelection(ev, controls)
                    requestFirstControlFocusIfNeeded()
                }
            }
            true
        }
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
            // With "let mpv handle seek keys" on, don't grab LEFT/RIGHT: return false so
            // dispatchKeyEvent forwards them to libmpv (player.onKey), matching mpv-android
            // so mpv's own input.conf seeks them. Off keeps mpvNova's built-in seek.
            if (seekKeysUseInputConf) {
                false
            } else {
                when (ev.action) {
                    KeyEvent.ACTION_DOWN -> seekFromHiddenControls(ev)
                    KeyEvent.ACTION_UP -> commitPendingSeekbarSeek()
                }
                true
            }
        }
        else -> false
    }
}

internal fun MPVActivity.activateDpadSelection(ev: KeyEvent, controls: List<View>) {
    val seekbarBelow = playerUiCustomization.seekbarPosition == PlayerSeekbarPosition.BELOW
    val towardSeekbar = (ev.keyCode == KeyEvent.KEYCODE_DPAD_UP) != seekbarBelow
    btnSelected = if (towardSeekbar) {
        controls.indexOf(binding.playbackSeekbar).takeIf { it >= 0 } ?: firstControlButtonIndex(controls)
    } else {
        firstControlButtonIndex(controls)
    }
    updateSelectedDpadButton()
}

internal fun MPVActivity.requestFirstControlFocusIfNeeded() {
    // No framework requestFocus — isSelected drives the highlight via
    // state_selected. Just defer a refresh until after the visibility-pass layout.
    binding.controls.post {
        if (btnSelected != -1 && binding.controls.visibility == View.VISIBLE) {
            updateSelectedDpadButton()
        }
    }
}

internal fun MPVActivity.interceptDpadActivation(ev: KeyEvent, controls: List<View>): Boolean {
    val activatesSeekbar =
        (ev.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || ev.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
            !seekKeysUseInputConf &&
            controls.firstOrNull() === binding.playbackSeekbar
    return when {
        activatesSeekbar -> {
            if (ev.action == KeyEvent.ACTION_DOWN) {
                btnSelected = 0
                updateSelectedDpadButton(controls)
                seekPlaybackFromDpad(
                    seekDeltaFromDpadEvent(ev),
                    baseOnVisibleSeekbar = true,
                )
                keepVisibleControlsFresh()
            }
            true
        }
        ev.keyCode != KeyEvent.KEYCODE_DPAD_UP && ev.keyCode != KeyEvent.KEYCODE_DPAD_DOWN -> false
        else -> activateOrHideControlsFromVerticalDpad(ev, controls)
    }
}

internal fun MPVActivity.interceptActiveDpad(ev: KeyEvent, controls: List<View>): Boolean {
    val selectedView = selectedDpadView(controls)
    val seekbarSelected = selectedView === binding.playbackSeekbar
    return when (ev.keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
            handleVerticalDpad(ev, seekbarSelected, controls)
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT ->
            handleHorizontalDpad(ev, seekbarSelected, controls)
        KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER ->
            handleCenterDpad(ev, seekbarSelected, controls)
        else -> false
    }
}

internal fun MPVActivity.handleVerticalDpad(
    ev: KeyEvent,
    seekbarSelected: Boolean,
    controls: List<View>
): Boolean {
    if (ev.action == KeyEvent.ACTION_DOWN) {
        if (seekbarSelected)
            commitPendingSeekbarSeek()
        btnSelected = nextSelectionForVerticalDpad(ev, seekbarSelected, controls)
        updateSelectedDpadButton(controls)
        if (btnSelected == -1) hideControlsFade() else keepVisibleControlsFresh()
    }
    return true
}

@Suppress("ReturnCount")
private fun MPVActivity.nextSelectionForVerticalDpad(
    ev: KeyEvent,
    seekbarSelected: Boolean,
    controls: List<View>,
): Int {
    val current = selectedDpadView(controls)
    skipButtonVerticalTarget(ev, controls, current, seekbarSelected)?.let { return it }
    if (!topActionsInPlayerBar && (current === binding.topMenuBtn || current === binding.topPiPBtn)) {
        return if (ev.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) upperPlayerBarControlIndex(controls) else -1
    }
    val isUp = ev.keyCode == KeyEvent.KEYCODE_DPAD_UP
    val seekbarBelow = playerUiCustomization.seekbarPosition == PlayerSeekbarPosition.BELOW
    if (seekbarSelected) {
        if (isUp == seekbarBelow) return if (controls.size > 1) firstControlButtonIndex(controls) else -1
        return if (isUp) topControlJumpIndex(controls) else -1
    }
    val seekbarIndex = controls.indexOf(binding.playbackSeekbar)
    if (seekbarIndex < 0) return if (isUp) topControlJumpIndex(controls) else -1
    if (isUp != seekbarBelow) return seekbarIndex
    return if (isUp) topControlJumpIndex(controls) else -1
}

internal fun MPVActivity.handleHorizontalDpad(
    ev: KeyEvent,
    seekbarSelected: Boolean,
    controls: List<View>
): Boolean {
    when (ev.action) {
        KeyEvent.ACTION_DOWN -> {
            if (seekbarSelected) {
                seekPlaybackFromDpad(
                    seekDeltaFromDpadEvent(ev),
                    baseOnVisibleSeekbar = true
                )
                keepVisibleControlsFresh()
            } else if (btnSelected == SKIP_BUTTON_SELECTION_INDEX) {
                if (ev.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && updatePromptVisible) {
                    btnSelected = UPDATE_BUTTON_SELECTION_INDEX
                    updateSelectedDpadButton(controls)
                }
                keepVisibleControlsFresh()
            } else if (btnSelected == UPDATE_BUTTON_SELECTION_INDEX) {
                if (ev.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && skipButtonVisible) {
                    btnSelected = SKIP_BUTTON_SELECTION_INDEX
                    updateSelectedDpadButton(controls)
                }
                keepVisibleControlsFresh()
            } else {
                val direction = if (ev.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                val count = controls.size
                btnSelected = (count + btnSelected + direction) % count
                updateSelectedDpadButton(controls)
                // Skip showControls() — already visible. Just bump the timer:
                // at ~10 presses/sec the alpha/clock/post work would starve
                // the SW Hi10p decoder.
                refreshVisibleControlsTimeout()
            }
        }
        KeyEvent.ACTION_UP -> {
            if (seekbarSelected) {
                commitPendingSeekbarSeek()
                keepVisibleControlsFresh()
            } else {
                // Selection/visibility already set by ACTION_DOWN — just bump the timer.
                refreshVisibleControlsTimeout()
            }
        }
    }
    return true
}

internal fun MPVActivity.handleCenterDpad(
    ev: KeyEvent,
    seekbarSelected: Boolean,
    controls: List<View>
): Boolean {
    if (seekbarSelected)
        return false

    return when (ev.action) {
        KeyEvent.ACTION_DOWN -> {
            if (ev.repeatCount == 0) {
                val view = selectedDpadView(controls)
                cancelPendingDpadLongClick()
                if (view != null && !view.isLongClickable) {
                    view.performClick()
                    keepVisibleControlsFresh(allowAutoPause = view !== binding.playBtn)
                } else {
                    scheduleDpadLongClick(view)
                    keepVisibleControlsFresh()
                }
            } else {
                keepVisibleControlsFresh()
            }
            true
        }
        KeyEvent.ACTION_UP -> {
            val pendingView = pendingDpadLongClickView
            val wasLongClick = dpadLongClickPerformed
            cancelPendingDpadLongClick()
            if (pendingView != null && !wasLongClick && pendingView === selectedDpadView(controls)) {
                pendingView.performClick()
                keepVisibleControlsFresh()
            } else if (wasLongClick) {
                keepVisibleControlsFresh()
            }
            true
        }
        else -> true
    }
}

private fun MPVActivity.scheduleDpadLongClick(view: View?) {
    cancelPendingDpadLongClick()
    if (view == null || !view.isLongClickable)
        return

    val runnable = Runnable {
        val canPerform = activityIsForeground && !isFinishing && pendingDpadLongClickView === view
        if (canPerform && view.performLongClick()) {
            dpadLongClickPerformed = true
            showControls()
        }
        pendingDpadLongClickView = null
        pendingDpadLongClickRunnable = null
    }
    pendingDpadLongClickView = view
    pendingDpadLongClickRunnable = runnable
    view.postDelayed(runnable, DPAD_LONG_PRESS_MS)
}

internal fun MPVActivity.cancelPendingDpadLongClick() {
    val view = pendingDpadLongClickView
    val runnable = pendingDpadLongClickRunnable
    if (view != null && runnable != null)
        view.removeCallbacks(runnable)
    pendingDpadLongClickView = null
    pendingDpadLongClickRunnable = null
    dpadLongClickPerformed = false
}
