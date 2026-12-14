package app.mpvnova.player

import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import app.mpvnova.player.databinding.ShellPaneOpenUrlBinding
import app.mpvnova.player.preferences.showSettingsInputDialog

internal class ShellPaneOpenUrlFragment :
    Fragment(R.layout.shell_pane_open_url),
    ShellFocusablePane {
    private var _binding: ShellPaneOpenUrlBinding? = null
    private val binding: ShellPaneOpenUrlBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: OpenUrlAdapter
    private var recentUrls: List<RecentHistoryItem> = emptyList()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneOpenUrlBinding.bind(view)
        adapter = OpenUrlAdapter(
            onOpenInput = ::showUrlDialog,
            onReplay = ::replayUrl,
            onRemove = ::removeUrl,
            onLeftFromRow = { (activity as? MainActivity)?.returnFocusToRail() },
            onRowFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
        )
        binding.shellOpenUrlList.setHasFixedSize(true)
        (binding.shellOpenUrlList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.shellOpenUrlList.adapter = adapter
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellOpenUrlList, thumb)
        }
        applyCompactPadding((activity as? MainActivity)?.isCompactLayout() == true)
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) reloadRecentUrls()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            reloadRecentUrls()
        }
    }

    override fun onDestroyView() {
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    override fun focusFirstPaneTarget(): Boolean {
        val b = _binding ?: return false
        b.shellOpenUrlBody.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val recycler = b.shellOpenUrlList
        val first = (0 until recycler.childCount)
            .asSequence()
            .map { recycler.getChildAt(it) }
            .firstOrNull { it.isVisible }
            ?.findViewById<View>(R.id.shellActionRowPrimary)
        if (first != null && first.requestFocus()) return true
        recycler.post {
            recycler.findViewHolderForAdapterPosition(0)
                ?.itemView
                ?.findViewById<View>(R.id.shellActionRowPrimary)
                ?.requestFocus()
        }
        return true
    }

    override fun onCompactModeChanged(compact: Boolean) {
        applyCompactPadding(compact)
    }

    private fun applyCompactPadding(compact: Boolean) {
        val b = _binding ?: return
        val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(requireContext())
        val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(requireContext())
        val botPad = (if (compact) COMPACT_V_PAD_DP else FULL_BOT_PAD_DP).dpToPx(requireContext())
        b.shellOpenUrlRoot.setPadding(hPad, topPad, hPad, botPad)
    }

    private fun reloadRecentUrls() {
        val context = context ?: return
        RecentHistoryStore.loadAllAsync(context, reconcileWatchLater = false) { loaded ->
            if (!isAdded || _binding == null) return@loadAllAsync
            recentUrls = loaded.filter { it.origin == RecentOrigin.OPEN_URL }
            adapter.submit(recentUrls)
        }
    }

    private fun showUrlDialog() {
        val host = activity as? MainActivity ?: return
        showSettingsInputDialog(
            title = getString(R.string.action_open_url),
            message = getString(R.string.shell_open_url_entry_subtitle),
            initialValue = "",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validate = { raw ->
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || !Utils.isValidOpenUrl(trimmed)) {
                    getString(R.string.uri_invalid_protocol)
                } else {
                    null
                }
            },
        ) { value ->
            ShellPlaybackLauncher.launchUrl(host, value.trim()) { intent ->
                host.launchPlayerIntent(intent)
            }
        }
    }

    private fun replayUrl(item: RecentHistoryItem) {
        val host = activity as? MainActivity ?: return
        ShellPlaybackLauncher.launchRecentItem(host, item) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    private fun removeUrl(item: RecentHistoryItem) {
        val context = context ?: return
        val removedPos = recentUrls.indexOfFirst { it.id == item.id }.let { if (it >= 0) it + 1 else 0 }
        RecentHistoryStore.removeAsync(context, item.id) { loaded ->
            if (!isAdded || _binding == null) return@removeAsync
            val hadPaneFocus = (activity as? MainActivity)?.isSettingsPaneFocused == true
            val currentIdx = recentUrls.indexOfFirst { it.id == item.id }
            val updated = loaded.filter { it.origin == RecentOrigin.OPEN_URL }
            val singleRemoved = currentIdx >= 0 && updated.size == recentUrls.size - 1
            if (hadPaneFocus) {
                binding.shellOpenUrlBody.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                binding.shellOpenUrlBody.requestFocus()
            }
            recentUrls = updated
            if (singleRemoved) {
                adapter.removeAt(currentIdx + 1, recentUrls)
            } else {
                adapter.submit(recentUrls)
            }
            val targetPos = removedPos.coerceIn(0, recentUrls.size)
            binding.shellOpenUrlList.post {
                val b = _binding ?: return@post
                b.shellOpenUrlBody.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                b.shellOpenUrlList
                    .findViewHolderForAdapterPosition(targetPos)
                    ?.itemView
                    ?.findViewById<View>(R.id.shellActionRowPrimary)
                    ?.requestFocus()
            }
        }
    }

    private class OpenUrlAdapter(
        private val onOpenInput: () -> Unit,
        private val onReplay: (RecentHistoryItem) -> Unit,
        private val onRemove: (RecentHistoryItem) -> Unit,
        private val onLeftFromRow: () -> Unit,
        private val onRowFocused: () -> Unit,
    ) : RecyclerView.Adapter<OpenUrlAdapter.ViewHolder>() {
        private var entries: List<RecentHistoryItem> = emptyList()

        init {
            setHasStableIds(true)
        }

        fun submit(items: List<RecentHistoryItem>) {
            if (entries == items) return
            entries = items
            notifyDataSetChanged()
        }

        fun removeAt(adapterPosition: Int, items: List<RecentHistoryItem>) {
            entries = items
            notifyItemRemoved(adapterPosition)
        }

        override fun getItemCount(): Int = entries.size + 1

        override fun getItemId(position: Int): Long =
            if (position == 0) 0L else entries[position - 1].id.hashCode().toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.shell_item_action_row, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position == 0) {
                holder.bindInputRow()
            } else {
                holder.bindUrlRow(entries[position - 1])
            }
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val primary: View = view.findViewById(R.id.shellActionRowPrimary)
            private val title: TextView = view.findViewById(R.id.shellActionRowTitle)
            private val subtitle: TextView = view.findViewById(R.id.shellActionRowSubtitle)
            private val badge: TextView = view.findViewById(R.id.shellActionRowBadge)
            private val removeBtn: ImageButton = view.findViewById(R.id.shellActionRowRemoveBtn)

            fun bindInputRow() {
                title.setText(R.string.shell_open_url_entry_title)
                subtitle.setText(R.string.shell_open_url_entry_subtitle)
                badge.setText(R.string.shell_open_url_badge_input)
                removeBtn.isVisible = false
                primary.setOnClickListener { onOpenInput() }
                primary.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onRowFocused() }
                primary.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            onLeftFromRow()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> true
                        KeyEvent.KEYCODE_DPAD_DOWN -> entries.isEmpty()
                        else -> false
                    }
                }
            }

            fun bindUrlRow(item: RecentHistoryItem) {
                title.text = item.launchTarget
                subtitle.text = item.sourceLabel
                badge.setText(R.string.shell_open_url_badge_recent)
                removeBtn.isVisible = true
                primary.setOnClickListener { onReplay(item) }
                primary.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onRowFocused() }
                primary.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            onLeftFromRow()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            removeBtn.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> bindingAdapterPosition == entries.size
                        else -> false
                    }
                }
                removeBtn.setOnClickListener { onRemove(item) }
                removeBtn.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onRowFocused() }
                removeBtn.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            primary.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> true
                        KeyEvent.KEYCODE_DPAD_DOWN -> bindingAdapterPosition == entries.size
                        else -> false
                    }
                }
            }
        }
    }

    private companion object {
        const val FULL_H_PAD_DP = 24
        const val FULL_TOP_PAD_DP = 22
        const val FULL_BOT_PAD_DP = 18
        const val COMPACT_H_PAD_DP = 16
        const val COMPACT_V_PAD_DP = 16
    }
}
