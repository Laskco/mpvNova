package app.mpvnova.player

import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat

internal fun TextView.setTextIfChanged(newText: CharSequence?) {
    val resolvedText = newText ?: ""
    if (!TextUtils.equals(text, resolvedText))
        text = resolvedText
}

internal fun View.setVisibilityIfChanged(newVisibility: Int) {
    if (visibility != newVisibility)
        visibility = newVisibility
}

internal fun ImageView.setImageTintColorIfChanged(color: Int) {
    if (imageTintList?.defaultColor != color)
        imageTintList = ColorStateList.valueOf(color)
}

internal fun MPVActivity.activeFilterColor(): Int {
    dialogCache.cachedActiveFilterColor?.let { return it }
    val color = AppearanceTheme.resolveColor(
        this,
        R.attr.mpvAccentHot,
        ContextCompat.getColor(this, R.color.tv_purple_hot)
    )
    dialogCache.cachedActiveFilterColor = color
    return color
}

internal fun MPVActivity.refreshFilterTint(btn: ImageButton, active: Boolean) {
    val color = if (active)
        activeFilterColor()
    else
        ContextCompat.getColor(this, R.color.tv_text)
    btn.setImageTintColorIfChanged(color)
}

internal fun MPVActivity.isVoiceBoostOn() = audioFilters.isVoiceBoostOn

internal fun MPVActivity.isVolumeBoostOn() = audioFilters.isVolumeBoostOn

internal fun MPVActivity.isNightModeOn() = audioFilters.isNightModeOn

internal fun MPVActivity.isAudioNormOn() = audioFilters.isAudioNormOn

internal fun MPVActivity.isCenterBoostOn() = audioFilters.isCenterBoostOn
