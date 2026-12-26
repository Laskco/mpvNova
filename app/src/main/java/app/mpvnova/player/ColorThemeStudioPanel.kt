package app.mpvnova.player

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.res.ResourcesCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.DialogColorThemeStudioBinding

private enum class ColorThemeStudioTab { PRESETS, ACCENT, SURFACES, TEXT }

internal fun MPVActivity.openColorThemeStudioPanel() {
    AppearanceTheme.migrateLegacyOled(this)
    val restorePlayback = keepPlaybackForDialog()
    val panel = DialogColorThemeStudioBinding.inflate(layoutInflater)
    val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    lateinit var dialog: AlertDialog
    val controller = ColorThemeStudioController(this, panel, preferences) { dialog }

    dialog = AlertDialog.Builder(this).setView(panel.root).create()
    panel.colorThemeDoneBtn.setOnClickListener { dialog.dismiss() }
    dialog.setOnDismissListener {
        restorePlayback()
        refreshVisibleControlsTimeout()
        reopenDrawerIfPending()
    }
    controller.bind()
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = STUDIO_WIDTH_FRACTION,
            maxWidthDp = STUDIO_MAX_WIDTH_DP,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            verticalOffsetDp = STUDIO_VERTICAL_OFFSET_DP,
            heightFraction = STUDIO_HEIGHT_FRACTION,
            maxHeightDp = STUDIO_MAX_HEIGHT_DP,
        ),
        PlayerDialogChrome.CONTROLS_PREVIEW,
    )
    binding.controls.visibility = View.VISIBLE
    if (filterTintsDirty) refreshAllFilterTints()
    panel.colorThemePresetsTab.requestFocus()
}

private class ColorThemeStudioController(
    private val activity: MPVActivity,
    private val panel: DialogColorThemeStudioBinding,
    private val preferences: SharedPreferences,
    private val dialogProvider: () -> AlertDialog,
) {
    private var tab = ColorThemeStudioTab.PRESETS
    private var style = AppearanceTheme.currentCustomization(activity).normalized()
    private val history = PlayerAppearanceEditHistory(style)
    private val tabContainers = mutableMapOf<ColorThemeStudioTab, LinearLayout>()
    private val tabButtons = mapOf(
        ColorThemeStudioTab.PRESETS to panel.colorThemePresetsTab,
        ColorThemeStudioTab.ACCENT to panel.colorThemeAccentTab,
        ColorThemeStudioTab.SURFACES to panel.colorThemeSurfacesTab,
        ColorThemeStudioTab.TEXT to panel.colorThemeTextTab,
    )
    private val presets = ColorThemeStudioPresets(
        activity = activity,
        panel = panel,
        preferences = preferences,
        currentStyle = { style },
        onApplyStyle = ::applyStyle,
    )
    private val controls = ColorThemeStudioControls(
        activity = activity,
        currentStyle = { style },
        onApplyStyle = ::applyStyle,
    )

    fun bind() {
        val textPrimary = activity.themedColor(R.attr.mpvTextPrimary, R.color.tv_text)
        panel.colorThemeMoreBtn.imageTintList = ColorStateList.valueOf(textPrimary)
        panel.colorThemeEyebrow.setTextColor(activity.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
        TooltipCompat.setTooltipText(
            panel.colorThemeMoreBtn,
            activity.getString(R.string.appearance_editor_actions),
        )
        panel.colorThemeMoreBtn.setOnClickListener { showEditorActions() }
        panel.colorThemePresetsTab.setOnClickListener { select(ColorThemeStudioTab.PRESETS) }
        panel.colorThemeAccentTab.setOnClickListener { select(ColorThemeStudioTab.ACCENT) }
        panel.colorThemeSurfacesTab.setOnClickListener { select(ColorThemeStudioTab.SURFACES) }
        panel.colorThemeTextTab.setOnClickListener { select(ColorThemeStudioTab.TEXT) }
        presets.bindFooterActions()
        panel.colorThemeResetBtn.setOnClickListener {
            presets.clearSelection()
            applyStyle(ColorThemeCustomization.DEFAULT)
        }
        select(ColorThemeStudioTab.PRESETS)
    }

    fun refreshDialogTheme() {
        AppearanceTheme.applyDialogBackdropDim(activity, dialogProvider())
        panel.root.background = AppearanceTheme.createDialogShellDrawable(activity)
        panel.colorThemeCard.background = themedDrawable(R.drawable.bg_tv_panel_card)
        panel.colorThemeEyebrow.setTextColor(activity.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
        val textPrimary = activity.themedColor(R.attr.mpvTextPrimary, R.color.tv_text)
        panel.colorThemeMoreBtn.imageTintList = ColorStateList.valueOf(textPrimary)
        listOf(
            panel.colorThemeMoreBtn,
            panel.colorThemeDoneBtn,
            panel.colorThemePresetSaveBtn,
            panel.colorThemePresetDeleteBtn,
            panel.colorThemeResetBtn,
        ).forEach { it.background = themedDrawable(R.drawable.bg_player_title_style_action) }
        panel.colorThemePresetMinusBtn.background = themedDrawable(R.drawable.bg_tv_player_icon_button)
        panel.colorThemePresetPlusBtn.background = themedDrawable(R.drawable.bg_tv_player_icon_button)
        tabButtons.values.forEach { it.background = themedDrawable(R.drawable.bg_player_title_style_tab) }
        presets.refreshTheme()
        controls.refreshTheme()
        AppearanceTheme.applyTextPaletteToViewTree(panel.root)
        presets.renderFooter()
        panel.root.invalidate()
    }

    private fun showEditorActions() {
        activity.showAppearanceEditorActions(
            history = history,
            applyStyle = { restored ->
                presets.syncSelectionToStyle(restored)
                applyStyle(restored)
            },
            copyActions = emptyList(),
            exportPreset = {
                activity.presetTransfer.exportColorTheme(presets.exportName, style)
            },
            importPreset = {
                activity.presetTransfer.importColorTheme(presets::acceptImported)
            },
        )
    }

    private fun select(selected: ColorThemeStudioTab) {
        tab = selected
        tabButtons.forEach { (candidate, button) ->
            val isActive = candidate == selected
            if (button.isSelected != isActive) button.isSelected = isActive
            if (button.isActivated != isActive) button.isActivated = isActive
        }
        if (selected !in tabContainers) {
            tabContainers[selected] = buildTabContainer(selected)
        }
        tabContainers.forEach { (candidate, container) ->
            container.setVisibilityIfChanged(if (candidate == selected) View.VISIBLE else View.GONE)
        }
        updateBuiltTabsInPlace()
        presets.renderFooter()
        panel.colorThemeScroll.scrollTo(0, 0)
    }

    private fun buildTabContainer(targetTab: ColorThemeStudioTab): LinearLayout {
        val container = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            orientation = LinearLayout.VERTICAL
        }
        panel.colorThemeContent.addView(container)
        when (targetTab) {
            ColorThemeStudioTab.PRESETS -> presets.buildPresetsTab(container)
            ColorThemeStudioTab.ACCENT -> controls.buildAccentTab(container)
            ColorThemeStudioTab.SURFACES -> controls.buildSurfacesTab(container)
            ColorThemeStudioTab.TEXT -> controls.buildTextTab(container)
        }
        return container
    }

    private fun updateBuiltTabsInPlace() {
        presets.updatePresetsInPlace()
        controls.updateValuesInPlace()
    }

    private fun applyStyle(nextStyle: ColorThemeCustomization, focusTag: String? = null) {
        val normalized = nextStyle.normalized()
        style = normalized
        history.record(normalized)
        ColorThemeCustomizationStore.write(preferences, normalized)
        activity.applyLivePlayerAppearance()
        updateBuiltTabsInPlace()
        refreshDialogTheme()
        if (focusTag != null) {
            tabContainers[tab]?.findViewWithTag<View>(focusTag)?.requestFocus()
        }
    }

    private fun themedDrawable(drawableRes: Int) =
        ResourcesCompat.getDrawable(activity.resources, drawableRes, activity.theme)
}

private const val STUDIO_WIDTH_FRACTION = 0.92f
private const val STUDIO_MAX_WIDTH_DP = 1400f
private const val STUDIO_VERTICAL_OFFSET_DP = 10f
private const val STUDIO_HEIGHT_FRACTION = 0.72f
private const val STUDIO_MAX_HEIGHT_DP = 650f
