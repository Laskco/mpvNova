package app.mpvnova.player

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.core.view.marginTop
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneSettingsOverviewBinding

internal class ShellPaneSettingsOverviewFragment :
    Fragment(R.layout.shell_pane_settings_overview),
    ShellFocusablePane {
    private var _binding: ShellPaneSettingsOverviewBinding? = null
    private val binding: ShellPaneSettingsOverviewBinding
        get() = checkNotNull(_binding)

    private var spanCount = LANDSCAPE_COLUMNS
    private lateinit var gridLayoutManager: GridLayoutManager
    private var initialFocusIndex = 0
    private var returnAnchor: Pair<Int, Int>? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneSettingsOverviewBinding.bind(view)
        initialFocusIndex = arguments
            ?.getInt(ARG_FOCUS_CATEGORY_INDEX, 0)
            ?.coerceIn(0, ShellSettingsCatalog.entries.lastIndex)
            ?: 0
        val isCompact = (activity as? MainActivity)?.isCompactLayout() == true
        spanCount = if (isCompact) COMPACT_COLUMNS else LANDSCAPE_COLUMNS
        gridLayoutManager = GridLayoutManager(requireContext(), spanCount)
        binding.shellSettingsOverviewGrid.layoutManager = gridLayoutManager
        binding.shellSettingsOverviewGrid.setHasFixedSize(true)
        binding.shellSettingsOverviewGrid.itemAnimator = null
        val iconTintList = ColorStateList.valueOf(
            resolveAttrOrColor(requireContext(), R.attr.mpvAccentHot, R.color.tv_purple_hot),
        )
        binding.shellSettingsOverviewGrid.adapter = OverviewAdapter(
            iconTintList = iconTintList,
            onCardClicked = { category, card ->
                val offset = card.top - card.marginTop - binding.shellSettingsOverviewGrid.paddingTop
                returnAnchor = category.index to offset
                (activity as? MainActivity)?.openSettingsCategory(category)
            },
            spanCountProvider = { spanCount },
            onReturnToRail = { (activity as? MainActivity)?.returnFocusToRail() },
            onCardFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
        )
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellSettingsOverviewGrid, thumb)
        }
        applyCompactPadding(isCompact)
    }

    override fun onDestroyView() {
        returnAnchor = null
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    fun setTargetCategory(category: SettingsCategory?) {
        if (category == null) {
            initialFocusIndex = 0
            returnAnchor = null
            _binding?.shellSettingsOverviewGrid?.let { grid ->
                grid.stopScroll()
                if (::gridLayoutManager.isInitialized) {
                    gridLayoutManager.scrollToPositionWithOffset(0, 0)
                }
            }
        } else {
            initialFocusIndex = category.index.coerceIn(0, ShellSettingsCatalog.entries.lastIndex)
        }
    }

    override fun focusFirstPaneTarget(): Boolean {
        val grid = _binding?.shellSettingsOverviewGrid ?: return false
        val targetPos = initialFocusIndex.coerceIn(0, ShellSettingsCatalog.entries.lastIndex)
        val offset = returnAnchor?.takeIf { it.first == targetPos }?.second
        returnAnchor = null
        initialFocusIndex = 0
        if (offset != null) {
            // Showing the pane can start a scroll toward the first card before focus returns.
            grid.stopScroll()
            gridLayoutManager.scrollToPositionWithOffset(targetPos, offset)
        } else {
            val existing = grid.findViewHolderForAdapterPosition(targetPos)?.itemView
            if (existing != null && existing.requestFocus()) return true
            grid.scrollToPosition(targetPos)
        }
        grid.doOnPreDraw {
            val holder = _binding?.shellSettingsOverviewGrid?.findViewHolderForAdapterPosition(targetPos)
            if (holder?.itemView?.requestFocus() != true) {
                _binding?.shellSettingsOverviewGrid?.post {
                    _binding?.shellSettingsOverviewGrid
                        ?.findViewHolderForAdapterPosition(targetPos)
                        ?.itemView
                        ?.requestFocus()
                }
            }
        }
        return true
    }

    override fun onCompactModeChanged(compact: Boolean) {
        val nextSpan = if (compact) COMPACT_COLUMNS else LANDSCAPE_COLUMNS
        if (nextSpan != spanCount && ::gridLayoutManager.isInitialized) {
            returnAnchor = null
            spanCount = nextSpan
            gridLayoutManager.spanCount = nextSpan
        }
        applyCompactPadding(compact)
    }

    private fun applyCompactPadding(compact: Boolean) {
        val b = _binding ?: return
        val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(requireContext())
        val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(requireContext())
        val botPad = (if (compact) COMPACT_V_PAD_DP else FULL_BOT_PAD_DP).dpToPx(requireContext())
        b.shellSettingsOverviewRoot.setPadding(hPad, topPad, hPad, botPad)
    }

    private class OverviewAdapter(
        private val iconTintList: ColorStateList,
        private val onCardClicked: (SettingsCategory, View) -> Unit,
        private val spanCountProvider: () -> Int,
        private val onReturnToRail: () -> Unit,
        private val onCardFocused: () -> Unit,
    ) : RecyclerView.Adapter<OverviewAdapter.ViewHolder>() {
        private val entries = ShellSettingsCatalog.entries

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = entries[position].category.index.toLong()

        override fun getItemCount(): Int = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.shell_item_overview_card, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(entries[position], position)
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val icon: ImageView = view.findViewById(R.id.shellOverviewCardIcon)
            private val title: TextView = view.findViewById(R.id.shellOverviewCardTitle)
            private val summary: TextView = view.findViewById(R.id.shellOverviewCardSummary)

            init {
                icon.imageTintList = iconTintList
            }

            fun bind(descriptor: SettingsCategoryDescriptor, position: Int) {
                icon.setImageResource(descriptor.iconRes)
                title.setText(descriptor.titleRes)
                summary.setText(descriptor.summaryRes)
                itemView.setOnClickListener { onCardClicked(descriptor.category, it) }
                itemView.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onCardFocused() }
                itemView.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    val cols = spanCountProvider().coerceAtLeast(1)
                    val col = position % cols
                    val isFirstRow = position < cols
                    val isLastRow = position + cols >= entries.size
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (cols == 1 || col == 0) {
                            onReturnToRail()
                            true
                        } else {
                            false
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> col == cols - 1 || position == entries.lastIndex
                        KeyEvent.KEYCODE_DPAD_UP -> isFirstRow && cols > 1
                        KeyEvent.KEYCODE_DPAD_DOWN -> isLastRow
                        else -> false
                    }
                }
            }
        }
    }

    companion object {
        private const val ARG_FOCUS_CATEGORY_INDEX = "focus_category_index"
        private const val LANDSCAPE_COLUMNS = 2
        private const val COMPACT_COLUMNS = 1
        private const val FULL_H_PAD_DP = 24
        private const val FULL_TOP_PAD_DP = 22
        private const val FULL_BOT_PAD_DP = 18
        private const val COMPACT_H_PAD_DP = 16
        private const val COMPACT_V_PAD_DP = 16

        fun newInstance(focusCategory: SettingsCategory?): ShellPaneSettingsOverviewFragment =
            ShellPaneSettingsOverviewFragment().apply {
                if (focusCategory != null) {
                    arguments = Bundle().apply {
                        putInt(ARG_FOCUS_CATEGORY_INDEX, focusCategory.index)
                    }
                }
            }
    }
}
