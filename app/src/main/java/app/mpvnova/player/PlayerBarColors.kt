@file:Suppress("MagicNumber")

package app.mpvnova.player

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import androidx.annotation.ColorInt
import kotlin.math.roundToInt

internal fun PlayerSeekbarThumbColor.resolvePlayerBarColor(context: Context): Int = when (this) {
    PlayerSeekbarThumbColor.APP_COLOR -> AppearanceTheme.resolveColorRes(
        context, R.attr.mpvAccent, R.color.tv_purple_hot,
    )
    PlayerSeekbarThumbColor.BLACK -> Color.BLACK
    else -> appearanceColorChoices.firstOrNull { it.value == appearanceValue }?.color ?: Color.WHITE
}

internal fun resolvePlayerBarColor(
    context: Context,
    preset: PlayerSeekbarThumbColor?,
    customHex: String?,
): Int? = parseCustomHexColor(customHex) ?: preset?.resolvePlayerBarColor(context)

private class ColorPillSwatchDrawable(@ColorInt var fillColor: Int) : GradientDrawable()

internal fun TextView.applyColorPillSwatch(@ColorInt color: Int?) {
    val existing = compoundDrawablesRelative[0]
    if (color == null) {
        if (existing != null) setCompoundDrawablesRelative(null, null, null, null)
        return
    }
    val existingDot = existing as? ColorPillSwatchDrawable
    if (existingDot != null) {
        if (existingDot.fillColor != color) {
            existingDot.fillColor = color
            existingDot.setColor(color)
        }
        return
    }
    val density = resources.displayMetrics.density
    val sizePx = (10f * density).roundToInt().coerceAtLeast(1)
    val dot = ColorPillSwatchDrawable(color).apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke((1f * density).roundToInt().coerceAtLeast(1), Color.argb(140, 255, 255, 255))
        setBounds(0, 0, sizePx, sizePx)
    }
    compoundDrawablePadding = (5f * density).roundToInt()
    setCompoundDrawablesRelative(dot, null, null, null)
}
