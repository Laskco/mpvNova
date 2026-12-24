package app.mpvnova.player

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources

internal class SubtitleStylePresetsGrid(
    private val context: Context,
    private val onSelectBuiltIn: (SubtitleStyleBuiltInPreset) -> Unit,
    private val onSelectSaved: (Int) -> Unit,
) {
    data class SavedEntry(
        val index: Int,
        val name: String,
        val detail: String,
    )

    data class Snapshot(
        val saved: List<SavedEntry>,
        val activeBuiltIn: SubtitleStyleBuiltInPreset?,
        val activeSavedName: String?,
    )

    val container: LinearLayout = LinearLayout(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }

    private val builtInButtons = mutableListOf<Pair<SubtitleStyleBuiltInPreset, Button>>()
    private val savedButtons = mutableListOf<Pair<String, Button>>()
    private var builtColumns = 0
    private var lastSavedSignature: List<SavedEntry>? = null
    private var savedSection: LinearLayout? = null

    fun render(columns: Int, snapshot: Snapshot) {
        if (builtColumns != columns) {
            builtColumns = columns
            rebuildAll(columns, snapshot.saved)
        } else if (lastSavedSignature != snapshot.saved) {
            rebuildSavedSection(columns, snapshot.saved)
        }
        updateHighlights(snapshot.activeBuiltIn, snapshot.activeSavedName)
    }

    fun focusActivePreset() {
        val target = savedButtons.firstOrNull { (_, button) -> button.isSelected }?.second
            ?: builtInButtons.firstOrNull { (_, button) -> button.isSelected }?.second
            ?: builtInButtons.firstOrNull()?.second
        target?.requestFocus()
    }

    private fun rebuildAll(columns: Int, saved: List<SavedEntry>) {
        builtInButtons.clear()
        savedButtons.clear()
        container.removeAllViews()
        addSectionHeading(container, R.string.player_ui_section_built_in_presets, topMargin = false)
        SubtitleStyleBuiltInPreset.entries.chunked(columns).forEach { chunk ->
            val row = newRow(container)
            chunk.forEach { preset ->
                val text = context.getString(
                    R.string.player_ui_preset_text_format,
                    context.getString(preset.labelRes),
                    context.getString(preset.summaryRes),
                )
                val button = createPresetButton(text) { onSelectBuiltIn(preset) }
                row.addView(button)
                builtInButtons += preset to button
            }
            repeat(columns - chunk.size) { row.addView(View(context), spacerParams()) }
        }
        val section = LinearLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            orientation = LinearLayout.VERTICAL
        }
        container.addView(section)
        savedSection = section
        rebuildSavedSection(columns, saved)
    }

    private fun rebuildSavedSection(columns: Int, saved: List<SavedEntry>) {
        lastSavedSignature = saved
        val section = savedSection ?: return
        savedButtons.clear()
        section.removeAllViews()
        if (saved.isEmpty()) {
            section.setVisibilityIfChanged(View.GONE)
            return
        }
        section.setVisibilityIfChanged(View.VISIBLE)
        addSectionHeading(section, R.string.player_ui_section_saved_presets, topMargin = true)
        saved.chunked(columns).forEach { chunk ->
            val row = newRow(section)
            chunk.forEach { entry ->
                val text = context.getString(
                    R.string.player_ui_preset_text_format,
                    entry.name,
                    entry.detail,
                )
                val button = createPresetButton(text) { onSelectSaved(entry.index) }
                row.addView(button)
                savedButtons += entry.name to button
            }
            repeat(columns - chunk.size) { row.addView(View(context), spacerParams()) }
        }
    }

    private fun updateHighlights(
        activeBuiltIn: SubtitleStyleBuiltInPreset?,
        activeSavedName: String?,
    ) {
        builtInButtons.forEach { (preset, button) ->
            val selected = activeSavedName == null && activeBuiltIn == preset
            if (button.isSelected != selected) button.isSelected = selected
            if (button.isActivated != selected) button.isActivated = selected
        }
        savedButtons.forEach { (name, button) ->
            val selected = activeSavedName != null && name.equals(activeSavedName, ignoreCase = true)
            if (button.isSelected != selected) button.isSelected = selected
            if (button.isActivated != selected) button.isActivated = selected
        }
    }

    private fun addSectionHeading(parent: LinearLayout, @StringRes titleRes: Int, topMargin: Boolean) {
        parent.addView(
            TextView(context).apply {
                setText(titleRes)
                setTextAppearance(R.style.MpvTv_TextSmallCaps)
                setTextColor(context.themedColor(R.attr.mpvAccentHot, R.color.tv_purple_hot))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin.takeIf { it }?.let { this.topMargin = dp(SECTION_TOP_MARGIN_DP) }
                    bottomMargin = dp(SECTION_BOTTOM_MARGIN_DP)
                    marginStart = dp(CARD_MARGIN_DP)
                }
                UiFont.applyToTextView(this)
            },
        )
    }

    private fun newRow(parent: LinearLayout): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(ROW_BOTTOM_MARGIN_DP) }
        parent.addView(this)
    }

    private fun createPresetButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, dp(CARD_HEIGHT_DP), 1f).apply {
            marginStart = dp(CARD_MARGIN_DP)
            marginEnd = dp(CARD_MARGIN_DP)
        }
        setPadding(dp(CARD_H_PADDING_DP), 0, dp(CARD_H_PADDING_DP), 0)
        background = AppCompatResources.getDrawable(context, R.drawable.bg_player_title_style_tab)
        isAllCaps = false
        setTextColor(context.getColor(R.color.tv_text))
        text = label
        textSize = CARD_TEXT_SP
        gravity = Gravity.CENTER
        stateListAnimator = null
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
        setOnClickListener { onClick() }
    }

    private fun spacerParams() = LinearLayout.LayoutParams(0, 1, 1f).apply {
        marginStart = dp(CARD_MARGIN_DP)
        marginEnd = dp(CARD_MARGIN_DP)
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
}

private const val CARD_HEIGHT_DP = 68
private const val CARD_MARGIN_DP = 5
private const val CARD_H_PADDING_DP = 10
private const val CARD_TEXT_SP = 11f
private const val ROW_BOTTOM_MARGIN_DP = 8
private const val SECTION_TOP_MARGIN_DP = 10
private const val SECTION_BOTTOM_MARGIN_DP = 6
