package app.mpvnova.player.preferences

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import app.mpvnova.player.AppearanceColorChoice
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.OutlinedTextView
import app.mpvnova.player.R
import app.mpvnova.player.UiFont
import app.mpvnova.player.appearanceColorChoices

internal fun Fragment.bindAppearancePreferences(view: View) {
    AppearanceTheme.migrateLegacyOled(requireContext())
    val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
    populateColorThemes(view.findViewById(R.id.colorThemeRow), preferences)
    bindColorThemeScrollbar(view)
    bindFontRow(view.findViewById(R.id.fontRow), view.findViewById(R.id.fontValue), preferences)
    view.findViewById<View>(R.id.materialYouRow).apply {
        visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) View.VISIBLE else View.GONE
        if (visibility == View.VISIBLE) {
            bindSwitchRow(this, findViewById(R.id.materialYouSwitch), "material_you_theming", preferences)
        }
    }
    bindSwitchRow(
        view.findViewById(R.id.amoledRow),
        view.findViewById(R.id.amoledSwitch),
        AppearanceTheme.PREF_AMOLED_MODE,
        preferences,
    )
    bindSwitchRow(
        view.findViewById(R.id.pureBlackRow),
        view.findViewById(R.id.pureBlackSwitch),
        AppearanceTheme.PREF_PURE_BLACK_SURFACES,
        preferences,
    )
}

private fun Fragment.bindColorThemeScrollbar(view: View) {
    val scroller = view.findViewById<HorizontalScrollView>(R.id.colorThemeScroller)
    val track = view.findViewById<FrameLayout>(R.id.colorThemeScrollbarTrack)
    val thumb = view.findViewById<View>(R.id.colorThemeScrollbarThumb)
    val update = { updateColorThemeScrollbar(scroller, track, thumb) }

    val scrollListener = ViewTreeObserver.OnScrollChangedListener { update() }
    val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
    scroller.viewTreeObserver.addOnScrollChangedListener(scrollListener)
    scroller.addOnLayoutChangeListener(layoutListener)
    track.addOnLayoutChangeListener(layoutListener)
    scroller.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            if (scroller.viewTreeObserver.isAlive) {
                scroller.viewTreeObserver.removeOnScrollChangedListener(scrollListener)
            }
            scroller.removeOnLayoutChangeListener(layoutListener)
            track.removeOnLayoutChangeListener(layoutListener)
        }
    })
    scroller.post { update() }
}

private fun Fragment.updateColorThemeScrollbar(
    scroller: HorizontalScrollView,
    track: FrameLayout,
    thumb: View,
) {
    val contentWidth = scroller.getChildAt(0)?.width ?: 0
    val viewportWidth = scroller.width - scroller.paddingLeft - scroller.paddingRight
    val scrollRange = contentWidth - viewportWidth
    val trackWidth = track.width
    val hasOverflow = scrollRange > 0 && viewportWidth > 0 && trackWidth > 0
    val targetVisibility = if (hasOverflow) View.VISIBLE else View.INVISIBLE
    if (track.visibility != targetVisibility) {
        track.visibility = targetVisibility
    }
    if (!hasOverflow) return

    val thumbWidth = ((viewportWidth.toFloat() / contentWidth) * trackWidth)
        .toInt()
        .coerceIn(dp(THEME_SCROLLBAR_MIN_THUMB_DP), trackWidth)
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

private fun Fragment.populateColorThemes(row: LinearLayout, preferences: SharedPreferences) {
    row.removeAllViews()
    val selectedTheme = AppearanceTheme.currentValue(requireContext())
    appearanceColorChoices.forEach { choice ->
        val isSelected = selectedTheme == choice.value
        row.addView(createThemeTile(choice, isSelected, preferences).apply {
            if (isSelected) requestFocus()
        })
    }
}

private fun Fragment.createThemeTile(
    choice: AppearanceColorChoice,
    selected: Boolean,
    preferences: SharedPreferences,
): View {
    val context = requireContext()
    val tile = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        isSelected = selected
        background = AppCompatResources.getDrawable(context, R.drawable.bg_appearance_tile)
        contentDescription = getString(choice.labelRes)
        setPadding(
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
            dp(THEME_TILE_PADDING_DP),
        )
        setOnClickListener {
            if (preferences.getString(AppearanceTheme.PREF_KEY, AppearanceTheme.DEFAULT_VALUE) == choice.value) {
                return@setOnClickListener
            }
            preferences.edit()
                .putString(AppearanceTheme.PREF_KEY, choice.value)
                .apply()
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
    setTextColor(Color.rgb(THEME_LABEL_CHANNEL, THEME_LABEL_CHANNEL, THEME_LABEL_CHANNEL))
    textSize = THEME_LABEL_TEXT_SIZE_SP
    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    gravity = Gravity.CENTER
    includeFontPadding = false
    setPadding(dp(THEME_LABEL_HORIZONTAL_PADDING_DP), 0, dp(THEME_LABEL_HORIZONTAL_PADDING_DP), 0)
    UiFont.applyToTextView(this)
}

private fun bindSwitchRow(
    row: View,
    switch: SwitchCompat,
    key: String,
    preferences: SharedPreferences,
) {
    switch.isChecked = preferences.getBoolean(key, false)
    fun setPreferenceChecked(checked: Boolean) {
        switch.isChecked = checked
        if (preferences.getBoolean(key, false) == checked) return
        preferences.edit()
            .putBoolean(key, checked)
            .apply()
    }
    row.setOnClickListener {
        setPreferenceChecked(!preferences.getBoolean(key, false))
    }
    switch.setOnClickListener {
        setPreferenceChecked(switch.isChecked)
    }
}

private fun Fragment.bindFontRow(
    row: View,
    valueView: TextView,
    preferences: SharedPreferences,
) {
    valueView.text = UiFont.currentLabel(requireContext())
    row.setOnClickListener {
        val selected = UiFont.currentValue(requireContext())
        val items = UiFont.choices.map { choice ->
            SettingsChoiceItem(
                title = getString(choice.titleRes),
                detail = getString(choice.detailRes),
                checked = choice.value == selected,
            ) {
                preferences.edit().putString(UiFont.PREF_KEY, choice.value).apply()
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
private const val THEME_LABEL_CHANNEL = 188
