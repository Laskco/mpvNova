package app.mpvnova.player

import android.content.Context
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneStorageBinding

private const val FULL_H_PAD_DP = 24
private const val STORAGE_CHIP_HEIGHT_DP = 44
private const val STORAGE_CHIP_GAP_DP = 6
private const val STORAGE_CHIP_TEXT_SIZE_SP = 12f
private const val COMPACT_H_PAD_DP = 12
private const val COMPACT_V_PAD_DP = 12
private const val FULL_V_PAD_DP = 18
private const val BROWSER_BOTTOM_PAD_DP = 8

internal enum class StorageRailReturnTarget { LIST, TOOLBAR, PLACES }

@Suppress("LongParameterList")
internal fun wireStoragePickerRecycler(
    root: View,
    thumb: View?,
    onNotifyFocused: () -> Unit,
    onReturnToRail: () -> Unit,
    onRightToToolbar: (Int) -> Boolean,
    onFocusFirstChip: () -> Boolean,
    onItemsChanged: () -> Unit,
) {
    val recycler = root.findViewById<RecyclerView>(android.R.id.list) ?: return
    if (recycler.getTag(R.id.shell_recycler_wired) == true) return
    recycler.setTag(R.id.shell_recycler_wired, true)
    recycler.isVerticalScrollBarEnabled = false
    recycler.setPadding(0, recycler.paddingTop, 0, recycler.paddingBottom)
    (recycler.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
        if (lp.marginEnd != 0 || lp.marginStart != 0) {
            lp.marginStart = 0
            lp.marginEnd = 0
            recycler.layoutParams = lp
        }
    }
    if (thumb != null) TvScrollbars.bind(recycler, thumb)
    val wireRow: (View) -> Unit = { view ->
        if (view.getTag(R.id.shell_row_wired) != true) {
            view.setTag(R.id.shell_row_wired, true)
            view.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onNotifyFocused() }
            view.setOnKeyListener { child, keyCode, event ->
                handleStoragePickerRowKey(
                    recycler = recycler,
                    row = child,
                    keyCode = keyCode,
                    event = event,
                    onReturnToRail = onReturnToRail,
                    onRightToToolbar = onRightToToolbar,
                    onFocusFirstChip = onFocusFirstChip,
                )
            }
        }
    }
    for (i in 0 until recycler.childCount) wireRow(recycler.getChildAt(i))
    recycler.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) = wireRow(view)
        override fun onChildViewDetachedFromWindow(view: View) = Unit
    })
    recycler.adapter?.let { adapter ->
        val observer = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = onItemsChanged()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = onItemsChanged()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = onItemsChanged()
        }
        adapter.registerAdapterDataObserver(observer)
        recycler.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                try {
                    adapter.unregisterAdapterDataObserver(observer)
                } catch (_: IllegalStateException) {
                    // Observer already unregistered.
                }
            }
        })
    }
    recycler.post { onItemsChanged() }
}

@Suppress("LongParameterList")
internal fun handleStoragePickerRowKey(
    recycler: RecyclerView,
    row: View,
    keyCode: Int,
    event: KeyEvent,
    onReturnToRail: () -> Unit,
    onRightToToolbar: (Int) -> Boolean,
    onFocusFirstChip: () -> Boolean,
): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN) return false
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            onReturnToRail()
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            val pos = recycler.getChildAdapterPosition(row)
            onRightToToolbar(if (pos >= 0) pos else 0)
        }
        KeyEvent.KEYCODE_DPAD_UP -> {
            val pos = recycler.getChildAdapterPosition(row)
            if (pos == 0) onFocusFirstChip() else false
        }
        KeyEvent.KEYCODE_DPAD_DOWN -> {
            val pos = recycler.getChildAdapterPosition(row)
            val count = recycler.adapter?.itemCount ?: 0
            pos != RecyclerView.NO_POSITION && count > 0 && pos >= count - 1
        }
        else -> false
    }
}

@Suppress("LongParameterList")
internal fun populateStorageQuickPlaceChips(
    context: Context,
    container: LinearLayout,
    combined: List<StoragePlace>,
    onSelect: (StoragePlace) -> Unit,
    onUnpin: (StoragePlace) -> Unit,
    onFocused: (Int) -> Unit,
    onStripKey: (Int, KeyEvent, Boolean, Boolean) -> Boolean,
) {
    val desiredKeys = combined.map { "${it.id}\u0000${it.label}" }
    if (container.tag == desiredKeys && container.childCount == combined.size) return
    container.tag = desiredKeys
    container.removeAllViews()
    val marginEnd = STORAGE_CHIP_GAP_DP.dpToPx(context)
    val chipHeight = STORAGE_CHIP_HEIGHT_DP.dpToPx(context)
    combined.forEachIndexed { index, place ->
        val canUnpin = place.id.startsWith("pin:") || place.isShortcut
        val chip = ShellChipButton(context).apply {
            text = place.label
            isFocusable = true
            isClickable = true
            minHeight = chipHeight
            minimumHeight = chipHeight
            textSize = STORAGE_CHIP_TEXT_SIZE_SP
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.colorFromRes(R.color.tv_text))
            setBackgroundResource(R.drawable.bg_shell_chip)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                chipHeight,
            ).apply {
                if (index < combined.lastIndex) this.marginEnd = marginEnd
            }
            tag = place.id
            setOnClickListener { onSelect(place) }
            if (canUnpin) {
                setOnLongClickListener {
                    onUnpin(place)
                    true
                }
            }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocused(index) }
            setOnKeyListener { _, keyCode, event ->
                onStripKey(keyCode, event, index == 0, index == combined.lastIndex)
            }
        }
        container.addView(chip)
    }
    applyShellTextTreatment(container)
}

internal fun firstVisiblePlaceChip(binding: ShellPaneStorageBinding): View? {
    val row = binding.shellStoragePlacesRow
    return (0 until row.childCount)
        .map { row.getChildAt(it) }
        .firstOrNull { it.isVisible && it.isFocusable }
}

internal fun lastVisiblePlaceChip(binding: ShellPaneStorageBinding): View? {
    val row = binding.shellStoragePlacesRow
    return (row.childCount - 1 downTo 0)
        .map { row.getChildAt(it) }
        .firstOrNull { it.isVisible && it.isFocusable }
}

internal fun storageToolbarButtons(binding: ShellPaneStorageBinding): List<View> = listOf(
    binding.shellStorageSearchBtn,
    binding.shellStorageUpBtn,
    binding.shellStorageTopBtn,
    binding.shellStorageBottomBtn,
    binding.shellStorageSortBtn,
    binding.shellStorageFilterBtn,
    binding.shellStorageRefreshBtn,
)

internal fun firstVisibleStorageToolbarButton(binding: ShellPaneStorageBinding): View =
    storageToolbarButtons(binding).firstOrNull { it.isVisible } ?: binding.shellStorageSortBtn

internal fun bindStorageToolbarNavigation(
    binding: ShellPaneStorageBinding,
    onLeftFromToolbar: () -> Boolean,
    onDownFromToolbar: () -> Boolean,
    onFocused: () -> Unit,
    onFocusChanged: () -> Unit,
) {
    val buttons = storageToolbarButtons(binding)
    buttons.forEach { btn ->
        if (btn.contentDescription != null) TooltipCompat.setTooltipText(btn, btn.contentDescription)
        btn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val visibleButtons = buttons.filter { it.isVisible }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (btn === visibleButtons.firstOrNull()) {
                    onLeftFromToolbar()
                } else {
                    false
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (btn === visibleButtons.lastOrNull() && visibleButtons.size > 1) {
                    visibleButtons.first().requestFocus()
                    true
                } else {
                    false
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> onDownFromToolbar()
                else -> false
            }
        }
        btn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) onFocused()
            onFocusChanged()
        }
    }
}

internal fun applyStorageStatusText(
    binding: ShellPaneStorageBinding,
    context: Context,
    itemCountLabel: String,
) {
    val focusedLabel = binding.shellStorageControlsContainer.findFocus()?.contentDescription?.toString()
    val statusView = binding.shellStorageStatusText
    val (text, isHint) = when {
        !focusedLabel.isNullOrBlank() -> focusedLabel to true
        itemCountLabel.isNotBlank() -> itemCountLabel to false
        else -> "" to false
    }
    statusView.isVisible = text.isNotEmpty()
    if (text.isNotEmpty()) {
        statusView.text = text
        val color = if (isHint) {
            resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
        } else {
            context.colorFromRes(R.color.tv_text_mute)
        }
        statusView.setTextColor(color)
    }
}

internal fun applyStorageControlChipLabels(
    binding: ShellPaneStorageBinding,
    context: Context,
    sortMode: StorageSortMode,
    filterMode: StorageFilterMode,
    searchQuery: String,
    searchBarOpen: Boolean,
) {
    val (value, label) = when (sortMode) {
        StorageSortMode.NAME_ASC -> R.string.network_sort_by_name to R.string.shell_sort_name
        StorageSortMode.DATE_DESC -> R.string.network_sort_by_date to R.string.shell_sort_date
        StorageSortMode.SIZE_DESC -> R.string.network_sort_by_size to R.string.shell_sort_size
    }
    binding.shellStorageSortBtn.setText(value)
    binding.shellStorageSortBtn.contentDescription = context.getString(label)
    binding.shellStorageFilterBtn.setText(filterMode.labelRes())
    binding.shellStorageFilterBtn.contentDescription =
        context.getString(R.string.network_filter_label, context.getString(filterMode.labelRes()))
    binding.shellStorageFilterBtn.isActivated = filterMode != StorageFilterMode.ALL
    binding.shellStorageSearchBtn.contentDescription = if (searchQuery.isNotEmpty()) {
        context.getString(R.string.shell_search_chip_active, searchQuery)
    } else {
        context.getString(R.string.shell_search_chip)
    }
    binding.shellStorageSearchBtn.isActivated = searchBarOpen || searchQuery.isNotEmpty()
    listOf(binding.shellStorageSortBtn, binding.shellStorageFilterBtn, binding.shellStorageSearchBtn).forEach {
        TooltipCompat.setTooltipText(it, it.contentDescription)
    }
}

internal fun applyStorageActivePlaceChip(
    container: LinearLayout,
    context: Context,
    activePlaceId: String?,
) {
    val activeColor = resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
    val dimColor = resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
    for (i in 0 until container.childCount) {
        val chip = container.getChildAt(i)
        val active = chip.tag == activePlaceId
        chip.isActivated = active
        (chip as? TextView)?.setTextColor(if (active) activeColor else dimColor)
    }
}

internal fun applyStorageCompactLayout(
    binding: ShellPaneStorageBinding,
    context: Context,
    compact: Boolean,
) {
    val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(context)
    val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_V_PAD_DP).dpToPx(context)
    val botPad = BROWSER_BOTTOM_PAD_DP.dpToPx(context)
    binding.shellStorageRoot.setPadding(hPad, topPad, hPad, botPad)
}

internal fun focusFirstRecyclerRow(recycler: RecyclerView): Boolean {
    val itemCount = recycler.adapter?.itemCount ?: 0
    if (itemCount == 0) return false
    val preferredPos = if (itemCount > 1) 1 else 0
    val preferred = recycler.findViewHolderForAdapterPosition(preferredPos)?.itemView
    if (preferred != null && preferred.isFocusable && preferred.isVisible && preferred.requestFocus()) {
        return true
    }
    val existing = (0 until recycler.childCount)
        .asSequence()
        .map { recycler.getChildAt(it) }
        .firstOrNull { it.isFocusable && it.isVisible }
    if (existing != null && existing.requestFocus()) return true
    if (recycler.childCount == 0) {
        recycler.post {
            val target = recycler.findViewHolderForAdapterPosition(preferredPos)?.itemView
                ?: recycler.findViewHolderForAdapterPosition(0)?.itemView
            target?.requestFocus()
        }
        return true
    }
    return false
}
