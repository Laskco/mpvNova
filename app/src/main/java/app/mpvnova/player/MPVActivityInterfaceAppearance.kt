package app.mpvnova.player

import android.content.res.ColorStateList
import androidx.core.content.res.ResourcesCompat

internal fun MPVActivity.pickPlayerAppearanceColor() {
    openColorThemeStudioPanel()
}

internal fun MPVActivity.applyLivePlayerAppearance() {
    AppearanceTheme.applyPlayer(this, resetExisting = true)
    applyTranslucentPlayerWindowTheme()
    dialogCache.cachedActiveFilterColor = null
    cachedPlayDrawable = null
    cachedPauseDrawable = null
    lastPlayButtonIconRes = 0
    appliedPlayerTitleStyle = null
    AppearanceTheme.applyTextPaletteToViewTree(window.decorView)
    refreshPlayerOverlayChromeTheme()
    refreshPlayerUiTheme()
    applyPlayerTitleStyle(force = true)
    refreshAllFilterTints()
    refreshInPlayerUpdateUi()
    invalidateCachedDialogs()
    window.decorView.invalidate()
}

private fun MPVActivity.refreshPlayerOverlayChromeTheme() {
    val accentHot = themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot)
    applyPlayerToastBackground(solid = overlayChrome.playerToastSolid == true, force = true)
    binding.playerToastTitle.setTextColor(accentHot)
    binding.loadingOverlay.background = ResourcesCompat.getDrawable(resources, R.drawable.bg_player_toast, theme)
    binding.topControls.background = ResourcesCompat.getDrawable(resources, R.drawable.bg_player_top, theme)
    binding.skipSegmentBtn.background = ResourcesCompat.getDrawable(resources, R.drawable.bg_skip_button, theme)
    binding.skipSegmentBtnIcon.imageTintList = ColorStateList.valueOf(accentHot)
    (binding.skipSegmentBtnIcon.parent as? android.view.View)?.background =
        ResourcesCompat.getDrawable(resources, R.drawable.bg_skip_icon_chip, theme)
    binding.updatePromptBtn.background = ResourcesCompat.getDrawable(resources, R.drawable.bg_skip_button, theme)
    binding.updatePromptBtnIcon.imageTintList = ColorStateList.valueOf(accentHot)
    binding.updatePromptBtnEyebrow.setTextColor(accentHot)
    (binding.updatePromptBtnIcon.parent as? android.view.View)?.background =
        ResourcesCompat.getDrawable(resources, R.drawable.bg_skip_icon_chip, theme)
    refreshOverlayToastTheme()
}

internal fun MPVActivity.invalidateCachedDialogs() {
    dialogCache.invalidateAll()
}
