package app.mpvnova.player

import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.DialogPlayerUiControlRowBinding
import app.mpvnova.player.databinding.DialogPlayerUiCustomizationBinding
import app.mpvnova.player.preferences.SettingsChoiceItem

private enum class PlayerUiEditorTab { PRESETS, SURFACE, LAYOUT, CONTROLS }

internal fun MPVActivity.openPlayerUiCustomizationPanel() {
    val restorePlayback = keepPlaybackForDialog()
    val panel = DialogPlayerUiCustomizationBinding.inflate(layoutInflater)
    val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    lateinit var dialog: AlertDialog
    val controller = PlayerUiCustomizationPanelController(this, panel, preferences)

    dialog = AlertDialog.Builder(this).setView(panel.root).create()
    panel.playerUiDoneBtn.setOnClickListener { dialog.dismiss() }
    dialog.setOnDismissListener {
        restorePlayback()
        applyPlayerUiCustomization()
        refreshVisibleControlsTimeout()
        reopenDrawerIfPending()
    }
    controller.bind()
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.92f,
            maxWidthDp = 1400f,
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            verticalOffsetDp = 10f,
            heightFraction = 0.72f,
            maxHeightDp = 650f,
        ),
        PlayerDialogChrome.CONTROLS_PREVIEW,
    )
    binding.controls.visibility = View.VISIBLE
    if (filterTintsDirty) refreshAllFilterTints()
    applyPlayerUiCustomization()
    panel.playerUiPresetTab.requestFocus()
}

private class PlayerUiCustomizationPanelController(
    private val activity: MPVActivity,
    private val panel: DialogPlayerUiCustomizationBinding,
    private val preferences: SharedPreferences,
) {
    private var tab = PlayerUiEditorTab.PRESETS
    private val history = PlayerAppearanceEditHistory(activity.playerUiCustomization.normalized())
    private val tabContainers = mutableMapOf<PlayerUiEditorTab, LinearLayout>()
    private val tabButtons = mapOf(
        PlayerUiEditorTab.PRESETS to panel.playerUiPresetTab,
        PlayerUiEditorTab.SURFACE to panel.playerUiSurfaceTab,
        PlayerUiEditorTab.LAYOUT to panel.playerUiLayoutTab,
        PlayerUiEditorTab.CONTROLS to panel.playerUiControlsTab,
    )
    private val editorControlViewsByTab = mutableMapOf<PlayerUiEditorTab, List<EditorControlView>>()
    private var controlsContainer: LinearLayout? = null
    private val controlRows = mutableMapOf<PlayerBarControl, DialogPlayerUiControlRowBinding>()
    private val presets = PlayerUiCustomizationPresets(activity, panel, preferences, ::applyStyle)

    fun bind() {
        panel.playerUiScroll.isFocusable = false
        panel.playerUiScroll.isFocusableInTouchMode = false
        TooltipCompat.setTooltipText(panel.playerUiMoreBtn, activity.getString(R.string.appearance_editor_actions))
        panel.playerUiMoreBtn.setOnClickListener { showEditorActions() }
        panel.playerUiPresetTab.setOnClickListener { select(PlayerUiEditorTab.PRESETS) }
        panel.playerUiSurfaceTab.setOnClickListener { select(PlayerUiEditorTab.SURFACE) }
        panel.playerUiLayoutTab.setOnClickListener { select(PlayerUiEditorTab.LAYOUT) }
        panel.playerUiControlsTab.setOnClickListener { select(PlayerUiEditorTab.CONTROLS) }
        presets.bindFooterActions()
        panel.playerUiResetBtn.setOnClickListener {
            presets.clearSelection()
            applyStyle(PlayerUiCustomization.DEFAULT)
        }
        select(PlayerUiEditorTab.PRESETS)
    }

    private fun showEditorActions() {
        activity.showAppearanceEditorActions(
            history = history,
            applyStyle = { applyStyle(it) },
            copyActions = listOf(
                SettingsChoiceItem(
                    activity.getString(R.string.appearance_copy_title_surface),
                    detail = activity.getString(R.string.appearance_copy_surface_detail),
                ) {
                    applyStyle(activity.playerUiCustomization.withSurfaceFrom(activity.playerTitleStyle.titlePanel))
                },
                SettingsChoiceItem(
                    activity.getString(R.string.appearance_copy_clock_surface),
                    detail = activity.getString(R.string.appearance_copy_surface_detail),
                ) {
                    applyStyle(activity.playerUiCustomization.withSurfaceFrom(activity.playerTitleStyle.clockPanel))
                },
            ),
            exportPreset = {
                activity.presetTransfer.exportPlayerBar(
                    presets.exportName,
                    activity.playerUiCustomization,
                )
            },
            importPreset = {
                activity.presetTransfer.importPlayerBar(presets::acceptImported)
            },
        )
    }

    private fun select(selected: PlayerUiEditorTab) {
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
        updateTabInPlace(selected)
        presets.renderFooter()
        panel.playerUiScroll.scrollTo(0, 0)
    }

    private fun buildTabContainer(targetTab: PlayerUiEditorTab): LinearLayout {
        val container = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            orientation = LinearLayout.VERTICAL
        }
        panel.playerUiContent.addView(container)
        when (targetTab) {
            PlayerUiEditorTab.PRESETS -> presets.buildPresetsTab(container)
            PlayerUiEditorTab.SURFACE -> editorControlViewsByTab[targetTab] = activity.renderPlayerUiEditorSections(
                container,
                activity.playerUiSurfaceSections(),
                ::applyStyle,
            )
            PlayerUiEditorTab.LAYOUT -> editorControlViewsByTab[targetTab] = activity.renderPlayerUiEditorSections(
                container,
                activity.playerUiLayoutSections(),
                ::applyStyle,
            )
            PlayerUiEditorTab.CONTROLS -> buildControlsTab(container)
        }
        return container
    }

    private fun updateBuiltTabsInPlace() {
        tabContainers.keys.forEach(::updateTabInPlace)
    }

    private fun updateTabInPlace(targetTab: PlayerUiEditorTab) {
        when (targetTab) {
            PlayerUiEditorTab.PRESETS -> presets.updatePresetsInPlace()
            PlayerUiEditorTab.SURFACE, PlayerUiEditorTab.LAYOUT -> {
                editorControlViewsByTab[targetTab].orEmpty().forEach { controlView ->
                    controlView.binding.titleStyleControlValue.setTextIfChanged(controlView.control.value())
                    controlView.binding.titleStyleControlValue.applyColorPillSwatch(
                        controlView.control.colorPreview?.invoke(),
                    )
                }
            }
            PlayerUiEditorTab.CONTROLS -> updateControlsInPlace()
        }
    }

    private fun buildControlsTab(container: LinearLayout) {
        activity.addPlayerUiSectionHeading(container, R.string.player_ui_section_button_order, false)
        val rowsHost = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            orientation = LinearLayout.VERTICAL
        }
        container.addView(rowsHost)
        controlsContainer = rowsHost
        controlRows.clear()
        val inflater = LayoutInflater.from(activity)
        activity.playerUiCustomization.controlOrder.forEach { control ->
            val row = inflateControlRow(inflater, rowsHost, control)
            controlRows[control] = row
            rowsHost.addView(row.root)
        }
        updateControlsInPlace()
    }

    private fun inflateControlRow(
        inflater: LayoutInflater,
        parent: LinearLayout,
        control: PlayerBarControl,
    ): DialogPlayerUiControlRowBinding {
        val row = DialogPlayerUiControlRowBinding.inflate(inflater, parent, false)
        UiFont.applyToTextView(row.playerUiControlVisibility)
        AppearanceTheme.applyTextPalette(row.playerUiControlVisibility)
        row.playerUiControlLabel.setText(control.labelRes)
        row.playerUiControlVisibility.isEnabled = true
        row.playerUiControlVisibility.isClickable = control.canHide
        row.playerUiControlVisibility.isFocusable = true
        row.playerUiControlVisibility.alpha = if (control.canHide) 1f else PROTECTED_CONTROL_ALPHA
        row.playerUiControlVisibility.tag = "control:${control.prefValue}:visibility"
        row.playerUiControlLeft.tag = "control:${control.prefValue}:up"
        row.playerUiControlRight.tag = "control:${control.prefValue}:down"
        if (control.canHide) {
            row.playerUiControlVisibility.setOnClickListener { view ->
                val hidden = activity.playerUiCustomization.hiddenControls.toMutableSet()
                if (!hidden.add(control)) hidden.remove(control)
                applyStyle(
                    activity.playerUiCustomization.copy(hiddenControls = hidden),
                    view.tag as String,
                )
            }
        }
        row.playerUiControlLeft.setOnClickListener { view -> moveControl(control, -1, view.tag as String) }
        row.playerUiControlRight.setOnClickListener { view -> moveControl(control, 1, view.tag as String) }
        return row
    }

    private fun updateControlsInPlace() {
        val host = controlsContainer ?: return
        val order = activity.playerUiCustomization.controlOrder
        order.forEachIndexed { index, control ->
            val row = controlRows[control] ?: return@forEachIndexed
            if (host.getChildAt(index) !== row.root) {
                if (row.root.parent === host) host.removeView(row.root)
                host.addView(row.root, index)
            }
            val visible = activity.playerUiCustomization.isControlVisible(control)
            val statusRes = when {
                !control.canHide -> R.string.player_ui_control_protected
                visible -> R.string.player_ui_control_shown
                else -> R.string.player_ui_control_hidden
            }
            row.playerUiControlVisibility.setTextIfChanged(activity.getString(statusRes))
            if (row.playerUiControlVisibility.isChecked != visible) {
                row.playerUiControlVisibility.isChecked = visible
            }
            val canMoveUp = index > 0
            if (row.playerUiControlLeft.isEnabled != canMoveUp) {
                row.playerUiControlLeft.isEnabled = canMoveUp
            }
            val canMoveDown = index < order.lastIndex
            if (row.playerUiControlRight.isEnabled != canMoveDown) {
                row.playerUiControlRight.isEnabled = canMoveDown
            }
        }
    }

    private fun moveControl(control: PlayerBarControl, delta: Int, focusTag: String) {
        val order = activity.playerUiCustomization.controlOrder.toMutableList()
        val from = order.indexOf(control)
        val to = (from + delta).coerceIn(0, order.lastIndex)
        if (from == to) return
        order.removeAt(from)
        order.add(to, control)
        val resolvedFocusTag = when {
            order.size <= 1 -> "control:${control.prefValue}:visibility"
            delta < 0 && to == 0 -> "control:${control.prefValue}:down"
            delta > 0 && to == order.lastIndex -> "control:${control.prefValue}:up"
            else -> focusTag
        }
        applyStyle(activity.playerUiCustomization.copy(controlOrder = order), resolvedFocusTag)
    }

    private fun applyStyle(style: PlayerUiCustomization, focusTag: String? = null) {
        activity.playerUiCustomization = style.normalized()
        history.record(activity.playerUiCustomization)
        PlayerUiCustomizationStore.write(preferences, activity.playerUiCustomization)
        activity.applyPlayerUiCustomization()
        updateBuiltTabsInPlace()
        presets.renderFooter()
        if (focusTag != null && !focusTag.startsWith(EDITOR_FOCUS_TAG_PREFIX)) {
            tabContainers[tab]?.findViewWithTag<View>(focusTag)
                ?.takeIf { it.isEnabled && it.isFocusable }
                ?.requestFocus()
        }
    }
}

internal fun MPVActivity.newPlayerUiEditorRow(parent: LinearLayout) = LinearLayout(this).apply {
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    )
    orientation = LinearLayout.HORIZONTAL
    setPadding(0, playerUiDp(ROW_PADDING_DP), 0, playerUiDp(ROW_PADDING_DP))
    parent.addView(this)
}

internal fun MPVActivity.addPlayerUiSectionHeading(
    parent: LinearLayout,
    @StringRes labelRes: Int,
    hasTopGap: Boolean,
    @StringRes hintRes: Int? = null,
) {
    val row = LinearLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = if (hasTopGap) playerUiDp(SECTION_TOP_GAP_DP) else 0
            bottomMargin = playerUiDp(SECTION_BOTTOM_GAP_DP)
        }
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(TextView(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setText(labelRes)
        setTextColor(themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
        setTypeface(typeface, Typeface.BOLD)
        textSize = SECTION_TEXT_SIZE_SP
        UiFont.applyToTextView(this)
    })
    if (hintRes != null) {
        row.addView(TextView(this).apply {
            setText(hintRes)
            setTextColor(getColor(R.color.tv_text_dim))
            textSize = SECTION_HINT_TEXT_SIZE_SP
            UiFont.applyToTextView(this)
            AppearanceTheme.applyTextPalette(this)
        })
    }
    parent.addView(row)
}

internal fun MPVActivity.playerUiDp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()

private const val ROW_PADDING_DP = 3
private const val EDITOR_FOCUS_TAG_PREFIX = "editor:"
private const val PROTECTED_CONTROL_ALPHA = 0.68f
private const val SECTION_TOP_GAP_DP = 12
private const val SECTION_BOTTOM_GAP_DP = 6
private const val SECTION_TEXT_SIZE_SP = 11f
private const val SECTION_HINT_TEXT_SIZE_SP = 10.5f
