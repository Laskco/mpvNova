package app.mpvnova.player

import android.os.SystemClock
import android.view.View
import android.widget.RelativeLayout
import androidx.core.view.updateLayoutParams

private const val SKIP_BUTTON_BOTTOM_MARGIN_DP = 112f
private const val SKIP_BUTTON_CONTROLS_GAP_DP = 20f
internal const val SKIP_BUTTON_SELECTION_INDEX = -2

/**
 * The "Skip Intro/Outro/Recap" prompt used by [SkipSegmentsMode.BUTTON]. It stays out of the
 * normal controls list so DOWN still enters the player controls. UP from the seekbar selects it,
 * matching Nuvio's explicit focus routing without trapping the control bar.
 */

internal val MPVActivity.skipButtonVisible: Boolean
    get() = binding.skipSegmentBtn.visibility == View.VISIBLE

internal fun MPVActivity.syncSkipButtonHighlight() {
    val controlsVisible = binding.controls.visibility == View.VISIBLE
    binding.skipSegmentBtn.isSelected = skipButtonVisible &&
        (!controlsVisible || btnSelected == SKIP_BUTTON_SELECTION_INDEX)
}

/** Show the Skip button for [seg]; idempotent while already shown for the same segment. */
internal fun MPVActivity.showSkipButton(seg: SkipSegment) {
    val previousKey = skipSegments.currentButtonSegment?.key()
    val segKey = seg.key()
    skipSegments.currentButtonSegment = seg
    if (previousKey == segKey && skipButtonVisible) return
    if (previousKey != segKey) {
        cancelSkipButtonAutoHide()
        skipSegments.clearPromptDismissals(segKey)
        val label = skipSegmentLabel(seg.type)
        binding.skipSegmentBtnText.setTextIfChanged(label)
        val desc = getString(R.string.skip_button_label, label)
        if (binding.skipSegmentBtn.contentDescription != desc) {
            binding.skipSegmentBtn.contentDescription = desc
        }
    }
    refreshSkipButtonVisibility()
}

internal fun MPVActivity.hideSkipButton() {
    val hasVisibleView = binding.skipSegmentBtn.visibility != View.GONE
    if (skipSegments.currentButtonSegment == null && skipSegments.autoHideDelayMs == null && !hasVisibleView) return
    cancelSkipButtonAutoHide()
    skipSegments.currentButtonSegment = null
    if (btnSelected == SKIP_BUTTON_SELECTION_INDEX) btnSelected = -1
    binding.skipSegmentBtn.isSelected = false
    binding.skipSegmentBtn.setVisibilityIfChanged(View.GONE)
    updatePlayerToastPlacement()
}

/** OK / tap on the Skip button: skip the active segment. */
internal fun MPVActivity.skipFromButton() {
    val seg = skipSegments.currentButtonSegment ?: return
    skipSegments.markSkipped(seg.key())
    performSegmentSkip(seg)
    hideSkipButton()
}

/** Dismiss the prompt without skipping; mark handled so it doesn't immediately re-pop. */
internal fun MPVActivity.dismissSkipButton() {
    val seg = skipSegments.currentButtonSegment ?: return
    skipSegments.dismissedKeys.add(seg.key())
    cancelSkipButtonAutoHide()
    if (btnSelected == SKIP_BUTTON_SELECTION_INDEX) btnSelected = -1
    binding.skipSegmentBtn.isSelected = false
    binding.skipSegmentBtn.setVisibilityIfChanged(View.GONE)
    updatePlayerToastPlacement()
}

internal fun MPVActivity.autoHideSkipButton() {
    skipSegments.autoHideDelayMs = null
    binding.skipSegmentCountdown.clearCountdown()
    val seg = skipSegments.currentButtonSegment ?: return
    skipSegments.autoHiddenKeys.add(seg.key())
    if (btnSelected == SKIP_BUTTON_SELECTION_INDEX) btnSelected = -1
    binding.skipSegmentBtn.isSelected = false
    binding.skipSegmentBtn.setVisibilityIfChanged(View.GONE)
    updatePlayerToastPlacement()
}

internal fun MPVActivity.bindSkipButton() {
    binding.skipSegmentBtn.setOnClickListener { skipFromButton() }
}

internal fun MPVActivity.cancelSkipButtonAutoHide() {
    skipSegments.cancelAutoHide(eventUiHandler)
    binding.skipSegmentCountdown.clearCountdown()
}

internal fun MPVActivity.refreshSkipButtonVisibility() {
    val seg = skipSegments.currentButtonSegment
    if (seg == null) {
        if (binding.skipSegmentBtn.visibility != View.GONE) hideSkipButton()
        return
    }
    if (overlayChrome.hasOpenDialog) {
        cancelSkipButtonAutoHide()
        binding.skipSegmentBtn.setVisibilityIfChanged(View.GONE)
        updatePlayerToastPlacement()
    } else {
        val controlsVisible = binding.controls.visibility == View.VISIBLE
        val shouldShow = skipSegments.shouldShowButtonFor(seg.key(), controlsVisible)

        if (!shouldShow) {
            cancelSkipButtonAutoHide()
            if (btnSelected == SKIP_BUTTON_SELECTION_INDEX) btnSelected = -1
            binding.skipSegmentBtn.isSelected = false
            binding.skipSegmentBtn.setVisibilityIfChanged(View.GONE)
            updatePlayerToastPlacement()
        } else {
            binding.skipSegmentBtn.setVisibilityIfChanged(View.VISIBLE)
            updateSkipButtonPlacement()
            binding.skipSegmentBtn.post { updatePlayerToastPlacement() }
            syncSkipButtonHighlight()
            val autoHideMs = skipSegments.buttonDisplayMode.autoHideMs
            if (controlsVisible || autoHideMs == null) {
                cancelSkipButtonAutoHide()
            } else if (skipSegments.autoHideDelayMs != autoHideMs) {
                cancelSkipButtonAutoHide()
                val hideAtMs = SystemClock.uptimeMillis() + autoHideMs
                binding.skipSegmentCountdown.startCountdown(hideAtMs, autoHideMs)
                skipSegments.scheduleAutoHide(eventUiHandler, autoHideMs, hideAtMs)
            }
        }
    }
}

internal fun MPVActivity.updateSkipButtonPlacement() {
    skipSegments.currentButtonSegment?.let { seg ->
        if (skipSegments.isHandledWithoutRewind(seg.key())) {
            binding.skipSegmentBtn.setVisibilityIfChanged(View.GONE)
        }
    }
    if (binding.skipSegmentBtn.visibility != View.VISIBLE) return

    val controlsVisible = binding.controls.visibility == View.VISIBLE
    val baseMargin = Utils.convertDp(activityContext, SKIP_BUTTON_BOTTOM_MARGIN_DP)
    val controlsGap = Utils.convertDp(activityContext, SKIP_BUTTON_CONTROLS_GAP_DP)
    val controlsHeight = if (controlsVisible) binding.controls.height else 0
    val controlsBottomMargin = (binding.controls.layoutParams as? RelativeLayout.LayoutParams)
        ?.bottomMargin
        ?: 0
    val bottomMargin = if (controlsVisible && controlsHeight > 0) {
        controlsHeight + controlsBottomMargin + controlsGap
    } else {
        baseMargin
    }

    val lp = binding.skipSegmentBtn.layoutParams as? RelativeLayout.LayoutParams
    if (lp != null && lp.bottomMargin != bottomMargin) {
        binding.skipSegmentBtn.updateLayoutParams<RelativeLayout.LayoutParams> {
            this.bottomMargin = bottomMargin
        }
    }

    if (controlsVisible && controlsHeight == 0) {
        binding.controls.post {
            updateSkipButtonPlacement()
            updatePlayerToastPlacement()
        }
    }
}

internal fun MPVActivity.selectPlaybackSeekbarFromSkipButton() {
    val controls = dpadButtons()
    btnSelected = controls.indexOf(binding.playbackSeekbar).takeIf { it >= 0 }
        ?: firstControlButtonIndex(controls)
    binding.skipSegmentBtn.isSelected = false
    updateSelectedDpadButton()
    keepVisibleControlsFresh()
}
