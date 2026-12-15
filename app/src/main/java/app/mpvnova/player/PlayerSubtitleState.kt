package app.mpvnova.player

import android.view.View
import java.util.concurrent.ConcurrentHashMap

internal class PlayerSubtitleState(
    onUpdateControlsPosition: () -> Unit,
) {
    // Subtitle filter & persistence.
    var persistSubFilters = false
    // SUB_SCALE_STEPS index; default=1.0 at index 10
    var subScaleLevel = DEFAULT_SUB_SCALE_INDEX
    // SUB_POSITION_STEPS index; default=100% at index 125 (the array spans -25%..125%)
    var subPosLevel = DEFAULT_SUB_POSITION_INDEX
    // SUB_POSITION_STEPS index; default=0% at index 25
    var secondaryPosLevel = DEFAULT_SECONDARY_SUB_POSITION_INDEX
    // SUB_WIDTH_STEPS index; default=100% ("Default") at lastIndex
    var subWidthLevel = DEFAULT_SUB_WIDTH_INDEX

    // Companion & custom subtitle style.
    // The custom sub look is always saved, but only applied while the toggle is on.
    var customSubStyleEnabled = false
    var preserveCompanionSubtitleStyle = false
    var subStylePreservingCompanionTrack = false
    var subStyleTextColorIndex = subtitleColorOptionIndex(SUBTITLE_TEXT_COLOR_DEFAULT_ID)
    var subStyleTextOpacityIndex = nearestOpacityIndex(DEFAULT_SUBTITLE_TEXT_OPACITY_PERCENT)
    var subStyleBorderColorIndex = subtitleColorOptionIndex(SUBTITLE_BORDER_COLOR_DEFAULT_ID)
    var subStyleBorderSizeIndex = DEFAULT_SUBTITLE_BORDER_INDEX
    var subStyleBlurIndex = DEFAULT_SUBTITLE_BLUR_INDEX
    var subStyleShadowSizeIndex = DEFAULT_SUBTITLE_SHADOW_SIZE_INDEX
    var subStyleShadowColorIndex = subtitleColorOptionIndex(SUBTITLE_SHADOW_COLOR_DEFAULT_ID)
    var subStyleSpacingIndex = DEFAULT_SUBTITLE_SPACING_INDEX
    var subStyleJustify = DEFAULT_SUBTITLE_JUSTIFY
    var subStyleBgColorIndex = subtitleColorOptionIndex(SUBTITLE_BG_COLOR_DEFAULT_ID)
    var subStyleBgOpacityIndex = nearestOpacityIndex(DEFAULT_SUBTITLE_BG_OPACITY_PERCENT)
    var subStyleEdge = DEFAULT_SUBTITLE_EDGE_STYLE
    var subStyleFontFamily = SUBTITLE_FONT_DEFAULT_FAMILY
    var subStyleBold = false
    var subStyleItalic = false
    var subStyleExtras = SubtitleStyleExtras()
    var subStyleGrayImageSubs = false
    // Forces our style onto ASS subs too; off so their signs and typesetting survive.
    var subStyleOverrideAss = false
    // Strip: removes the script's own styling so our style hits every line, even
    // releases that use named styles instead of "Default" (loses signs/typesetting).
    var subStyleForceAllAss = false
    // Selective: updates ASS style definitions while retaining inline tags and positioning.
    // Mutually exclusive with the two override modes above.
    var subStyleSelectiveAss = false
    // Last style-override signature sent to libass. Style overrides are parsed when a subtitle
    // track loads, so changed values require one sub-reload before they become visible.
    var subStyleAppliedAssOverrides: String? = null
    // Quick-cycle index into the saved presets, and the preset currently being edited.
    var subStylePresetIndex = 0
    var editingSubtitleStylePreset: SubtitleStylePreset? = null
    // The sub-* values from before we touched them, so disabling restores the real baseline.
    var subStyleSavedDefaults: Map<String, String?>? = null
    // Last values pushed for each custom subtitle property so single-slider tweaks only write diffs.
    val subStyleLastWrittenProps: MutableMap<String, String> = ConcurrentHashMap()
    val pendingSubReloadRunnable = Runnable { mpvCommandFireAndForget("sub-reload") }

    // Subtitle controls-lift overlay.
    var subtitleControlsOffsetPercent = 0
    val subtitleControlsPositionRunnable = Runnable { onUpdateControlsPosition() }

    val isCustomStyleActive: Boolean
        get() = customSubStyleEnabled && !subStylePreservingCompanionTrack

    fun resetFilterLevelsToDefaults() {
        subScaleLevel = DEFAULT_SUB_SCALE_INDEX
        subPosLevel = DEFAULT_SUB_POSITION_INDEX
        secondaryPosLevel = DEFAULT_SECONDARY_SUB_POSITION_INDEX
        subWidthLevel = DEFAULT_SUB_WIDTH_INDEX
    }

    fun clampFilterLevels() {
        subScaleLevel = subScaleLevel.coerceIn(0, SUB_SCALE_STEPS.lastIndex)
        subPosLevel = subPosLevel.coerceIn(0, SUB_POSITION_STEPS.lastIndex)
        secondaryPosLevel = secondaryPosLevel.coerceIn(0, SUB_POSITION_STEPS.lastIndex)
        subWidthLevel = subWidthLevel.coerceIn(0, SUB_WIDTH_STEPS.lastIndex)
    }

    // The three ASS-override modes are mutually exclusive; collapse any legacy/loaded combination
    // to a single active mode by precedence (strip > force > selective).
    fun normalizeAssOverrideModes() {
        when {
            subStyleForceAllAss -> {
                subStyleOverrideAss = false
                subStyleSelectiveAss = false
            }
            subStyleOverrideAss -> subStyleSelectiveAss = false
        }
    }

    // Only carries to the next file when persist is on; the saved design sticks around either way.
    fun resetNonPersistedOnFileLoad() {
        if (persistSubFilters) return
        customSubStyleEnabled = false
        subStyleGrayImageSubs = false
        subWidthLevel = DEFAULT_SUB_WIDTH_INDEX
    }

    fun resetEditorStyle(): Boolean {
        val hadGray = subStyleGrayImageSubs
        subStyleTextColorIndex = subtitleColorOptionIndex(SUBTITLE_TEXT_COLOR_DEFAULT_ID)
        subStyleTextOpacityIndex = nearestOpacityIndex(DEFAULT_SUBTITLE_TEXT_OPACITY_PERCENT)
        subStyleBorderColorIndex = subtitleColorOptionIndex(SUBTITLE_BORDER_COLOR_DEFAULT_ID)
        subStyleBorderSizeIndex = DEFAULT_SUBTITLE_BORDER_INDEX
        subStyleBlurIndex = DEFAULT_SUBTITLE_BLUR_INDEX
        subStyleShadowSizeIndex = DEFAULT_SUBTITLE_SHADOW_SIZE_INDEX
        subStyleShadowColorIndex = subtitleColorOptionIndex(SUBTITLE_SHADOW_COLOR_DEFAULT_ID)
        subStyleSpacingIndex = DEFAULT_SUBTITLE_SPACING_INDEX
        subStyleJustify = DEFAULT_SUBTITLE_JUSTIFY
        subStyleBgColorIndex = subtitleColorOptionIndex(SUBTITLE_BG_COLOR_DEFAULT_ID)
        subStyleBgOpacityIndex = nearestOpacityIndex(DEFAULT_SUBTITLE_BG_OPACITY_PERCENT)
        subStyleEdge = DEFAULT_SUBTITLE_EDGE_STYLE
        subStyleFontFamily = SUBTITLE_FONT_DEFAULT_FAMILY
        subStyleBold = false
        subStyleItalic = false
        subStyleOverrideAss = false
        subStyleSelectiveAss = false
        subStyleForceAllAss = false
        subStyleGrayImageSubs = false
        subStyleExtras = SubtitleStyleExtras()
        editingSubtitleStylePreset = null
        return hadGray
    }

    fun applyPreset(preset: SubtitleStylePreset): Boolean {
        subStyleExtras = preset.extras.normalized()
        val grayImageSubsChanged = subStyleGrayImageSubs != preset.grayImageSubs
        subStyleTextColorIndex = subtitleColorOptionIndex(preset.textColorId)
        subStyleTextOpacityIndex = nearestOpacityIndex(preset.textOpacity)
        subStyleBorderColorIndex = subtitleColorOptionIndex(preset.borderColorId)
        subStyleBorderSizeIndex = preset.borderSizeIndex.coerceIn(0, SUBTITLE_BORDER_SIZE_STEPS.lastIndex)
        subStyleBlurIndex = preset.blurIndex.coerceIn(0, SUBTITLE_BLUR_STEPS.lastIndex)
        subStyleShadowSizeIndex = preset.shadowSizeIndex.coerceIn(0, SUBTITLE_SHADOW_SIZE_STEPS.lastIndex)
        subStyleShadowColorIndex = subtitleColorOptionIndex(preset.shadowColorId)
        subStyleBgColorIndex = subtitleColorOptionIndex(preset.bgColorId)
        subStyleBgOpacityIndex = nearestOpacityIndex(preset.bgOpacity)
        subStyleEdge = runCatching { SubtitleEdgeStyle.valueOf(preset.edge) }
            .getOrDefault(DEFAULT_SUBTITLE_EDGE_STYLE)
        subStyleFontFamily = preset.fontFamily.ifEmpty { SUBTITLE_FONT_DEFAULT_FAMILY }
        subStyleBold = preset.bold
        subStyleItalic = preset.italic
        subStyleSpacingIndex = preset.spacingIndex.coerceIn(0, SUBTITLE_SPACING_STEPS.lastIndex)
        subStyleJustify = runCatching { SubtitleJustify.valueOf(preset.justify) }
            .getOrDefault(DEFAULT_SUBTITLE_JUSTIFY)
        subStyleOverrideAss = preset.overrideAss
        subStyleSelectiveAss = preset.selectiveAss
        subStyleForceAllAss = preset.forceAll
        subStyleGrayImageSubs = preset.grayImageSubs
        normalizeAssOverrideModes()
        customSubStyleEnabled = true
        if (preset.includeLayout) {
            subScaleLevel = preset.scaleLevel.coerceIn(0, SUB_SCALE_STEPS.lastIndex)
            subPosLevel = nearestSubPositionIndex(SUB_POSITION_STEPS, preset.posPct)
        }
        return grayImageSubsChanged
    }

    fun cancelControlsPositionUpdate(controlsView: View) {
        controlsView.removeCallbacks(subtitleControlsPositionRunnable)
    }
}
