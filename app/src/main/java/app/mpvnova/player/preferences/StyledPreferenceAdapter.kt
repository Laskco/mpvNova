package app.mpvnova.player.preferences

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.OutlinedButton
import app.mpvnova.player.OutlinedTextView
import app.mpvnova.player.R
import app.mpvnova.player.StableScrollbarMetrics
import app.mpvnova.player.StableScrollbarMetricsProvider
import app.mpvnova.player.TvScrollbars
import app.mpvnova.player.UiFont
import app.mpvnova.player.applyUiTextShadow

// PreferenceFragmentCompat's adapter hook needs the default adapter's preference-to-row
// mapping to preserve TV focus and styling. Keep the library-specific access in this hook.
@SuppressLint("RestrictedApi")
internal class StyledPreferenceAdapter(
    preferenceScreen: PreferenceScreen,
    private val firstRowUpKeyListener: View.OnKeyListener,
) : PreferenceGroupAdapter(preferenceScreen), StableScrollbarMetricsProvider {
    private var cachedFirstSelectable = RecyclerView.NO_POSITION
    private var firstSelectableDirty = true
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
        if (itemView.getTag(R.id.pref_row_bg_selectable) as? Boolean != isSelectable) {
            itemView.setTag(R.id.pref_row_bg_selectable, isSelectable)
            itemView.background = if (isSelectable) selectableRowBackground(itemView.context) else null
        }
        val isFirstSelectable = position == firstSelectablePosition()
        val nextUpId = if (isFirstSelectable) R.id.settings_back_focus_target else View.NO_ID
        if (itemView.nextFocusUpId != nextUpId) {
            itemView.nextFocusUpId = nextUpId
        }
        itemView.setOnKeyListener(if (isFirstSelectable) firstRowUpKeyListener else null)
    }

    private fun invalidateRowMetadata() {
        firstSelectableDirty = true
        scrollbarMetrics.invalidate()
    }

    private fun selectableRowBackground(context: Context): Drawable? {
        val state = selectableRowBgState
        if (state != null) return state.newDrawable(context.resources, context.theme)
        val loaded = AppCompatResources.getDrawable(context, R.drawable.bg_list_row)
        selectableRowBgState = loaded?.constantState
        return loaded
    }

    private fun firstSelectablePosition(): Int {
        if (firstSelectableDirty) {
            cachedFirstSelectable = (0 until itemCount).firstOrNull {
                getItem(it)?.isSelectable == true
            } ?: RecyclerView.NO_POSITION
            firstSelectableDirty = false
        }
        return cachedFirstSelectable
    }
}

internal fun PreferenceFragmentCompat.createStyledPreferenceAdapter(
    preferenceScreen: PreferenceScreen,
): RecyclerView.Adapter<*> {
    val firstRowUpKeyListener = View.OnKeyListener { _, keyCode, event ->
        if (keyCode != KeyEvent.KEYCODE_DPAD_UP || event.action != KeyEvent.ACTION_DOWN) {
            return@OnKeyListener false
        }
        val layoutManager = listView.layoutManager as? LinearLayoutManager
        if (layoutManager?.findFirstCompletelyVisibleItemPosition() != 0) {
            layoutManager?.scrollToPositionWithOffset(0, 0)
            return@OnKeyListener true
        }
        requireActivity()
            .findViewById<View>(R.id.settings_back_focus_target)
            ?.requestFocus() == true
    }
    return StyledPreferenceAdapter(preferenceScreen, firstRowUpKeyListener)
}

internal fun PreferenceFragmentCompat.configureStyledPreferenceListView() {
    val horizontalPadding = dp(LIST_HORIZONTAL_PADDING_DP)
    listView.apply {
        itemAnimator = null
        setHasFixedSize(true)
        setItemViewCacheSize(SETTINGS_LIST_VIEW_CACHE_SIZE)
        clipToPadding = true
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(
            horizontalPadding,
            dp(LIST_TOP_PADDING_DP),
            horizontalPadding,
            dp(LIST_BOTTOM_PADDING_DP),
        )
        if (itemDecorationCount == 0) {
            addItemDecoration(PreferenceActivity.VerticalSpaceDecoration(dp(LIST_VERTICAL_SPACE_DP)))
        }
        isVerticalScrollBarEnabled = false
        val scrollbarThumb = requireActivity().findViewById<View>(R.id.settingsScrollbarThumb)
        if (scrollbarThumb != null) {
            TvScrollbars.bind(this, scrollbarThumb)
        }
    }
    ViewCompat.setOnApplyWindowInsetsListener(listView) { recycler, insets ->
        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        recycler.updatePadding(
            left = horizontalPadding + systemBars.left,
            top = dp(LIST_TOP_PADDING_DP),
            right = horizontalPadding + systemBars.right,
            bottom = dp(LIST_BOTTOM_PADDING_DP) + systemBars.bottom,
        )
        insets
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
    showSettingsChoiceDialog(preference.title ?: "", items)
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

private fun View.applyPreferenceTextTreatment() {
    when (this) {
        is OutlinedTextView, is OutlinedButton -> Unit
        is TextView -> {
            applyUiTextShadow()
            UiFont.applyToTextView(this)
        }
        is ViewGroup -> for (index in 0 until childCount) {
            getChildAt(index).applyPreferenceTextTreatment()
        }
    }
}

private fun PreferenceFragmentCompat.dp(value: Int): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    value.toFloat(),
    resources.displayMetrics,
).toInt()

// Visual margin inside the listView. The right offset that separates the
// scrollbar from the bg_surface_host's rounded inner edge comes from the
// fragment host FrameLayout's layout_marginEnd in activity_settings.xml,
// not from padding here — paddingRight on a RecyclerView with
// SCROLLBARS_INSIDE_INSET style positions the scrollbar within the same
// view, but doesn't shrink the view itself. The marginEnd approach does
// shrink the view, which physically moves the scrollbar inward.
private const val LIST_HORIZONTAL_PADDING_DP = 6
private const val LIST_TOP_PADDING_DP = 2
private const val LIST_BOTTOM_PADDING_DP = 6
private const val LIST_VERTICAL_SPACE_DP = 2
private const val SETTINGS_LIST_VIEW_CACHE_SIZE = 10
