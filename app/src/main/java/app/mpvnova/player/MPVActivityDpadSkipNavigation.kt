package app.mpvnova.player

import android.view.KeyEvent
import android.view.View

internal fun MPVActivity.skipButtonVerticalTarget(
    ev: KeyEvent,
    controls: List<View>,
    current: View?,
    seekbarSelected: Boolean,
): Int? {
    val isUp = ev.keyCode == KeyEvent.KEYCODE_DPAD_UP
    val seekbarBelow = playerUiCustomization.seekbarPosition == PlayerSeekbarPosition.BELOW
    val isPlayerBarButton = current in controls && current !== binding.playbackSeekbar &&
        (topActionsInPlayerBar || (current !== binding.topMenuBtn && current !== binding.topPiPBtn))
    val atUpperPlayerBarRow = if (seekbarBelow) isPlayerBarButton else seekbarSelected
    return when {
        current === binding.skipSegmentBtn || current === binding.updatePromptBtn -> if (isUp) {
            topControlJumpIndex(controls)
        } else {
            upperPlayerBarControlIndex(controls)
        }
        atUpperPlayerBarRow && isUp && skipButtonVisible -> SKIP_BUTTON_SELECTION_INDEX
        atUpperPlayerBarRow && isUp && updatePromptVisible -> UPDATE_BUTTON_SELECTION_INDEX
        else -> null
    }
}
