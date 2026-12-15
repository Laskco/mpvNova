package app.mpvnova.player

import android.view.View

internal fun MPVActivity.selectedDpadView(controls: List<View>): View? = when (btnSelected) {
    SKIP_BUTTON_SELECTION_INDEX -> binding.skipSegmentBtn
    UPDATE_BUTTON_SELECTION_INDEX -> binding.updatePromptBtn
    else -> controls.getOrNull(btnSelected)
}
