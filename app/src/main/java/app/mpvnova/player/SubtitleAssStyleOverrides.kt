package app.mpvnova.player

private const val ASS_BORDER_STYLE_OUTLINE = 1
private const val ASS_BORDER_STYLE_OPAQUE_BOX = 3
private const val FULL_OPACITY_PERCENT = 100
private const val TRANSPARENT_RGB = 0x000000

// Common dialogue style names targeted when sub-ass-override=force needs Bold/Italic overrides.
// Scoping avoids mutating OP/ED/sign/title styles that sub-ass-override=force intentionally leaves untouched.
private val ASS_DIALOGUE_STYLE_NAMES = listOf(
    "Default",
    "Main",
    "Dialogue",
    "Dialog",
    "Overlap",
    "Overlaps",
    "Top",
    "Alt",
    "Alternative",
    "DefaultTop",
    "Default-Top",
    "Default - Top",
    "MainTop",
    "Main-Top",
    "Main_Top",
    "Main - Top",
    "DefaultAlt",
    "Default-Alt",
    "Default - Alt",
    "MainAlt",
    "Main-Alt",
    "Main - Alt",
    "Default2",
    "Main2",
    "Default-Left",
    "Default-Right",
    "Dialogue Top",
    "Dialogue Overlap",
    "Dialogue Flashback",
    "Dialogue - Main",
    "Dialogue - Alt",
    "Dialogue - Top",
    "Dialogue1",
    "Dialogue2",
    "Main Text",
    "Alt Text",
    "Top Text",
    "Flashback",
    "FlashbackTop",
    "Flashback Top",
    "Flashback - Top",
    "Gen_Main",
    "Gen_Main_Up",
    "GJM_Main",
    "GJM_Overlap",
    "GJM_Main_1080p",
    "GJM_Overlap_1080p",
)

// Dedicated italic/internal/narration dialogue styles receive Bold overrides without forcing Italic=0
// when Italic is off, preserving intentional monologue/thought/narration italics.
private val ASS_ITALIC_DIALOGUE_STYLE_NAMES = listOf(
    "Italics",
    "Italic",
    "Italique",
    "ItalicsTop",
    "Italics - Top",
    "Italics Top",
    "Top Italics",
    "Flashback_Italics",
    "Flashback Italics",
    "FlashbackItalics",
    "FlashbackItalicsTop",
    "Flashback_Italics - Top",
    "Flashback Italics - Top",
    "Dialogue Italics",
    "Dialogue - Italics",
    "Dialogue Overlap Italics",
    "Dialogue Flashback Italics",
    "Dialogue Top Italics",
    "Gen_Italics",
    "Gen_Italics_top",
    "Main Text Italic",
    "Narration",
    "Narrator",
    "Internal",
    "Flashback Internal",
    "Top Internal",
)

internal data class AssStyleOverrideSpec(
    val fontFamily: String,
    val textRgb: Int,
    val textOpacity: Int,
    val borderRgb: Int,
    val borderSize: Double,
    val backgroundRgb: Int,
    val backgroundOpacity: Int,
    val shadowRgb: Int,
    val shadowSize: Double,
    val edge: SubtitleEdgeStyle,
    val bold: Boolean,
    val italic: Boolean,
    val spacing: Double,
    val blur: Double,
    val outlineOpacity: Int = FULL_OPACITY_PERCENT,
    val shadowOpacity: Int = FULL_OPACITY_PERCENT,
)

internal fun buildAssStyleOverrides(spec: AssStyleOverrideSpec): List<String> {
    val backgroundEnabled = spec.backgroundOpacity > 0
    val outlineSize = if (spec.edge == SubtitleEdgeStyle.NONE && !backgroundEnabled) {
        0.0
    } else {
        spec.borderSize
    }
    val shadowSize = if (!backgroundEnabled && spec.edge == SubtitleEdgeStyle.DROP_SHADOW) {
        spec.shadowSize
    } else {
        0.0
    }
    val backColor = when {
        backgroundEnabled -> assSubtitleColor(spec.backgroundRgb, spec.backgroundOpacity)
        shadowSize > 0.0 -> assSubtitleColor(spec.shadowRgb, spec.shadowOpacity)
        else -> assSubtitleColor(TRANSPARENT_RGB, 0)
    }

    return listOf(
        "FontName=${spec.fontFamily}",
        "PrimaryColour=${assSubtitleColor(spec.textRgb, spec.textOpacity)}",
        "OutlineColour=${assSubtitleColor(spec.borderRgb, spec.outlineOpacity)}",
        "BackColour=$backColor",
        "Bold=${if (spec.bold) -1 else 0}",
        "Italic=${if (spec.italic) -1 else 0}",
        "Spacing=${spec.spacing}",
        "BorderStyle=${if (backgroundEnabled) ASS_BORDER_STYLE_OPAQUE_BOX else ASS_BORDER_STYLE_OUTLINE}",
        "Outline=$outlineSize",
        "Shadow=$shadowSize",
        "Blur=${spec.blur}",
    )
}

internal fun buildAssAttributeOverrides(bold: Boolean, italic: Boolean): List<String> {
    val boldValue = if (bold) -1 else 0
    val italicValue = if (italic) -1 else 0
    val dialogueOverrides = ASS_DIALOGUE_STYLE_NAMES.flatMap { styleName ->
        listOf(
            "$styleName.Bold=$boldValue",
            "$styleName.Italic=$italicValue",
        )
    }
    val italicStyleOverrides = ASS_ITALIC_DIALOGUE_STYLE_NAMES.flatMap { styleName ->
        if (italic) {
            listOf("$styleName.Bold=$boldValue", "$styleName.Italic=-1")
        } else {
            listOf("$styleName.Bold=$boldValue")
        }
    }
    return dialogueOverrides + italicStyleOverrides
}
