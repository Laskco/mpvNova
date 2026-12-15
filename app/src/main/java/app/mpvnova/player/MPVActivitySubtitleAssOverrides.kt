package app.mpvnova.player

import java.util.Locale

private val NATIVE_ASS_CODECS = setOf("ass", "ssa")
private const val SUB_RELOAD_DEBOUNCE_MS = 120L

internal fun MPVActivity.applyAssStyleOverrides(
    styleEnabled: Boolean,
    preLoad: Boolean = false,
) {
    val state = subtitleState
    val overrides = currentAssStyleOverrides(styleEnabled)
    val baseline = state.subStyleSavedDefaults?.get("sub-ass-style-overrides").orEmpty()
    val prefix = if (state.subStylePreservingCompanionTrack) "original:" else "custom:"
    val signature = overrides?.joinToString(prefix = prefix, separator = "\u0000")
        ?: "baseline:$baseline"
    val previous = state.subStyleAppliedAssOverrides
    if (signature == previous)
        return
    state.subStyleAppliedAssOverrides = signature
    val wasCustom = previous?.startsWith("custom:") == true
    val wasOriginal = previous?.startsWith("original:") == true

    writeAssStyleOverrides(overrides, baseline, wasCustom || wasOriginal, async = !preLoad)
    if (preLoad) return
    refreshSubtitlesAfterAssOverrideChange(
        preservingCompanion = state.subStylePreservingCompanionTrack,
        hadPrevious = previous != null,
        wasOriginal = wasOriginal,
        shouldReloadExternal = overrides != null || wasCustom,
    )
}

private fun MPVActivity.writeAssStyleOverrides(
    overrides: List<String>?,
    baseline: String,
    restoreBaseline: Boolean,
    async: Boolean,
) {
    if (overrides != null) {
        if (overrides.none { ',' in it }) {
            // Apply atomically in one property write so mpv does not reinit libass per item.
            val joined = overrides.joinToString(",")
            if (async) {
                mpvSetPropertyAsync("sub-ass-style-overrides", joined)
            } else {
                mpvSetPropertyString("sub-ass-style-overrides", joined)
            }
        } else if (async) {
            mpvCommandFireAndForget("change-list", "sub-ass-style-overrides", "clr", "")
            overrides.forEach { value ->
                mpvCommandFireAndForget("change-list", "sub-ass-style-overrides", "append", value)
            }
        } else {
            mpvCommand(arrayOf("change-list", "sub-ass-style-overrides", "clr", ""))
            overrides.forEach { value ->
                mpvCommand(arrayOf("change-list", "sub-ass-style-overrides", "append", value))
            }
        }
    } else if (restoreBaseline) {
        if (async) {
            mpvSetPropertyAsync("sub-ass-style-overrides", baseline)
        } else {
            mpvSetPropertyString("sub-ass-style-overrides", baseline)
        }
    }
}

private fun MPVActivity.refreshSubtitlesAfterAssOverrideChange(
    preservingCompanion: Boolean,
    hadPrevious: Boolean,
    wasOriginal: Boolean,
    shouldReloadExternal: Boolean,
) {
    if ((preservingCompanion && hadPrevious) || wasOriginal) {
        // Unlike sub-reload, reselecting also rebuilds embedded ASS/bitmap subtitle decoders.
        rebuildSelectedSubtitleTracks()
    } else if (shouldReloadExternal && isSelectedSubtitleExternal()) {
        eventUiHandler.removeCallbacks(subtitleState.pendingSubReloadRunnable)
        eventUiHandler.postDelayed(subtitleState.pendingSubReloadRunnable, SUB_RELOAD_DEBOUNCE_MS)
    }
}

private fun MPVActivity.isSelectedSubtitleExternal(): Boolean {
    val sid = psc.sid
    if (sid != -1) {
        player.trackSnapshot.firstOrNull { it.type == "sub" && it.id == sid }?.let { return it.external }
    }
    return mpvGetPropertyBoolean("current-tracks/sub/external") == true
}

private fun MPVActivity.isSelectedSubtitleAssTrack(): Boolean {
    val sid = psc.sid
    val codec = (if (sid != -1) {
        player.trackSnapshot.firstOrNull { it.type == "sub" && it.id == sid }?.codec?.takeIf { it.isNotBlank() }
    } else {
        null
    } ?: mpvGetPropertyString("current-tracks/sub/codec"))?.lowercase(Locale.US)
    return codec in NATIVE_ASS_CODECS
}

private fun MPVActivity.assWidthOverrides(styleEnabled: Boolean): List<String> {
    val state = subtitleState
    val applicable = isSubWidthOn() &&
        !state.subStylePreservingCompanionTrack &&
        !(styleEnabled && state.subStyleForceAllAss) &&
        isSelectedSubtitleAssTrack()
    if (!applicable) return emptyList()
    val margin = subWidthAssMarginX(SUB_WIDTH_STEPS[state.subWidthLevel])
    return listOf("MarginL=$margin", "MarginR=$margin")
}

// Selective ASS mode omits style names to restyle all definitions while keeping inline tags/positioning.
// Force ASS mode applies Bold/Italic natively via libmpv's selective style overrides on non-positioned lines.
private fun MPVActivity.currentAssStyleOverrides(styleEnabled: Boolean): List<String>? {
    val state = subtitleState
    if (state.subStylePreservingCompanionTrack) return emptyList()
    val base = if (styleEnabled && state.subStyleSelectiveAss) {
        buildAssStyleOverrides(
            AssStyleOverrideSpec(
                fontFamily = state.subStyleFontFamily.ifEmpty { SUBTITLE_FONT_DEFAULT_FAMILY },
                textRgb = SUBTITLE_COLOR_OPTIONS[state.subStyleTextColorIndex].rgb,
                textOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleTextOpacityIndex],
                borderRgb = SUBTITLE_COLOR_OPTIONS[state.subStyleBorderColorIndex].rgb,
                borderSize = SUBTITLE_BORDER_SIZE_STEPS[state.subStyleBorderSizeIndex],
                backgroundRgb = SUBTITLE_COLOR_OPTIONS[state.subStyleBgColorIndex].rgb,
                backgroundOpacity = SUBTITLE_OPACITY_PERCENT_STEPS[state.subStyleBgOpacityIndex],
                shadowRgb = SUBTITLE_COLOR_OPTIONS[state.subStyleShadowColorIndex].rgb,
                shadowSize = SUBTITLE_SHADOW_SIZE_STEPS[state.subStyleShadowSizeIndex],
                edge = state.subStyleEdge,
                bold = state.subStyleBold,
                italic = state.subStyleItalic,
                spacing = SUBTITLE_SPACING_STEPS[state.subStyleSpacingIndex],
                blur = SUBTITLE_BLUR_STEPS[state.subStyleBlurIndex],
                outlineOpacity = state.subStyleExtras.outlineOpacity,
                shadowOpacity = state.subStyleExtras.shadowOpacity,
            ),
        )
    } else {
        null
    }
    val widthOverrides = assWidthOverrides(styleEnabled)
    return when {
        widthOverrides.isEmpty() -> base
        base != null -> base + widthOverrides
        else -> mergeAssWidthOverrides(
            state.subStyleSavedDefaults?.get("sub-ass-style-overrides").orEmpty(),
            widthOverrides,
        )
    }
}

internal fun mergeAssWidthOverrides(baseline: String, widthOverrides: List<String>): List<String> {
    val kept = baseline.split(',')
        .map(String::trim)
        .filter {
            it.isNotEmpty() &&
                !it.startsWith("MarginL=", ignoreCase = true) &&
                !it.startsWith("MarginR=", ignoreCase = true)
        }
    return kept + widthOverrides
}
