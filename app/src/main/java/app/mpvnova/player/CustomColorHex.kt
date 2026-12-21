@file:Suppress("MagicNumber")

package app.mpvnova.player

import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import java.util.Locale

private val HEX_COLOR_PATTERN = Regex("^[0-9A-Fa-f]{6}$")
private const val RGB_MASK = 0xFFFFFF
private const val ALPHA_OPAQUE = 0xFF
private const val FOCUS_WASH_OFF_ALPHA = 0x00
private const val FOCUS_WASH_SUBTLE_ALPHA = 0x1C
private const val FOCUS_WASH_STANDARD_ALPHA = 0x2E
private const val FOCUS_WASH_VIVID_ALPHA = 0x4A
private const val FOCUS_WASH_SOFT_SUBTLE_ALPHA = 0x0C
private const val FOCUS_WASH_SOFT_STANDARD_ALPHA = 0x16
private const val FOCUS_WASH_SOFT_VIVID_ALPHA = 0x24
private const val BORDER_ACCENT_ALPHA = 0x80
private const val HOT_LIGHTEN_BLEND = 0.22f
private const val DEEP_DARKEN_BLEND = 0.28f

internal data class CustomAccentPalette(
    @param:ColorInt val accent: Int,
    @param:ColorInt val accentHot: Int,
    @param:ColorInt val accentDeep: Int,
    @param:ColorInt val focusWash: Int,
    @param:ColorInt val focusWashSoft: Int,
    @param:ColorInt val borderAccent: Int,
)

internal fun normalizeCustomHex(raw: String?): String? {
    val cleaned = raw?.trim()?.removePrefix("#")?.trim() ?: return null
    if (!HEX_COLOR_PATTERN.matches(cleaned)) return null
    return "#${cleaned.uppercase(Locale.US)}"
}

@ColorInt
internal fun parseCustomHexColor(raw: String?): Int? {
    val normalized = normalizeCustomHex(raw) ?: return null
    val rgb = normalized.substring(1).toIntOrNull(16) ?: return null
    return (ALPHA_OPAQUE shl 24) or (rgb and RGB_MASK)
}

internal fun formatColorHex(@ColorInt color: Int): String =
    String.format(Locale.US, "#%06X", color and RGB_MASK)

internal fun nearestAppearanceAccentId(@ColorInt color: Int): String {
    val r = Color.red(color)
    val g = Color.green(color)
    val b = Color.blue(color)
    return appearanceColorChoices.minByOrNull { choice ->
        val dr = r - Color.red(choice.color)
        val dg = g - Color.green(choice.color)
        val db = b - Color.blue(choice.color)
        // Redmean-weighted Euclidean distance gives perceptual closeness without trig overhead.
        val rMean = (r + Color.red(choice.color)) / 2
        ((512 + rMean) * dr * dr shr 8) + 4 * dg * dg + ((767 - rMean) * db * db shr 8)
    }?.value ?: AppearanceTheme.DEFAULT_VALUE
}

internal fun deriveCustomAccentPalette(
    @ColorInt baseColor: Int,
    focusWashStrength: ColorFocusWashStrength,
): CustomAccentPalette {
    val opaque = Color.rgb(Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
    val hot = ColorUtils.blendARGB(opaque, Color.WHITE, HOT_LIGHTEN_BLEND)
    val deep = ColorUtils.blendARGB(opaque, Color.BLACK, DEEP_DARKEN_BLEND)
    val washAlpha = when (focusWashStrength) {
        ColorFocusWashStrength.OFF -> FOCUS_WASH_OFF_ALPHA
        ColorFocusWashStrength.SUBTLE -> FOCUS_WASH_SUBTLE_ALPHA
        ColorFocusWashStrength.STANDARD -> FOCUS_WASH_STANDARD_ALPHA
        ColorFocusWashStrength.VIVID -> FOCUS_WASH_VIVID_ALPHA
    }
    val washSoftAlpha = when (focusWashStrength) {
        ColorFocusWashStrength.OFF -> FOCUS_WASH_OFF_ALPHA
        ColorFocusWashStrength.SUBTLE -> FOCUS_WASH_SOFT_SUBTLE_ALPHA
        ColorFocusWashStrength.STANDARD -> FOCUS_WASH_SOFT_STANDARD_ALPHA
        ColorFocusWashStrength.VIVID -> FOCUS_WASH_SOFT_VIVID_ALPHA
    }
    return CustomAccentPalette(
        accent = opaque,
        accentHot = hot,
        accentDeep = deep,
        focusWash = ColorUtils.setAlphaComponent(opaque, washAlpha),
        focusWashSoft = ColorUtils.setAlphaComponent(opaque, washSoftAlpha),
        borderAccent = ColorUtils.setAlphaComponent(hot, BORDER_ACCENT_ALPHA),
    )
}
