package app.mpvnova.player.preferences

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import app.mpvnova.player.AppearanceColorChoice
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.ColorActiveIndicatorMode
import app.mpvnova.player.ColorBorderStyle
import app.mpvnova.player.ColorCornerStyle
import app.mpvnova.player.ColorDialogDimStrength
import app.mpvnova.player.ColorFocusOutlineMode
import app.mpvnova.player.ColorFocusWashStrength
import app.mpvnova.player.ColorSurfaceBase
import app.mpvnova.player.ColorSurfaceDepth
import app.mpvnova.player.ColorTextContrast
import app.mpvnova.player.ColorTextTone
import app.mpvnova.player.ColorThemeBuiltInPreset
import app.mpvnova.player.ColorThemeCustomPresetStore
import app.mpvnova.player.ColorThemeCustomization
import app.mpvnova.player.ColorThemeCustomizationStore
import app.mpvnova.player.ColorWindowBackdrop
import app.mpvnova.player.CustomColorPickerOptions
import app.mpvnova.player.OutlinedTextView
import app.mpvnova.player.R
import app.mpvnova.player.TvScrollbars
import app.mpvnova.player.UiFont
import app.mpvnova.player.appearanceColorChoice
import app.mpvnova.player.appearanceColorChoices
import app.mpvnova.player.formatColorHex
import app.mpvnova.player.parseCustomHexColor
import app.mpvnova.player.showCustomColorPickerDialog

private object AppearanceFocusMemory {
    var pendingFocusTag: String? = null
}

internal fun Fragment.bindAppearancePreferences(view: View) {
    AppearanceTheme.migrateLegacyOled(requireContext())
    val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
    populateColorThemes(
        view.findViewById(R.id.colorThemeRow),
        preferences,
    )
    bindColorThemeScrollbar(view)
    populateColorThemeSettingsRows(view.findViewById(R.id.colorThemeSettingsRows), preferences)
    val fontRow = view.findViewById<View>(R.id.fontRow)
    bindFontRow(fontRow, view.findViewById(R.id.fontValue), preferences)
    fontRow.bindAppearanceEdgeClamp(
        clampLeft = true,
        clampRight = true,
        clampDown = true,
        onLeftToRail = { (activity as? SettingsHostNavigator)?.returnFocusToRail() },
    )
    val scrollView = view.findViewById<ScrollView>(R.id.appearanceScroll)
    val scrollbarThumb = requireActivity().findViewById<View>(R.id.settingsScrollbarThumb)
    if (scrollView != null && scrollbarThumb != null) {
        scrollbarThumb.animate().cancel()
        scrollbarThumb.alpha = 0f
        scrollbarThumb.translationY = 0f
        scrollbarThumb.scaleY = 1f
        scrollbarThumb.visibility = View.INVISIBLE
        TvScrollbars.bind(scrollView, scrollbarThumb)
    }
}

internal fun Fragment.focusAppearanceInitialTarget(root: View): Boolean {
    val pendingFocusTag = AppearanceFocusMemory.pendingFocusTag
    AppearanceFocusMemory.pendingFocusTag = null
    val pendingView = pendingFocusTag?.let { root.findViewWithTag<View>(it) }
    if (pendingView != null && pendingView.isVisible && pendingView.requestFocus()) {
        return true
    }
    val row = root.findViewById<ViewGroup>(R.id.colorThemeRow)
    val selected = row?.let { container ->
        val children = (0 until container.childCount).asSequence().map { container.getChildAt(it) }
        children.firstOrNull { it.isSelected && it.isFocusable }
            ?: children.firstOrNull { it.isFocusable }
    }
    if (selected != null) {
        val scroller = root.findViewById<HorizontalScrollView>(R.id.colorThemeScroller)
        if (scroller != null && scroller.width > 0) {
            val targetX = (selected.left - (scroller.width - selected.width) / 2).coerceAtLeast(0)
            scroller.scrollTo(targetX, 0)
        }
        return selected.requestFocus()
    }
    return false
}

private fun Fragment.populateColorThemeSettingsRows(container: LinearLayout, preferences: SharedPreferences) {
    container.removeAllViews()
    val style = AppearanceTheme.currentCustomization(requireContext())
    addPresetSettingsRow(container, style, preferences)
    populateSurfaceSettingsRows(container, style, preferences)
    populateFocusAndTextSettingsRows(container, style, preferences)
}

private fun Fragment.populateSurfaceSettingsRows(
    container: LinearLayout,
    style: ColorThemeCustomization,
    preferences: SharedPreferences,
) {
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_surface_base,
        R.string.color_theme_settings_surface_base_summary,
        ColorSurfaceBase.entries,
        style.surfaceBase,
        ColorSurfaceBase::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(surfaceBase = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_surface_depth,
        R.string.color_theme_settings_surface_depth_summary,
        ColorSurfaceDepth.entries,
        style.surfaceDepth,
        ColorSurfaceDepth::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(surfaceDepth = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_border_style,
        R.string.color_theme_settings_border_style_summary,
        ColorBorderStyle.entries,
        style.borderStyle,
        ColorBorderStyle::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(borderStyle = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_corner_style,
        R.string.color_theme_settings_corner_style_summary,
        ColorCornerStyle.entries,
        style.cornerStyle,
        ColorCornerStyle::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(cornerStyle = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_dialog_dim,
        R.string.color_theme_settings_dialog_dim_summary,
        ColorDialogDimStrength.entries,
        style.dialogDim,
        ColorDialogDimStrength::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(dialogDim = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_window_backdrop,
        R.string.color_theme_settings_window_backdrop_summary,
        ColorWindowBackdrop.entries,
        style.windowBackdrop,
        ColorWindowBackdrop::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(windowBackdrop = value)) }
}

private fun Fragment.populateFocusAndTextSettingsRows(
    container: LinearLayout,
    style: ColorThemeCustomization,
    preferences: SharedPreferences,
) {
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_focus_outline,
        R.string.color_theme_settings_focus_outline_summary,
        ColorFocusOutlineMode.entries,
        style.focusOutline,
        ColorFocusOutlineMode::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(focusOutline = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_focus_wash,
        R.string.color_theme_settings_focus_wash_summary,
        ColorFocusWashStrength.entries,
        style.focusWash,
        ColorFocusWashStrength::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(focusWash = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_active_indicator,
        R.string.color_theme_settings_active_indicator_summary,
        ColorActiveIndicatorMode.entries,
        style.activeIndicator,
        ColorActiveIndicatorMode::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(activeIndicator = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_text_tone,
        R.string.color_theme_settings_text_tone_summary,
        ColorTextTone.entries,
        style.textTone,
        ColorTextTone::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(textTone = value)) }
    addEnumChoiceRow(
        container,
        R.string.color_theme_control_text_contrast,
        R.string.color_theme_settings_text_contrast_summary,
        ColorTextContrast.entries,
        style.textContrast,
        ColorTextContrast::labelRes,
    ) { value -> ColorThemeCustomizationStore.write(preferences, style.copy(textContrast = value)) }
}

private fun Fragment.addPresetSettingsRow(
    container: LinearLayout,
    style: ColorThemeCustomization,
    preferences: SharedPreferences,
) {
    val customPresets = ColorThemeCustomPresetStore.read(preferences)
    val activeBuiltIn = ColorThemeBuiltInPreset.matching(style)
    val activeCustom = customPresets.firstOrNull { it.style == style }
    val currentLabel = activeBuiltIn?.let { getString(it.labelRes) }
        ?: activeCustom?.name
        ?: getString(R.string.color_theme_preset_custom)
    val focusTag = "appearance-row:${R.string.color_theme_settings_preset_title}"
    addChoiceRow(
        container = container,
        titleRes = R.string.color_theme_settings_preset_title,
        summaryRes = R.string.color_theme_settings_preset_summary,
        valueText = currentLabel,
        focusTag = focusTag,
    ) {
        val builtInItems = ColorThemeBuiltInPreset.entries.map { preset ->
            SettingsChoiceItem(
                title = getString(preset.labelRes),
                detail = getString(preset.summaryRes),
                checked = activeBuiltIn == preset,
            ) {
                if (preset.style != style) {
                    AppearanceFocusMemory.pendingFocusTag = focusTag
                    ColorThemeCustomizationStore.write(preferences, preset.style)
                }
            }
        }
        val customItems = customPresets.map { preset ->
            SettingsChoiceItem(
                title = preset.name,
                detail = getString(R.string.custom_preset_saved_summary),
                checked = activeBuiltIn == null && activeCustom?.name == preset.name,
            ) {
                if (preset.style != style) {
                    AppearanceFocusMemory.pendingFocusTag = focusTag
                    ColorThemeCustomizationStore.write(preferences, preset.style)
                }
            }
        }
        showSettingsChoiceDialog(
            getString(R.string.color_theme_settings_preset_title),
            builtInItems + customItems,
        )
    }
}

private fun <T> Fragment.addEnumChoiceRow(
    container: LinearLayout,
    @StringRes titleRes: Int,
    @StringRes summaryRes: Int,
    entries: List<T>,
    selected: T,
    labelOf: (T) -> Int,
    onSelected: (T) -> Unit,
) {
    val focusTag = "appearance-row:$titleRes"
    addChoiceRow(
        container = container,
        titleRes = titleRes,
        summaryRes = summaryRes,
        valueText = getString(labelOf(selected)),
        focusTag = focusTag,
    ) {
        val items = entries.map { entry ->
            SettingsChoiceItem(
                title = getString(labelOf(entry)),
                checked = entry == selected,
            ) {
                if (entry != selected) {
                    AppearanceFocusMemory.pendingFocusTag = focusTag
                    onSelected(entry)
                }
            }
        }
        showSettingsChoiceDialog(getString(titleRes), items)
    }
}

private fun Fragment.addChoiceRow(
    container: LinearLayout,
    @StringRes titleRes: Int,
    @StringRes summaryRes: Int,
    valueText: String,
    focusTag: String,
    onClick: () -> Unit,
) {
    val row = LayoutInflater.from(requireContext())
        .inflate(R.layout.item_appearance_choice_row, container, false)
    row.tag = focusTag
    row.findViewById<TextView>(R.id.appearanceChoiceTitle).setText(titleRes)
    row.findViewById<TextView>(R.id.appearanceChoiceSummary).setText(summaryRes)
    row.findViewById<TextView>(R.id.appearanceChoiceValue).text = valueText
    row.setOnClickListener { onClick() }
    row.bindAppearanceEdgeClamp(
        clampLeft = true,
        clampRight = true,
        clampDown = false,
        onLeftToRail = { (activity as? SettingsHostNavigator)?.returnFocusToRail() },
    )
    container.addView(row)
}

private fun View.bindAppearanceEdgeClamp(
    clampLeft: Boolean,
    clampRight: Boolean,
    clampDown: Boolean,
    onLeftToRail: (() -> Unit)? = null,
) {
    setOnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (clampLeft) {
                onLeftToRail?.invoke()
                true
            } else {
                false
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> clampRight
            KeyEvent.KEYCODE_DPAD_DOWN -> clampDown
            else -> false
        }
    }
}

private fun Fragment.bindColorThemeScrollbar(view: View) {
    val scroller = view.findViewById<HorizontalScrollView>(R.id.colorThemeScroller)
    val track = view.findViewById<FrameLayout>(R.id.colorThemeScrollbarTrack)
    val thumb = view.findViewById<View>(R.id.colorThemeScrollbarThumb)
    bindHorizontalScrollbar(scroller, track, thumb)
}

internal fun Fragment.bindHorizontalScrollbar(
    scroller: HorizontalScrollView,
    track: FrameLayout,
    thumb: View,
    collapseWhenHidden: Boolean = false,
) {
    val minThumbWidthPx = dp(THEME_SCROLLBAR_MIN_THUMB_DP)
    val update = { updateHorizontalScrollbar(scroller, track, thumb, minThumbWidthPx, collapseWhenHidden) }
    var updatePending = false
    val deferredUpdate = Runnable {
        updatePending = false
        update()
    }
    val scheduleUpdate = {
        if (!updatePending) {
            updatePending = true
            scroller.post(deferredUpdate)
        }
    }

    val scrollListener = ViewTreeObserver.OnScrollChangedListener { update() }
    val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleUpdate() }
    scroller.viewTreeObserver.addOnScrollChangedListener(scrollListener)
    scroller.addOnLayoutChangeListener(layoutListener)
    scroller.getChildAt(0)?.addOnLayoutChangeListener(layoutListener)
    track.addOnLayoutChangeListener(layoutListener)
    scroller.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            v.removeOnAttachStateChangeListener(this)
            scroller.removeCallbacks(deferredUpdate)
            updatePending = false
            if (scroller.viewTreeObserver.isAlive) {
                scroller.viewTreeObserver.removeOnScrollChangedListener(scrollListener)
            }
            scroller.removeOnLayoutChangeListener(layoutListener)
            scroller.getChildAt(0)?.removeOnLayoutChangeListener(layoutListener)
            track.removeOnLayoutChangeListener(layoutListener)
        }
    })
    scheduleUpdate()
}

private fun updateHorizontalScrollbar(
    scroller: HorizontalScrollView,
    track: FrameLayout,
    thumb: View,
    minThumbWidthPx: Int,
    collapseWhenHidden: Boolean,
) {
    if (!scroller.isAttachedToWindow) return
    val hiddenVisibility = if (collapseWhenHidden) View.GONE else View.INVISIBLE
    if (scroller.visibility != View.VISIBLE) {
        if (track.visibility != hiddenVisibility) {
            track.visibility = hiddenVisibility
        }
        return
    }
    val contentWidth = scroller.getChildAt(0)?.width ?: 0
    val viewportWidth = scroller.width - scroller.paddingLeft - scroller.paddingRight
    val scrollRange = contentWidth - viewportWidth
    val effectiveTrackWidth = if (track.width > 0) track.width else viewportWidth
    val hasOverflow = scrollRange > 0 && viewportWidth > 0 && effectiveTrackWidth > 0
    val targetVisibility = if (hasOverflow) View.VISIBLE else hiddenVisibility
    if (track.visibility != targetVisibility) {
        track.visibility = targetVisibility
    }
    val trackWidth = track.width
    if (!hasOverflow || trackWidth <= 0) return

    val thumbWidth = ((viewportWidth.toFloat() / contentWidth) * trackWidth)
        .toInt()
        .coerceIn(minOf(minThumbWidthPx, trackWidth), trackWidth)
    val maxTravel = trackWidth - thumbWidth
    val scrollFraction = (scroller.scrollX.toFloat() / scrollRange).coerceIn(0f, 1f)
    val targetX = (scrollFraction * maxTravel).toInt().toFloat()
    val params = thumb.layoutParams as FrameLayout.LayoutParams
    if (params.width != thumbWidth) {
        params.width = thumbWidth
        thumb.layoutParams = params
    }
    if (thumb.translationX != targetX) {
        thumb.translationX = targetX
    }
}

internal fun Fragment.populateColorThemes(
    row: LinearLayout,
    preferences: SharedPreferences,
) {
    row.removeAllViews()
    val context = requireContext()
    val style = AppearanceTheme.currentCustomization(context)
    val hasCustomAccent = style.customAccentHex != null
    val tileBgState = AppCompatResources.getDrawable(context, R.drawable.bg_appearance_tile)?.constantState
    appearanceColorChoices.forEachIndexed { index, choice ->
        val isSelected = !hasCustomAccent && style.accentId == choice.value
        row.addView(createThemeTile(choice, isSelected, preferences, tileBgState).apply {
            if (index == 0) {
                bindAppearanceEdgeClamp(
                    clampLeft = true,
                    clampRight = false,
                    clampDown = false,
                    onLeftToRail = { (activity as? SettingsHostNavigator)?.returnFocusToRail() },
                )
            }
        })
    }
    row.addView(createCustomAccentTile(style, hasCustomAccent, preferences, tileBgState).apply {
        bindAppearanceEdgeClamp(
            clampLeft = appearanceColorChoices.isEmpty(),
            clampRight = true,
            clampDown = false,
            onLeftToRail = { (activity as? SettingsHostNavigator)?.returnFocusToRail() },
        )
    })
}

private fun Fragment.createCustomAccentTile(
    style: ColorThemeCustomization,
    selected: Boolean,
    preferences: SharedPreferences,
    tileBgState: android.graphics.drawable.Drawable.ConstantState?,
): View {
    val context = requireContext()
    val displayColor = parseCustomHexColor(style.customAccentHex)
        ?: appearanceColorChoice(style.accentId).color
    val label = style.customAccentHex ?: getString(R.string.color_theme_preset_custom)
    val tile = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        isSelected = selected
        nextFocusUpId = R.id.settings_back_focus_target
        tag = FOCUS_TAG_CUSTOM_ACCENT
        background = tileBgState?.newDrawable(context.resources)?.mutate()
            ?: AppCompatResources.getDrawable(context, R.drawable.bg_appearance_tile)
        contentDescription = getString(R.string.custom_color_button)
        setPadding(
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
        )
        setOnClickListener { openSettingsCustomAccentPicker(preferences) }
    }
    tile.layoutParams = LinearLayout.LayoutParams(dp(THEME_TILE_WIDTH_DP), dp(THEME_TILE_HEIGHT_DP)).apply {
        marginEnd = dp(THEME_TILE_MARGIN_END_DP)
    }
    tile.addView(
        createCustomSwatchCircle(displayColor),
        LinearLayout.LayoutParams(dp(THEME_SWATCH_SIZE_DP), dp(THEME_SWATCH_SIZE_DP)),
    )
    tile.addView(
        createCustomAccentLabel(label, selected),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(THEME_LABEL_TOP_MARGIN_DP)
        },
    )
    return tile
}

private fun Fragment.openSettingsCustomAccentPicker(preferences: SharedPreferences) {
    val context = requireContext()
    val current = AppearanceTheme.currentCustomization(context)
    val initial = parseCustomHexColor(current.customAccentHex)
        ?: appearanceColorChoice(current.accentId).color
    showCustomColorPickerDialog(
        context = requireActivity(),
        options = CustomColorPickerOptions(
            title = getString(R.string.color_theme_section_accent_palette),
            initialColor = initial,
            allowClear = current.customAccentHex != null,
            clearLabel = getString(R.string.custom_color_use_default),
            onColorApplied = { picked ->
                AppearanceFocusMemory.pendingFocusTag = FOCUS_TAG_CUSTOM_ACCENT
                ColorThemeCustomizationStore.write(
                    preferences,
                    current.copy(customAccentHex = formatColorHex(picked)),
                )
            },
            onCleared = {
                AppearanceFocusMemory.pendingFocusTag = FOCUS_TAG_CUSTOM_ACCENT
                ColorThemeCustomizationStore.write(
                    preferences,
                    current.copy(customAccentHex = null),
                )
            },
        ),
    )
}

private fun Fragment.createCustomSwatchCircle(displayColor: Int): FrameLayout =
    FrameLayout(requireContext()).apply {
        val rim = Color.rgb(NOVA_BORDER_CHANNEL, NOVA_BORDER_CHANNEL, NOVA_BORDER_CHANNEL)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(displayColor)
            setStroke(dp(THEME_SWATCH_STROKE_DP), rim)
        }
    }

private fun Fragment.createCustomAccentLabel(label: String, selected: Boolean): OutlinedTextView =
    OutlinedTextView(requireContext()).apply {
        text = label
        setTextColor(requireContext().getColor(if (selected) R.color.tv_text else R.color.tv_text_dim))
        textSize = THEME_LABEL_TEXT_SIZE_SP
        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        setPadding(dp(THEME_LABEL_HORIZONTAL_PADDING_DP), 0, dp(THEME_LABEL_HORIZONTAL_PADDING_DP), 0)
        UiFont.applyToTextView(this)
        AppearanceTheme.applyTextPalette(this)
    }

private fun Fragment.createThemeTile(
    choice: AppearanceColorChoice,
    selected: Boolean,
    preferences: SharedPreferences,
    tileBgState: android.graphics.drawable.Drawable.ConstantState?,
): View {
    val context = requireContext()
    val focusTag = "appearance-swatch:${choice.value}"
    val tile = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        isSelected = selected
        nextFocusUpId = R.id.settings_back_focus_target
        tag = focusTag
        background = tileBgState?.newDrawable(context.resources)?.mutate()
            ?: AppCompatResources.getDrawable(context, R.drawable.bg_appearance_tile)
        contentDescription = getString(choice.labelRes)
        setPadding(
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
        )
        setOnClickListener {
            val current = AppearanceTheme.currentCustomization(context)
            if (current.customAccentHex == null && current.accentId == choice.value) return@setOnClickListener
            AppearanceFocusMemory.pendingFocusTag = focusTag
            ColorThemeCustomizationStore.write(
                preferences,
                current.copy(accentId = choice.value, customAccentHex = null),
            )
        }
    }
    tile.layoutParams = LinearLayout.LayoutParams(dp(THEME_TILE_WIDTH_DP), dp(THEME_TILE_HEIGHT_DP)).apply {
        marginEnd = dp(THEME_TILE_MARGIN_END_DP)
    }
    tile.addView(
        createThemeSwatch(choice),
        LinearLayout.LayoutParams(dp(THEME_SWATCH_SIZE_DP), dp(THEME_SWATCH_SIZE_DP)),
    )
    tile.addView(
        createThemeLabel(choice, selected),
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(THEME_LABEL_TOP_MARGIN_DP)
        },
    )
    return tile
}

private fun Fragment.createThemeSwatch(choice: AppearanceColorChoice): FrameLayout =
    FrameLayout(requireContext()).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(choice.color)
            setStroke(
                dp(THEME_SWATCH_STROKE_DP),
                if (choice.value == "nova") {
                    Color.rgb(NOVA_BORDER_CHANNEL, NOVA_BORDER_CHANNEL, NOVA_BORDER_CHANNEL)
                } else {
                    choice.color
                },
            )
        }
    }

private fun Fragment.createThemeLabel(
    choice: AppearanceColorChoice,
    selected: Boolean,
): OutlinedTextView = OutlinedTextView(requireContext()).apply {
    text = getString(choice.labelRes)
    setTextColor(requireContext().getColor(if (selected) R.color.tv_text else R.color.tv_text_dim))
    textSize = THEME_LABEL_TEXT_SIZE_SP
    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    gravity = Gravity.CENTER
    includeFontPadding = false
    setPadding(dp(THEME_LABEL_HORIZONTAL_PADDING_DP), 0, dp(THEME_LABEL_HORIZONTAL_PADDING_DP), 0)
    UiFont.applyToTextView(this)
    AppearanceTheme.applyTextPalette(this)
}

private fun Fragment.bindFontRow(
    row: View,
    valueView: TextView,
    preferences: SharedPreferences,
) {
    row.tag = FOCUS_TAG_UI_FONT
    valueView.text = UiFont.currentLabel(requireContext())
    row.setOnClickListener {
        val selected = UiFont.currentValue(requireContext())
        val items = UiFont.choices.map { choice ->
            SettingsChoiceItem(
                title = getString(choice.titleRes),
                detail = getString(choice.detailRes),
                checked = choice.value == selected,
            ) {
                if (choice.value != selected) {
                    AppearanceFocusMemory.pendingFocusTag = FOCUS_TAG_UI_FONT
                    preferences.edit().putString(UiFont.PREF_KEY, choice.value).apply()
                }
            }
        }
        showSettingsChoiceDialog(getString(R.string.appearance_ui_font_title), items)
    }
}

private fun Fragment.dp(value: Int): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    value.toFloat(),
    resources.displayMetrics,
).toInt()

private const val FOCUS_TAG_CUSTOM_ACCENT = "appearance-swatch:custom"
private const val FOCUS_TAG_UI_FONT = "appearance-row:ui_font"
private const val THEME_TILE_PADDING_DP = 8
private const val THEME_TILE_WIDTH_DP = 88
private const val THEME_TILE_HEIGHT_DP = 86
private const val THEME_TILE_MARGIN_END_DP = 18
private const val THEME_SWATCH_STROKE_DP = 1
private const val THEME_SWATCH_SIZE_DP = 40
private const val THEME_LABEL_TEXT_SIZE_SP = 12f
private const val THEME_LABEL_TOP_MARGIN_DP = 8
private const val THEME_LABEL_HORIZONTAL_PADDING_DP = 2
private const val THEME_SCROLLBAR_MIN_THUMB_DP = 48

private const val NOVA_BORDER_CHANNEL = 210
