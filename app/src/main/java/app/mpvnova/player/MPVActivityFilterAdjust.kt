package app.mpvnova.player

import java.util.Locale

internal fun MPVActivity.adjustNightMode(delta: Int, wrap: Boolean = false): MediaPickerDialog.ValueState {
    if (rejectAudioFilterWhilePassthrough()) return currentNightModeState()
    val maxLevel = activeNightModePresetLabelIds(audioFilters.alternativeAudioFilters).lastIndex
    val nextLevel = when {
        wrap -> {
            when {
                audioFilters.nightModeLevel + delta > maxLevel -> 0
                audioFilters.nightModeLevel + delta < 0 -> maxLevel
                else -> audioFilters.nightModeLevel + delta
            }
        }
        else -> (audioFilters.nightModeLevel + delta).coerceIn(0, maxLevel)
    }
    audioFilters.nightModeLevel = nextLevel
    rebuildAudioFilters()
    refreshAllFilterTints()
    writeSettings()
    showToast(
        getString(R.string.btn_night_mode),
        if (isNightModeOn()) getNightModeLabel() else getString(R.string.status_off),
    )
    return currentNightModeState()
}

internal fun MPVActivity.isSubScaleOn() = SUB_SCALE_STEPS[subtitleState.subScaleLevel] != DEFAULT_SUB_SCALE

internal fun MPVActivity.isSubPosOn() = SUB_POSITION_STEPS[subtitleState.subPosLevel] != DEFAULT_SUB_POSITION_PERCENT

internal fun MPVActivity.isSecondaryPosOn() =
    SUB_POSITION_STEPS[subtitleState.secondaryPosLevel] != DEFAULT_SECONDARY_SUB_POSITION_PERCENT

internal fun MPVActivity.isSubWidthOn() = SUB_WIDTH_STEPS[subtitleState.subWidthLevel] != DEFAULT_SUB_WIDTH_PERCENT

internal fun MPVActivity.getSubScaleLabel(): String =
    if (isSubScaleOn()) String.format(Locale.US, "%.2fx", SUB_SCALE_STEPS[subtitleState.subScaleLevel])
    else getString(R.string.sub_scale_default)

internal fun MPVActivity.getSubPosLabel(): String =
    if (isSubPosOn()) "${SUB_POSITION_STEPS[subtitleState.subPosLevel]}%"
    else getString(R.string.sub_pos_default)

internal fun MPVActivity.getSecondaryPosLabel(): String =
    if (isSecondaryPosOn()) "${SUB_POSITION_STEPS[subtitleState.secondaryPosLevel]}%"
    else getString(R.string.sub_pos_default)

internal fun MPVActivity.getSubWidthLabel(): String =
    if (isSubWidthOn()) "${SUB_WIDTH_STEPS[subtitleState.subWidthLevel]}%"
    else getString(R.string.sub_width_default)
