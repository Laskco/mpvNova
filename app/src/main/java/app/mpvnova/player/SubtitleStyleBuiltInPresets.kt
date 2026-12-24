package app.mpvnova.player

import android.content.Context
import androidx.annotation.StringRes

private const val ANIME_STREAM_PREFERRED_FONT = "Trebuchet MS"
private const val ANIME_STREAM_FALLBACK_FONT = "Fira Sans"
private const val ANIME_STREAM_BORDER_SIZE_INDEX = 4
private const val ANIME_STREAM_SCALE_LEVEL = 14
private const val HIGH_CONTRAST_SCALE_LEVEL = 13

internal enum class SubtitleStyleBuiltInPreset(
    @param:StringRes val labelRes: Int,
    @param:StringRes val summaryRes: Int,
) {
    ANIME_STREAM(R.string.sub_preset_anime_stream, R.string.sub_preset_anime_stream_summary),
    CLASSIC_WHITE(R.string.sub_preset_classic_white, R.string.sub_preset_classic_white_summary),
    ANIME_CRISP(R.string.sub_preset_anime_crisp, R.string.sub_preset_anime_crisp_summary),
    COMPACT_DIALOGUE(R.string.sub_preset_compact_dialogue, R.string.sub_preset_compact_dialogue_summary),
    CINEMA_YELLOW(R.string.sub_preset_cinema_yellow, R.string.sub_preset_cinema_yellow_summary),
    OLED_SOFT(R.string.sub_preset_oled_soft, R.string.sub_preset_oled_soft_summary),
    CINEMA_SERIF(R.string.sub_preset_cinema_serif, R.string.sub_preset_cinema_serif_summary),
    BROADCAST_BOX(R.string.sub_preset_broadcast_box, R.string.sub_preset_broadcast_box_summary),
    HIGH_CONTRAST(R.string.sub_preset_high_contrast, R.string.sub_preset_high_contrast_summary),
    CAPTION_MONO(R.string.sub_preset_caption_mono, R.string.sub_preset_caption_mono_summary),
}

internal fun MPVActivity.resolveSubtitleBuiltInPreset(preset: SubtitleStyleBuiltInPreset): SubtitleStylePreset {
    val preferredAnimeFont = if (
        subtitleFontChoices().any { it.family.equals(ANIME_STREAM_PREFERRED_FONT, ignoreCase = true) }
    ) {
        ANIME_STREAM_PREFERRED_FONT
    } else {
        ANIME_STREAM_FALLBACK_FONT
    }
    return subtitleStyleBuiltInPreset(this, preset, preferredAnimeFont)
}

@Suppress("LongMethod", "MagicNumber")
internal fun subtitleStyleBuiltInPreset(
    context: Context,
    preset: SubtitleStyleBuiltInPreset,
    preferredAnimeFont: String = ANIME_STREAM_FALLBACK_FONT,
): SubtitleStylePreset {
    val name = context.getString(preset.labelRes)
    return when (preset) {
        SubtitleStyleBuiltInPreset.ANIME_STREAM -> builtInPreset(
            name = name,
            borderSizeIndex = ANIME_STREAM_BORDER_SIZE_INDEX,
            blurIndex = 1,
            fontFamily = preferredAnimeFont,
            bold = true,
            italic = true,
            overrideAss = true,
            grayImageSubs = true,
            includeLayout = true,
            scaleLevel = ANIME_STREAM_SCALE_LEVEL,
            posPct = DEFAULT_SUB_POSITION_PERCENT,
        )
        SubtitleStyleBuiltInPreset.CLASSIC_WHITE -> builtInPreset(
            name = name,
            borderSizeIndex = 3,
            blurIndex = 1,
            fontFamily = "Open Sans",
        )
        SubtitleStyleBuiltInPreset.ANIME_CRISP -> builtInPreset(
            name = name,
            borderSizeIndex = 3,
            blurIndex = 1,
            fontFamily = "Fira Sans",
            bold = true,
        )
        SubtitleStyleBuiltInPreset.COMPACT_DIALOGUE -> builtInPreset(
            name = name,
            borderSizeIndex = 3,
            blurIndex = 1,
            fontFamily = "Roboto Condensed",
            bold = true,
        )
        SubtitleStyleBuiltInPreset.CINEMA_YELLOW -> builtInPreset(
            name = name,
            textColorId = "yellow",
            borderSizeIndex = 2,
            blurIndex = 1,
            shadowSizeIndex = 2,
            edge = SubtitleEdgeStyle.DROP_SHADOW,
            fontFamily = "Lato",
            bold = true,
            extras = SubtitleStyleExtras(outlineOpacity = 90, shadowOpacity = 85),
        )
        SubtitleStyleBuiltInPreset.OLED_SOFT -> builtInPreset(
            name = name,
            textOpacity = 80,
            borderSizeIndex = 3,
            blurIndex = 1,
            fontFamily = "Open Sans",
            grayImageSubs = true,
            extras = SubtitleStyleExtras(outlineOpacity = 80),
        )
        SubtitleStyleBuiltInPreset.CINEMA_SERIF -> builtInPreset(
            name = name,
            textOpacity = 90,
            borderSizeIndex = 2,
            blurIndex = 1,
            shadowSizeIndex = 2,
            edge = SubtitleEdgeStyle.DROP_SHADOW,
            fontFamily = "Tinos",
            spacingIndex = 1,
            extras = SubtitleStyleExtras(outlineOpacity = 85, shadowOpacity = 80),
        )
        SubtitleStyleBuiltInPreset.BROADCAST_BOX -> builtInPreset(
            name = name,
            borderSizeIndex = 2,
            shadowSizeIndex = 0,
            bgOpacity = 70,
            edge = SubtitleEdgeStyle.NONE,
            fontFamily = "Fira Sans",
            bold = true,
        )
        SubtitleStyleBuiltInPreset.HIGH_CONTRAST -> builtInPreset(
            name = name,
            borderSizeIndex = 2,
            shadowSizeIndex = 0,
            bgOpacity = 90,
            edge = SubtitleEdgeStyle.NONE,
            fontFamily = "Atkinson Hyperlegible",
            bold = true,
            spacingIndex = 1,
            includeLayout = true,
            scaleLevel = HIGH_CONTRAST_SCALE_LEVEL,
            posPct = DEFAULT_SUB_POSITION_PERCENT,
        )
        SubtitleStyleBuiltInPreset.CAPTION_MONO -> builtInPreset(
            name = name,
            borderSizeIndex = 2,
            shadowSizeIndex = 0,
            bgOpacity = 80,
            edge = SubtitleEdgeStyle.NONE,
            fontFamily = "IBM Plex Mono",
            spacingIndex = 1,
        )
    }
}

@Suppress("LongParameterList")
private fun builtInPreset(
    name: String,
    textColorId: String = SUBTITLE_TEXT_COLOR_DEFAULT_ID,
    textOpacity: Int = DEFAULT_SUBTITLE_TEXT_OPACITY_PERCENT,
    borderColorId: String = SUBTITLE_BORDER_COLOR_DEFAULT_ID,
    borderSizeIndex: Int = DEFAULT_SUBTITLE_BORDER_INDEX,
    blurIndex: Int = DEFAULT_SUBTITLE_BLUR_INDEX,
    shadowSizeIndex: Int = DEFAULT_SUBTITLE_SHADOW_SIZE_INDEX,
    shadowColorId: String = SUBTITLE_SHADOW_COLOR_DEFAULT_ID,
    bgColorId: String = SUBTITLE_BG_COLOR_DEFAULT_ID,
    bgOpacity: Int = DEFAULT_SUBTITLE_BG_OPACITY_PERCENT,
    edge: SubtitleEdgeStyle = DEFAULT_SUBTITLE_EDGE_STYLE,
    fontFamily: String = SUBTITLE_FONT_DEFAULT_FAMILY,
    bold: Boolean = false,
    italic: Boolean = false,
    spacingIndex: Int = DEFAULT_SUBTITLE_SPACING_INDEX,
    overrideAss: Boolean = false,
    grayImageSubs: Boolean = false,
    includeLayout: Boolean = false,
    scaleLevel: Int = DEFAULT_SUB_SCALE_INDEX,
    posPct: Int = DEFAULT_SUB_POSITION_PERCENT,
    extras: SubtitleStyleExtras = SubtitleStyleExtras(),
) = SubtitleStylePreset(
    name = name,
    textColorId = textColorId,
    textOpacity = textOpacity,
    borderColorId = borderColorId,
    borderSizeIndex = borderSizeIndex,
    blurIndex = blurIndex,
    shadowSizeIndex = shadowSizeIndex,
    shadowColorId = shadowColorId,
    bgColorId = bgColorId,
    bgOpacity = bgOpacity,
    edge = edge.name,
    fontFamily = fontFamily,
    bold = bold,
    italic = italic,
    spacingIndex = spacingIndex,
    justify = DEFAULT_SUBTITLE_JUSTIFY.name,
    overrideAss = overrideAss,
    selectiveAss = false,
    forceAll = false,
    grayImageSubs = grayImageSubs,
    includeLayout = includeLayout,
    scaleLevel = scaleLevel,
    posPct = posPct,
    extras = extras.normalized(),
)

internal fun MPVActivity.matchesSubtitleStylePreset(preset: SubtitleStylePreset): Boolean =
    matchesSubtitleColorsAndEdges(preset) &&
        matchesSubtitleTypographyAndOverrides(preset) &&
        matchesSubtitleLayout(preset)

private fun MPVActivity.matchesSubtitleColorsAndEdges(preset: SubtitleStylePreset): Boolean = with(subtitleState) {
    SUBTITLE_COLOR_OPTIONS[subStyleTextColorIndex].id == preset.textColorId &&
        SUBTITLE_OPACITY_PERCENT_STEPS[subStyleTextOpacityIndex] == preset.textOpacity &&
        SUBTITLE_COLOR_OPTIONS[subStyleBorderColorIndex].id == preset.borderColorId &&
        subStyleBorderSizeIndex == preset.borderSizeIndex.coerceIn(0, SUBTITLE_BORDER_SIZE_STEPS.lastIndex) &&
        subStyleBlurIndex == preset.blurIndex.coerceIn(0, SUBTITLE_BLUR_STEPS.lastIndex) &&
        subStyleShadowSizeIndex == preset.shadowSizeIndex.coerceIn(0, SUBTITLE_SHADOW_SIZE_STEPS.lastIndex) &&
        SUBTITLE_COLOR_OPTIONS[subStyleShadowColorIndex].id == preset.shadowColorId &&
        SUBTITLE_COLOR_OPTIONS[subStyleBgColorIndex].id == preset.bgColorId &&
        SUBTITLE_OPACITY_PERCENT_STEPS[subStyleBgOpacityIndex] == preset.bgOpacity &&
        subStyleEdge.name == preset.edge
}

private fun MPVActivity.matchesSubtitleTypographyAndOverrides(preset: SubtitleStylePreset): Boolean =
    with(subtitleState) {
        subStyleFontFamily.equals(preset.fontFamily.ifEmpty { SUBTITLE_FONT_DEFAULT_FAMILY }, ignoreCase = true) &&
            subStyleBold == preset.bold &&
            subStyleItalic == preset.italic &&
            subStyleSpacingIndex == preset.spacingIndex.coerceIn(0, SUBTITLE_SPACING_STEPS.lastIndex) &&
            subStyleJustify.name == preset.justify &&
            subStyleOverrideAss == preset.overrideAss &&
            subStyleSelectiveAss == preset.selectiveAss &&
            subStyleForceAllAss == preset.forceAll &&
            subStyleGrayImageSubs == preset.grayImageSubs &&
            subStyleExtras.normalized() == preset.extras.normalized()
    }

private fun MPVActivity.matchesSubtitleLayout(preset: SubtitleStylePreset): Boolean = with(subtitleState) {
    !preset.includeLayout || (
        subScaleLevel == preset.scaleLevel.coerceIn(0, SUB_SCALE_STEPS.lastIndex) &&
            subPosLevel == nearestSubPositionIndex(SUB_POSITION_STEPS, preset.posPct)
        )
}
