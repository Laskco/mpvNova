package app.mpvnova.player

internal fun MPVActivity.adjustSubtitleStyle(
    control: SubtitleStyleDialog.Control,
    delta: Int,
): SubtitleStyleDialog.State {
    if (!adjustSubtitleColorControl(control, delta) && !adjustSubtitleToggleControl(control))
        adjustSubtitleValueControl(control, delta)
    applyCustomSubtitleStyle()
    if (control == SubtitleStyleDialog.Control.IMAGE_SUB_GRAYSCALE)
        rebuildSelectedSubtitleTracks()
    writeSubtitleStyleSettings()
    return subtitleStyleState()
}

// mpv applies sub-gray while decoding each bitmap subtitle palette. The option does not request a
// decoder rebuild by itself, and sub-reload only reloads external subtitle files. Re-selecting the
// active tracks rebuilds embedded PGS/DVD subtitle decoders without changing the user's choices.
internal fun MPVActivity.rebuildSelectedSubtitleTracks() {
    val primarySid = psc.sid
    val secondarySid = psc.secondarySid
    if (primarySid == -1 && secondarySid == -1)
        return

    if (secondarySid != -1)
        mpvSetPropertyAsync("secondary-sid", "no")
    if (primarySid != -1)
        mpvSetPropertyAsync("sid", "no")

    if (primarySid != -1)
        mpvSetPropertyAsync("sid", primarySid)
    if (secondarySid != -1)
        mpvSetPropertyAsync("secondary-sid", secondarySid)
}

// Colors and the cycling enums (edge, justify). Returns false for anything else.
private fun MPVActivity.adjustSubtitleColorControl(
    control: SubtitleStyleDialog.Control,
    delta: Int,
): Boolean {
    val state = subtitleState
    when (control) {
        SubtitleStyleDialog.Control.TEXT_COLOR ->
            state.subStyleTextColorIndex = wrapIndex(state.subStyleTextColorIndex, delta, SUBTITLE_COLOR_OPTIONS.size)
        SubtitleStyleDialog.Control.OUTLINE_COLOR ->
            state.subStyleBorderColorIndex = wrapIndex(
                state.subStyleBorderColorIndex,
                delta,
                SUBTITLE_COLOR_OPTIONS.size,
            )
        SubtitleStyleDialog.Control.SHADOW_COLOR ->
            state.subStyleShadowColorIndex = wrapIndex(
                state.subStyleShadowColorIndex,
                delta,
                SUBTITLE_COLOR_OPTIONS.size,
            )
        SubtitleStyleDialog.Control.BG_COLOR ->
            state.subStyleBgColorIndex = wrapIndex(state.subStyleBgColorIndex, delta, SUBTITLE_COLOR_OPTIONS.size)
        SubtitleStyleDialog.Control.EDGE ->
            state.subStyleEdge = SubtitleEdgeStyle.entries[
                wrapIndex(state.subStyleEdge.ordinal, delta, SubtitleEdgeStyle.entries.size)
            ]
        SubtitleStyleDialog.Control.JUSTIFY ->
            state.subStyleJustify = SubtitleJustify.entries[
                wrapIndex(state.subStyleJustify.ordinal, delta, SubtitleJustify.entries.size)
            ]
        else -> return false
    }
    return true
}

// Plain on/off toggles, including the mutually-exclusive ASS-override modes. False for the rest.
private fun MPVActivity.adjustSubtitleToggleControl(control: SubtitleStyleDialog.Control): Boolean {
    val state = subtitleState
    when (control) {
        SubtitleStyleDialog.Control.MASTER -> state.customSubStyleEnabled = !state.customSubStyleEnabled
        SubtitleStyleDialog.Control.IMAGE_SUB_GRAYSCALE -> state.subStyleGrayImageSubs = !state.subStyleGrayImageSubs
        SubtitleStyleDialog.Control.BOLD -> state.subStyleBold = !state.subStyleBold
        SubtitleStyleDialog.Control.ITALIC -> state.subStyleItalic = !state.subStyleItalic
        SubtitleStyleDialog.Control.OVERRIDE_ASS -> setAssOverrideMode(AssOverrideMode.OVERRIDE)
        SubtitleStyleDialog.Control.SELECTIVE_ASS -> setAssOverrideMode(AssOverrideMode.SELECTIVE)
        SubtitleStyleDialog.Control.FORCE_ALL_ASS -> setAssOverrideMode(AssOverrideMode.FORCE_ALL)
        else -> return false
    }
    return true
}

private fun MPVActivity.adjustSubtitleValueControl(
    control: SubtitleStyleDialog.Control,
    delta: Int,
) {
    val state = subtitleState
    when (control) {
        SubtitleStyleDialog.Control.TEXT_OPACITY ->
            state.subStyleTextOpacityIndex = clampIndex(
                state.subStyleTextOpacityIndex,
                delta,
                SUBTITLE_OPACITY_PERCENT_STEPS.size,
            )
        SubtitleStyleDialog.Control.OUTLINE_SIZE ->
            state.subStyleBorderSizeIndex = clampIndex(
                state.subStyleBorderSizeIndex,
                delta,
                SUBTITLE_BORDER_SIZE_STEPS.size,
            )
        SubtitleStyleDialog.Control.BLUR ->
            state.subStyleBlurIndex = clampIndex(state.subStyleBlurIndex, delta, SUBTITLE_BLUR_STEPS.size)
        SubtitleStyleDialog.Control.SHADOW_SIZE ->
            state.subStyleShadowSizeIndex = clampIndex(
                state.subStyleShadowSizeIndex,
                delta,
                SUBTITLE_SHADOW_SIZE_STEPS.size,
            )
        SubtitleStyleDialog.Control.BG_OPACITY ->
            state.subStyleBgOpacityIndex = clampIndex(
                state.subStyleBgOpacityIndex,
                delta,
                SUBTITLE_OPACITY_PERCENT_STEPS.size,
            )
        SubtitleStyleDialog.Control.SPACING ->
            state.subStyleSpacingIndex = clampIndex(state.subStyleSpacingIndex, delta, SUBTITLE_SPACING_STEPS.size)
        SubtitleStyleDialog.Control.FONT -> adjustSubtitleFont(delta)
        SubtitleStyleDialog.Control.SCALE -> adjustSubScale(delta)
        SubtitleStyleDialog.Control.POSITION -> adjustSubPos(delta)
        else -> adjustSubtitleExtras(control, delta)
    }
}

private enum class AssOverrideMode { OVERRIDE, SELECTIVE, FORCE_ALL }

// Toggle one ASS-override mode. The three are mutually exclusive, so turning one on clears the
// other two; clicking the active mode turns it off (back to "scale").
private fun MPVActivity.setAssOverrideMode(mode: AssOverrideMode) {
    val state = subtitleState
    val turningOn = when (mode) {
        AssOverrideMode.OVERRIDE -> !state.subStyleOverrideAss
        AssOverrideMode.SELECTIVE -> !state.subStyleSelectiveAss
        AssOverrideMode.FORCE_ALL -> !state.subStyleForceAllAss
    }
    state.subStyleOverrideAss = turningOn && mode == AssOverrideMode.OVERRIDE
    state.subStyleSelectiveAss = turningOn && mode == AssOverrideMode.SELECTIVE
    state.subStyleForceAllAss = turningOn && mode == AssOverrideMode.FORCE_ALL
}

private fun MPVActivity.adjustSubtitleFont(delta: Int) {
    val choices = subtitleFontChoices()
    val current = choices.indexOfFirst { it.family == subtitleState.subStyleFontFamily }.coerceAtLeast(0)
    subtitleState.subStyleFontFamily = choices[wrapIndex(current, delta, choices.size)].family
}

private fun wrapIndex(current: Int, delta: Int, size: Int): Int = ((current + delta) % size + size) % size

private fun clampIndex(current: Int, delta: Int, size: Int): Int = (current + delta).coerceIn(0, size - 1)
