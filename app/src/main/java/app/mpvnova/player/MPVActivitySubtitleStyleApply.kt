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
    val async = !preLoad
    subtitleState.subStylePreservingCompanionTrack = preserveCompanionTrack
    val styleEnabled = subtitleState.isCustomStyleActive
    if (styleEnabled || subtitleState.subStylePreservingCompanionTrack || isSubWidthOn())
        snapshotSubStyleBaselineIfNeeded()
    if (styleEnabled) {
        writeCustomSubtitleStyle(async = async)
    } else {
        restoreSubStyleBaseline(async = async)
    }
    if (subtitleState.subStylePreservingCompanionTrack)
        writeSubStyleProp("sub-ass-override", "no", async = async)
    applySubMarginX(styleEnabled, async = async)
    val graySubs = subtitleState.subStyleGrayImageSubs && !subtitleState.subStylePreservingCompanionTrack
    writeSubStyleProp("sub-gray", if (graySubs) "yes" else "no", async = async)
    applyAssStyleOverrides(styleEnabled, preLoad = preLoad)
}

internal fun MPVActivity.writeSubStyleProp(key: String, value: String, async: Boolean = true) {
    if (subtitleState.subStyleLastWrittenProps[key] == value) return
    subtitleState.subStyleLastWrittenProps[key] = value
    if (async) {
        mpvSetPropertyAsync(key, value)
    } else {
        mpvSetPropertyString(key, value)
    }
}

private fun MPVActivity.writeSubStyleDoubleProp(key: String, value: Double, async: Boolean) {
    val serialized = value.toString()
    if (subtitleState.subStyleLastWrittenProps[key] == serialized) return
    subtitleState.subStyleLastWrittenProps[key] = serialized
    if (async) {
        mpvSetPropertyAsync(key, value)
    } else {
        mpvSetPropertyDouble(key, value)
    }
}

// Only carries to the next file when persist is on; the saved design sticks around either way.
internal fun MPVActivity.applyCustomSubtitleStyleOnFileLoad(preLoad: Boolean = false) {
    subtitleState.subStyleLastWrittenProps.clear()
    subtitleState.resetNonPersistedOnFileLoad()
    applyCustomSubtitleStyle(preLoad = preLoad)
}

internal fun MPVActivity.snapshotSubStyleBaselineIfNeeded() {
    if (subtitleState.subStyleSavedDefaults != null) return
    subtitleState.subStyleSavedDefaults = SUB_STYLE_PROPS.associateWith { mpvGetPropertyString(it) }
}

private fun MPVActivity.restoreSubStyleBaseline(async: Boolean) {
    val saved = subtitleState.subStyleSavedDefaults ?: return
    for ((key, value) in saved) {
        if (value != null && !(subtitleState.subStylePreservingCompanionTrack && key == "sub-ass-style-overrides"))
            writeSubStyleProp(key, value, async = async)
    }
}

private fun MPVActivity.writeCustomSubtitleStyle(async: Boolean) {
    val state = subtitleState
    val textColor = SUBTITLE_COLOR_OPTIONS[state.subStyleTextColorIndex]
    val textOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleTextOpacityIndex]
    writeSubStyleProp("sub-color", mpvSubtitleColor(textColor.rgb, textOpacity), async = async)

    val borderColor = SUBTITLE_COLOR_OPTIONS[state.subStyleBorderColorIndex]
    writeSubStyleProp(
        "sub-border-color",
        mpvSubtitleColor(borderColor.rgb, state.subStyleExtras.outlineOpacity),
        async = async,
    )
    val borderSize = if (
        SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleBgOpacityIndex] == 0 &&
        state.subStyleEdge == SubtitleEdgeStyle.NONE
    ) {
        0.0
    } else {
        SUBTITLE_BORDER_SIZE_STEPS[state.subStyleBorderSizeIndex]
    }
    writeSubStyleDoubleProp("sub-border-size", borderSize, async = async)
    writeSubStyleDoubleProp("sub-blur", SUBTITLE_BLUR_STEPS[state.subStyleBlurIndex], async = async)

    val bgOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleBgOpacityIndex]
    if (bgOpacity > 0) {
        // Background box and outline/edge are mutually exclusive modes.
        val bgColor = SUBTITLE_COLOR_OPTIONS[state.subStyleBgColorIndex]
        writeSubStyleProp("sub-border-style", "background-box", async = async)
        writeSubStyleProp("sub-back-color", mpvSubtitleColor(bgColor.rgb, bgOpacity), async = async)
        writeSubStyleDoubleProp("sub-shadow-offset", SUB_SHADOW_OFFSET_OFF, async = async)
    } else {
        writeSubStyleProp("sub-border-style", "outline-and-shadow", async = async)
        writeSubStyleProp("sub-back-color", mpvSubtitleColor(SUB_TRANSPARENT, 0), async = async)
        applySubEdge(async = async)
    }

    writeSubStyleDoubleProp("sub-spacing", SUBTITLE_SPACING_STEPS[state.subStyleSpacingIndex], async = async)
    writeSubStyleProp("sub-justify", state.subStyleJustify.mpvValue, async = async)
    writeSubStyleProp(
        "sub-ass-justify",
        if (state.subStyleJustify == SubtitleJustify.AUTO) "no" else "yes",
        async = async,
    )

    applySubFont(async = async)
    state.subStyleExtras.mpvOptions().forEach { (property, custom) ->
        (custom ?: state.subStyleSavedDefaults?.get(property))?.let { writeSubStyleProp(property, it, async = async) }
    }
    writeSubStyleProp("sub-bold", if (state.subStyleBold) "yes" else "no", async = async)
    writeSubStyleProp("sub-italic", if (state.subStyleItalic) "yes" else "no", async = async)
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
    writeSubStyleProp("sub-ass-override", assOverride, async = async)
}

private fun MPVActivity.applySubEdge(async: Boolean) {
    val state = subtitleState
    when (state.subStyleEdge) {
        SubtitleEdgeStyle.NONE -> {
            writeSubStyleDoubleProp("sub-border-size", 0.0, async = async)
            writeSubStyleDoubleProp("sub-shadow-offset", SUB_SHADOW_OFFSET_OFF, async = async)
        }
        SubtitleEdgeStyle.OUTLINE -> {
            writeSubStyleDoubleProp("sub-shadow-offset", SUB_SHADOW_OFFSET_OFF, async = async)
        }
        SubtitleEdgeStyle.DROP_SHADOW -> {
            val shadowColor = SUBTITLE_COLOR_OPTIONS[state.subStyleShadowColorIndex]
            val shadowOpacity = state.subStyleExtras.shadowOpacity
            writeSubStyleProp("sub-shadow-color", mpvSubtitleColor(shadowColor.rgb, shadowOpacity), async = async)
            writeSubStyleDoubleProp(
                "sub-shadow-offset",
                SUBTITLE_SHADOW_SIZE_STEPS[state.subStyleShadowSizeIndex],
                async = async,
            )
        }
    }
}

private fun MPVActivity.applySubFont(async: Boolean) {
    writeSubStyleProp(
        "sub-font",
        subtitleState.subStyleFontFamily.ifEmpty { SUBTITLE_FONT_DEFAULT_FAMILY },
        async = async,
    )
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
