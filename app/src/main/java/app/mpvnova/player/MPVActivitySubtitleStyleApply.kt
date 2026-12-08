package app.mpvnova.player

import androidx.preference.PreferenceManager.getDefaultSharedPreferences

private val SUB_STYLE_PROPS = listOf(
    "sub-color",
    "sub-border-color",
    "sub-border-size",
    "sub-blur",
    "sub-back-color",
    "sub-border-style",
    "sub-shadow-offset",
    "sub-shadow-color",
    "sub-spacing",
    "sub-justify",
    "sub-ass-justify",
    "sub-font",
    "sub-bold",
    "sub-italic",
    "sub-ass-override",
    "sub-ass-style-overrides",
    "sub-font-size",
    "sub-hinting",
    "sub-line-spacing",
    "sub-margin-x",
    "sub-align-x",
)

private const val SUB_SHADOW_OFFSET_OFF = 0.0
private const val SUB_TRANSPARENT = 0x000000

internal fun MPVActivity.applyCustomSubtitleStyle(
    preserveCompanionTrack: Boolean = shouldPreserveSelectedSubtitleStyle(),
    preLoad: Boolean = false,
) {
    subtitleState.subStylePreservingCompanionTrack = preserveCompanionTrack
    val styleEnabled = subtitleState.isCustomStyleActive
    if (styleEnabled || subtitleState.subStylePreservingCompanionTrack || isSubWidthOn())
        snapshotSubStyleBaselineIfNeeded()
    if (styleEnabled) {
        writeCustomSubtitleStyle()
    } else {
        restoreSubStyleBaseline()
    }
    if (subtitleState.subStylePreservingCompanionTrack)
        mpvSetPropertyString("sub-ass-override", "no")
    applySubMarginX(styleEnabled)
    val graySubs = subtitleState.subStyleGrayImageSubs && !subtitleState.subStylePreservingCompanionTrack
    mpvSetPropertyString("sub-gray", if (graySubs) "yes" else "no")
    applyAssStyleOverrides(styleEnabled, preLoad = preLoad)
}

// Only carries to the next file when persist is on; the saved design sticks around either way.
internal fun MPVActivity.applyCustomSubtitleStyleOnFileLoad(preLoad: Boolean = false) {
    subtitleState.resetNonPersistedOnFileLoad()
    applyCustomSubtitleStyle(preLoad = preLoad)
}

internal fun MPVActivity.snapshotSubStyleBaselineIfNeeded() {
    if (subtitleState.subStyleSavedDefaults != null) return
    subtitleState.subStyleSavedDefaults = SUB_STYLE_PROPS.associateWith { mpvGetPropertyString(it) }
}

private fun MPVActivity.restoreSubStyleBaseline() {
    val saved = subtitleState.subStyleSavedDefaults ?: return
    for ((key, value) in saved) {
        if (value != null && !(subtitleState.subStylePreservingCompanionTrack && key == "sub-ass-style-overrides"))
            mpvSetPropertyString(key, value)
    }
}

private fun MPVActivity.writeCustomSubtitleStyle() {
    val state = subtitleState
    val textColor = SUBTITLE_COLOR_OPTIONS[state.subStyleTextColorIndex]
    val textOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleTextOpacityIndex]
    mpvSetPropertyString("sub-color", mpvSubtitleColor(textColor.rgb, textOpacity))

    val borderColor = SUBTITLE_COLOR_OPTIONS[state.subStyleBorderColorIndex]
    mpvSetPropertyString("sub-border-color", mpvSubtitleColor(borderColor.rgb, state.subStyleExtras.outlineOpacity))
    mpvSetPropertyDouble("sub-border-size", SUBTITLE_BORDER_SIZE_STEPS[state.subStyleBorderSizeIndex])
    mpvSetPropertyDouble("sub-blur", SUBTITLE_BLUR_STEPS[state.subStyleBlurIndex])

    val bgOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleBgOpacityIndex]
    if (bgOpacity > 0) {
        // Background box and outline/edge are mutually exclusive modes.
        val bgColor = SUBTITLE_COLOR_OPTIONS[state.subStyleBgColorIndex]
        mpvSetPropertyString("sub-border-style", "background-box")
        mpvSetPropertyString("sub-back-color", mpvSubtitleColor(bgColor.rgb, bgOpacity))
        mpvSetPropertyDouble("sub-shadow-offset", SUB_SHADOW_OFFSET_OFF)
    } else {
        mpvSetPropertyString("sub-border-style", "outline-and-shadow")
        mpvSetPropertyString("sub-back-color", mpvSubtitleColor(SUB_TRANSPARENT, 0))
        applySubEdge()
    }

    mpvSetPropertyDouble("sub-spacing", SUBTITLE_SPACING_STEPS[state.subStyleSpacingIndex])
    mpvSetPropertyString("sub-justify", state.subStyleJustify.mpvValue)
    mpvSetPropertyString("sub-ass-justify", if (state.subStyleJustify == SubtitleJustify.AUTO) "no" else "yes")

    applySubFont()
    state.subStyleExtras.mpvOptions().forEach { (property, custom) ->
        (custom ?: state.subStyleSavedDefaults?.get(property))?.let { mpvSetPropertyString(property, it) }
    }
    mpvSetPropertyString("sub-bold", if (state.subStyleBold) "yes" else "no")
    mpvSetPropertyString("sub-italic", if (state.subStyleItalic) "yes" else "no")
    // Mutually-exclusive ASS override levels (at most one is on):
    //  "force" = restyle every ASS style, signs included (positioning kept).
    //  "scale" = preserve inline ASS tags/positioning while our style-definition overrides
    //            restyle named styles; also keeps the user's subtitle scale active.
    //  "strip" = remove the script's own styling so our style lands on EVERY line, even releases
    //            that put dialogue on named styles instead of "Default" (also flattens typesetting).
    val assOverride = when {
        state.subStyleForceAllAss -> "strip"
        state.subStyleOverrideAss -> "force"
        state.subStyleSelectiveAss -> "scale"
        else -> "scale"
    }
    mpvSetPropertyString("sub-ass-override", assOverride)
}

private fun MPVActivity.applySubEdge() {
    val state = subtitleState
    when (state.subStyleEdge) {
        SubtitleEdgeStyle.NONE -> {
            mpvSetPropertyDouble("sub-border-size", 0.0)
            mpvSetPropertyDouble("sub-shadow-offset", SUB_SHADOW_OFFSET_OFF)
        }
        SubtitleEdgeStyle.OUTLINE -> {
            mpvSetPropertyDouble("sub-shadow-offset", SUB_SHADOW_OFFSET_OFF)
        }
        SubtitleEdgeStyle.DROP_SHADOW -> {
            val shadowColor = SUBTITLE_COLOR_OPTIONS[state.subStyleShadowColorIndex]
            val shadowOpacity = state.subStyleExtras.shadowOpacity
            mpvSetPropertyString("sub-shadow-color", mpvSubtitleColor(shadowColor.rgb, shadowOpacity))
            mpvSetPropertyDouble("sub-shadow-offset", SUBTITLE_SHADOW_SIZE_STEPS[state.subStyleShadowSizeIndex])
        }
    }
}

private fun MPVActivity.applySubFont() {
    mpvSetPropertyString("sub-font", subtitleState.subStyleFontFamily.ifEmpty { SUBTITLE_FONT_DEFAULT_FAMILY })
}

internal fun MPVActivity.readSubtitleStyleSettings(values: Map<String, *>) = with(subtitleState) {
    preserveCompanionSubtitleStyle = values.getBoolean(PREF_PRESERVE_COMPANION_SUBTITLE_STYLE, false)
    subStyleExtras = SubtitleStyleExtras.read(values)
    customSubStyleEnabled = persistSubFilters && values.getBoolean("custom_sub_style_enabled", false)
    subStyleTextColorIndex = subtitleColorOptionIndex(
        values.getString("sub_style_text_color", SUBTITLE_TEXT_COLOR_DEFAULT_ID) ?: SUBTITLE_TEXT_COLOR_DEFAULT_ID
    )
    subStyleTextOpacityIndex = nearestOpacityIndex(
        values.getInt("sub_style_text_opacity", DEFAULT_SUBTITLE_TEXT_OPACITY_PERCENT)
    )
    subStyleBorderColorIndex = subtitleColorOptionIndex(
        values.getString("sub_style_border_color", SUBTITLE_BORDER_COLOR_DEFAULT_ID) ?: SUBTITLE_BORDER_COLOR_DEFAULT_ID
    )
    subStyleBorderSizeIndex = values.getInt("sub_style_border_size", DEFAULT_SUBTITLE_BORDER_INDEX)
        .coerceIn(0, SUBTITLE_BORDER_SIZE_STEPS.lastIndex)
    subStyleBlurIndex = values.getInt("sub_style_blur", DEFAULT_SUBTITLE_BLUR_INDEX)
        .coerceIn(0, SUBTITLE_BLUR_STEPS.lastIndex)
    subStyleShadowSizeIndex = values.getInt("sub_style_shadow_size", DEFAULT_SUBTITLE_SHADOW_SIZE_INDEX)
        .coerceIn(0, SUBTITLE_SHADOW_SIZE_STEPS.lastIndex)
    subStyleShadowColorIndex = subtitleColorOptionIndex(
        values.getString("sub_style_shadow_color", SUBTITLE_SHADOW_COLOR_DEFAULT_ID) ?: SUBTITLE_SHADOW_COLOR_DEFAULT_ID
    )
    subStyleSpacingIndex = values.getInt("sub_style_spacing", DEFAULT_SUBTITLE_SPACING_INDEX)
        .coerceIn(0, SUBTITLE_SPACING_STEPS.lastIndex)
    subStyleJustify = runCatching {
        SubtitleJustify.valueOf(values.getString("sub_style_justify", DEFAULT_SUBTITLE_JUSTIFY.name)!!)
    }.getOrDefault(DEFAULT_SUBTITLE_JUSTIFY)
    subStyleBgColorIndex = subtitleColorOptionIndex(
        values.getString("sub_style_bg_color", SUBTITLE_BG_COLOR_DEFAULT_ID) ?: SUBTITLE_BG_COLOR_DEFAULT_ID
    )
    subStyleBgOpacityIndex = nearestOpacityIndex(
        values.getInt("sub_style_bg_opacity", DEFAULT_SUBTITLE_BG_OPACITY_PERCENT)
    )
    subStyleEdge = runCatching {
        SubtitleEdgeStyle.valueOf(values.getString("sub_style_edge", DEFAULT_SUBTITLE_EDGE_STYLE.name)!!)
    }.getOrDefault(DEFAULT_SUBTITLE_EDGE_STYLE)
    subStyleFontFamily = (values.getString("sub_style_font_family", SUBTITLE_FONT_DEFAULT_FAMILY)
        ?: SUBTITLE_FONT_DEFAULT_FAMILY).ifEmpty { SUBTITLE_FONT_DEFAULT_FAMILY }
    subStyleBold = values.getBoolean("sub_style_bold", false)
    subStyleItalic = values.getBoolean("sub_style_italic", false)
    subStyleGrayImageSubs = persistSubFilters && values.getBoolean("sub_style_gray_image_subs", false)
    subStyleOverrideAss = values.getBoolean("sub_style_override_ass", false)
    subStyleSelectiveAss = values.getBoolean("sub_style_selective_ass", false)
    subStyleForceAllAss = values.getBoolean("sub_style_force_all_ass", false)
    normalizeAssOverrideModes()
}

private const val SUBTITLE_STYLE_WRITE_DEBOUNCE_MS = 250L

internal fun MPVActivity.writeSubtitleStyleSettings() {
    subtitleStyleWriteDirty = true
    eventUiHandler.removeCallbacks(writeSubtitleStyleSettingsRunnable)
    eventUiHandler.postDelayed(writeSubtitleStyleSettingsRunnable, SUBTITLE_STYLE_WRITE_DEBOUNCE_MS)
}

internal fun MPVActivity.writeSubtitleStyleSettingsNow() {
    eventUiHandler.removeCallbacks(writeSubtitleStyleSettingsRunnable)
    if (!subtitleStyleWriteDirty) return
    subtitleStyleWriteDirty = false
    val state = subtitleState
    val prefs = getDefaultSharedPreferences(applicationContext)
    with(prefs.edit()) {
        putString(SubtitleStyleExtras.PREF_KEY, state.subStyleExtras.normalized().toJson().toString())
        putBoolean("custom_sub_style_enabled", state.customSubStyleEnabled)
        putString("sub_style_text_color", SUBTITLE_COLOR_OPTIONS[state.subStyleTextColorIndex].id)
        putInt("sub_style_text_opacity", SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleTextOpacityIndex])
        putString("sub_style_border_color", SUBTITLE_COLOR_OPTIONS[state.subStyleBorderColorIndex].id)
        putInt("sub_style_border_size", state.subStyleBorderSizeIndex)
        putInt("sub_style_blur", state.subStyleBlurIndex)
        putInt("sub_style_shadow_size", state.subStyleShadowSizeIndex)
        putString("sub_style_shadow_color", SUBTITLE_COLOR_OPTIONS[state.subStyleShadowColorIndex].id)
        putInt("sub_style_spacing", state.subStyleSpacingIndex)
        putString("sub_style_justify", state.subStyleJustify.name)
        putString("sub_style_bg_color", SUBTITLE_COLOR_OPTIONS[state.subStyleBgColorIndex].id)
        putInt("sub_style_bg_opacity", SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleBgOpacityIndex])
        putString("sub_style_edge", state.subStyleEdge.name)
        putString("sub_style_font_family", state.subStyleFontFamily)
        putBoolean("sub_style_bold", state.subStyleBold)
        putBoolean("sub_style_italic", state.subStyleItalic)
        putBoolean("sub_style_gray_image_subs", state.subStyleGrayImageSubs)
        putBoolean("sub_style_override_ass", state.subStyleOverrideAss)
        putBoolean("sub_style_selective_ass", state.subStyleSelectiveAss)
        putBoolean("sub_style_force_all_ass", state.subStyleForceAllAss)
        apply()
    }
}
