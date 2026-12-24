package app.mpvnova.player.preferences

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.OutlinedButton
import app.mpvnova.player.OutlinedTextView
import app.mpvnova.player.R
import app.mpvnova.player.StableScrollbarMetrics
import app.mpvnova.player.StableScrollbarMetricsProvider
import app.mpvnova.player.TvScrollbars
import app.mpvnova.player.TvWeightedLinearLayoutManager
import app.mpvnova.player.UiFont

internal class VerticalSpaceDecoration(private val verticalSpace: Int) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        if (parent.getChildAdapterPosition(view) > 0) {
            outRect.top = verticalSpace
        }
    }
}

// PreferenceFragmentCompat's adapter hook needs the default adapter's preference-to-row
// mapping to preserve TV focus and styling. Keep the library-specific access in this hook.
@SuppressLint("RestrictedApi")
internal class StyledPreferenceAdapter(
    preferenceScreen: PreferenceScreen,
    private val firstRowKeyListener: View.OnKeyListener,
    private val middleRowKeyListener: View.OnKeyListener,
    private val lastRowKeyListener: View.OnKeyListener,
    private val singleRowKeyListener: View.OnKeyListener,
    private val canFocusBackTarget: () -> Boolean,
) : PreferenceGroupAdapter(preferenceScreen), StableScrollbarMetricsProvider {
    private var cachedFirstSelectable = RecyclerView.NO_POSITION
    private var cachedLastSelectable = RecyclerView.NO_POSITION
    private var selectableBoundsDirty = true
    private val scrollbarMetrics = PreferenceScrollbarMetricsTracker()
    private var selectableRowBgState: Drawable.ConstantState? = null

    init {
        registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = invalidateRowMetadata()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = invalidateRowMetadata()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = invalidateRowMetadata()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = invalidateRowMetadata()
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) =
                invalidateRowMetadata()
        })
    }

    override fun stableScrollbarMetrics(recyclerView: RecyclerView): StableScrollbarMetrics? =
        scrollbarMetrics.compute(recyclerView, itemCount, ::getItem)

    fun positionForKey(key: String): Int = getPreferenceAdapterPosition(key)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PreferenceViewHolder {
        return super.onCreateViewHolder(parent, viewType).apply {
            itemView.stateListAnimator = null
            itemView.applyPreferenceTextTreatment()
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        val itemView = holder.itemView
        val preference = getItem(position)
        val isSelectable = preference?.isSelectable == true
        if (isSelectable) {
            val cachedBg = itemView.getTag(R.id.pref_row_bg_selectable) as? Drawable
            val rowBg = cachedBg ?: selectableRowBackground(itemView.context).also { created ->
                itemView.setTag(R.id.pref_row_bg_selectable, created)
                applySelectableRowMetrics(itemView)
            }
            // PreferenceGroupAdapter.onBindViewHolder resets itemView.background to holder.mBackground
            // on every recycle/rebind; always re-verify the per-holder card drawable.
            if (itemView.background !== rowBg) {
                itemView.background = rowBg
            }
        } else {
            if (itemView.background != null) {
                itemView.background = null
            }
            itemView.setOnKeyListener(null)
            return
        }

        ensureSelectableBounds()
        val isFirst = position == cachedFirstSelectable
        val isLast = position == cachedLastSelectable
        val nextUpId = if (isFirst && canFocusBackTarget()) {
            R.id.settings_back_focus_target
        } else {
            View.NO_ID
        }
        if (itemView.nextFocusUpId != nextUpId) {
            itemView.nextFocusUpId = nextUpId
        }
        itemView.setOnKeyListener(
            when {
                isFirst && isLast -> singleRowKeyListener
                isFirst -> firstRowKeyListener
                isLast -> lastRowKeyListener
                else -> middleRowKeyListener
            },
        )
    }

    private fun invalidateRowMetadata() {
        selectableBoundsDirty = true
        scrollbarMetrics.invalidate()
    }

    private fun selectableRowBackground(context: Context): Drawable? {
        val state = selectableRowBgState
        if (state != null) return state.newDrawable(context.resources, context.theme)
        val loaded = AppCompatResources.getDrawable(context, R.drawable.bg_list_row)
        selectableRowBgState = loaded?.constantState
        return loaded?.constantState?.newDrawable(context.resources, context.theme) ?: loaded
    }

    private fun applySelectableRowMetrics(itemView: View) {
        val density = itemView.resources.displayMetrics.density
        val hPad = (PREF_ROW_H_PAD_DP * density).toInt()
        val vPad = (PREF_ROW_V_PAD_DP * density).toInt()
        itemView.minimumHeight = (PREF_ROW_MIN_HEIGHT_DP * density).toInt()
        itemView.setPadding(hPad, 0, hPad, 0)
        itemView.findViewById<TextView>(android.R.id.title)?.let { title ->
            (title.parent as? View)?.let { textContainer ->
                textContainer.setPadding(textContainer.paddingLeft, vPad, textContainer.paddingRight, vPad)
            }
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, PREF_TITLE_TEXT_SP)
            title.setTypeface(title.typeface, Typeface.BOLD)
            UiFont.applyToTextView(title)
        }
        itemView.findViewById<TextView>(android.R.id.summary)?.let { summary ->
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, PREF_SUMMARY_TEXT_SP)
            UiFont.applyToTextView(summary)
        }
    }

    private fun ensureSelectableBounds() {
        if (!selectableBoundsDirty) return
        cachedFirstSelectable = (0 until itemCount).firstOrNull {
            val pref = getItem(it)
            pref?.isSelectable == true && pref.isEnabled
        } ?: RecyclerView.NO_POSITION
        cachedLastSelectable = (itemCount - 1 downTo 0).firstOrNull {
            val pref = getItem(it)
            pref?.isSelectable == true && pref.isEnabled
        } ?: RecyclerView.NO_POSITION
        selectableBoundsDirty = false
    }
}

internal fun PreferenceFragmentCompat.createStyledPreferenceAdapter(
    preferenceScreen: PreferenceScreen,
): RecyclerView.Adapter<*> {
    val canFocusBackTarget: () -> Boolean = {
        val navigator = activity as? SettingsHostNavigator
        navigator == null || navigator.hasSettingsBackTarget
    }
    val handleLeftToRail: () -> Boolean = {
        (activity as? SettingsHostNavigator)?.returnFocusToRail()
        true
    }
    val handleUpFromFirst: () -> Boolean = { handleUpFromFirstRow(canFocusBackTarget) }
    val middleRowKeyListener = View.OnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> handleLeftToRail()
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            else -> false
        }
    }
    val firstRowKeyListener = View.OnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> handleLeftToRail()
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            KeyEvent.KEYCODE_DPAD_UP -> handleUpFromFirst()
            else -> false
        }
    }
    val lastRowKeyListener = View.OnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> handleLeftToRail()
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> true
            else -> false
        }
    }
    val singleRowKeyListener = View.OnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> handleLeftToRail()
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            -> true
            KeyEvent.KEYCODE_DPAD_UP -> handleUpFromFirst()
            else -> false
        }
    }
    return StyledPreferenceAdapter(
        preferenceScreen = preferenceScreen,
        firstRowKeyListener = firstRowKeyListener,
        middleRowKeyListener = middleRowKeyListener,
        lastRowKeyListener = lastRowKeyListener,
        singleRowKeyListener = singleRowKeyListener,
        canFocusBackTarget = canFocusBackTarget,
    )
}

private fun PreferenceFragmentCompat.handleUpFromFirstRow(
    canFocusBackTarget: () -> Boolean,
): Boolean {
    val layoutManager = listView.layoutManager as? LinearLayoutManager
    val atTop = layoutManager?.findFirstCompletelyVisibleItemPosition() == 0 &&
        !listView.canScrollVertically(-1)
    if (!atTop) {
        val weighted = layoutManager as? TvWeightedLinearLayoutManager
        if (weighted != null) {
            weighted.smoothScrollToTop()
        } else {
            listView.smoothScrollToPosition(0)
        }
        return true
    }
    if (!canFocusBackTarget()) return true
    return requireActivity()
        .findViewById<View>(R.id.settings_back_focus_target)
        ?.takeIf { it.isVisible && it.isFocusable }
        ?.requestFocus() == true
}

internal fun PreferenceFragmentCompat.configureStyledPreferenceListView() {
    val horizontalPadding = dp(LIST_HORIZONTAL_PADDING_DP)
    listView.apply {
        itemAnimator = null
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        setHasFixedSize(true)
        setItemViewCacheSize(SETTINGS_LIST_VIEW_CACHE_SIZE)
        (layoutManager as? LinearLayoutManager)?.initialPrefetchItemCount = SETTINGS_PREFETCH_COUNT
        clipToPadding = true
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(
            horizontalPadding,
            dp(LIST_TOP_PADDING_DP),
            horizontalPadding,
            dp(LIST_BOTTOM_PADDING_DP),
        )
        if (itemDecorationCount == 0) {
            addItemDecoration(VerticalSpaceDecoration(dp(LIST_VERTICAL_SPACE_DP)))
        }
        isVerticalScrollBarEnabled = false
        val scrollbarThumb = requireActivity().findViewById<View>(R.id.settingsScrollbarThumb)
        if (scrollbarThumb != null) {
            scrollbarThumb.animate().cancel()
            scrollbarThumb.alpha = 0f
            scrollbarThumb.translationY = 0f
            scrollbarThumb.scaleY = 1f
            scrollbarThumb.visibility = View.INVISIBLE
            TvScrollbars.bind(this, scrollbarThumb)
        }
    }
}

internal fun PreferenceFragmentCompat.showStyledListPreferenceDialog(preference: ListPreference) {
    val entries = preference.entries ?: return
    val values = preference.entryValues ?: return
    val items = entries.indices.map { index ->
        val value = values[index].toString()
        SettingsChoiceItem(
            title = entries[index],
            checked = preference.value == value,
        ) {
            if (preference.callChangeListener(value)) {
                preference.value = value
            }
        }
    }
    showSettingsChoiceDialog(
        title = preference.dialogTitle ?: preference.title ?: "",
        items = items,
        message = preference.dialogMessage,
    )
}

internal fun PreferenceFragmentCompat.showStyledEditTextPreferenceDialog(preference: EditTextPreference) {
    showSettingsInputDialog(
        title = preference.dialogTitle ?: preference.title ?: "",
        message = preference.dialogMessage,
        initialValue = preference.text.orEmpty(),
    ) { value ->
        if (preference.callChangeListener(value)) {
            preference.text = value
        }
    }
}

internal fun PreferenceFragmentCompat.showStyledMultiSelectListPreferenceDialog(
    preference: MultiSelectListPreference,
) {
    val entries = preference.entries ?: return
    val values = preference.entryValues ?: return
    showSettingsMultiChoiceDialog(
        title = preference.dialogTitle ?: preference.title ?: "",
        entries = entries,
        entryValues = values,
        initialValues = preference.values,
        message = preference.dialogMessage,
    ) { selected ->
        if (preference.callChangeListener(selected)) {
            preference.values = selected
        }
    }
}

private fun View.applyPreferenceTextTreatment() {
    UiFont.applyToViewTree(this)
    AppearanceTheme.applyTextPaletteToViewTree(this)
}

private fun PreferenceFragmentCompat.dp(value: Int): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    value.toFloat(),
    resources.displayMetrics,
).toInt()

// Visual inset padding inside the preference listView; the right scrollbar track
// is positioned inside the shell panel container in activity_main.xml.
private const val LIST_HORIZONTAL_PADDING_DP = 6
private const val LIST_TOP_PADDING_DP = 10
private const val LIST_BOTTOM_PADDING_DP = 14
private const val LIST_VERTICAL_SPACE_DP = 8
private const val PREF_ROW_H_PAD_DP = 16
private const val PREF_ROW_V_PAD_DP = 11
private const val PREF_ROW_MIN_HEIGHT_DP = 56
private const val PREF_TITLE_TEXT_SP = 14.5f
private const val PREF_SUMMARY_TEXT_SP = 12f
private const val SETTINGS_LIST_VIEW_CACHE_SIZE = 24
private const val SETTINGS_PREFETCH_COUNT = 12
