package app.mpvnova.player

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneOpenUrlBinding
import app.mpvnova.player.preferences.showSettingsInputDialog

private sealed interface OpenUrlRow {
    val stableId: Long

    data object InputRow : OpenUrlRow {
        override val stableId: Long = 0L
    }

    data object QrShareRow : OpenUrlRow {
        override val stableId: Long = 1L
    }

    data class SavedRow(val saved: SavedStreamUrl) : OpenUrlRow {
        override val stableId: Long = ("S:" + saved.url).hashCode().toLong()
    }

    data class RecentRow(val item: RecentHistoryItem) : OpenUrlRow {
        override val stableId: Long = ("R:" + item.id).hashCode().toLong()
    }
}

internal class ShellPaneOpenUrlFragment :
    Fragment(R.layout.shell_pane_open_url),
    ShellFocusablePane {
    private var _binding: ShellPaneOpenUrlBinding? = null
    private val binding: ShellPaneOpenUrlBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: OpenUrlAdapter
    private var savedUrls: List<SavedStreamUrl> = emptyList()
    private var recentUrls: List<RecentHistoryItem> = emptyList()
    private var reloadGeneration: Int = 0
    private var savedLoaded: Boolean = false
    private var recentLoaded: Boolean = false
    private var qrDialog: OpenUrlQrDialog? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneOpenUrlBinding.bind(view)
        adapter = OpenUrlAdapter(
            callbacks = OpenUrlCallbacks(
                onOpenInput = ::showUrlDialog,
                onOpenQrShare = ::showQrShareDialog,
                onPlaySaved = ::playSavedUrl,
                onRenameSaved = ::renameSavedUrl,
                onUnstarSaved = ::unstarSavedUrl,
                onReplayRecent = ::replayUrl,
                onStarRecent = ::starRecentUrl,
                onRemoveRecent = ::removeUrl,
                onLeftFromRow = { (activity as? MainActivity)?.returnFocusToRail() },
                onRowFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
            ),
        )
        binding.shellOpenUrlList.setHasFixedSize(true)
        binding.shellOpenUrlList.itemAnimator = null
        binding.shellOpenUrlList.adapter = adapter
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellOpenUrlList, thumb)
        }
        applyCompactPadding((activity as? MainActivity)?.isCompactLayout() == true)
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) reloadAllUrls()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            reloadAllUrls()
        }
    }

    override fun onStop() {
        qrDialog?.dismiss()
        qrDialog = null
        super.onStop()
    }

    override fun onDestroyView() {
        qrDialog?.dismiss()
        qrDialog = null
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

    private fun reloadAllUrls() {
        val ctx = context ?: return
        val gen = ++reloadGeneration
        SavedUrlStore.loadAllAsync(ctx) { saved ->
            if (!isAdded || _binding == null || gen != reloadGeneration) return@loadAllAsync
            savedUrls = saved
            savedLoaded = true
            if (recentLoaded) submitMergedRows()
        }
        RecentHistoryStore.loadAllAsync(ctx, reconcileWatchLater = false) { loaded ->
            if (!isAdded || _binding == null || gen != reloadGeneration) return@loadAllAsync
            recentUrls = loaded.filter { it.origin == RecentOrigin.OPEN_URL }
            recentLoaded = true
            if (savedLoaded) submitMergedRows()
        }
    }

    private fun submitMergedRows() {
        val savedSet = savedUrls.mapTo(HashSet(savedUrls.size)) { it.url }
        val rows = buildList {
            add(OpenUrlRow.InputRow)
            add(OpenUrlRow.QrShareRow)
            savedUrls.forEach { add(OpenUrlRow.SavedRow(it)) }
            recentUrls.filterNot { it.launchTarget.trim() in savedSet }
                .forEach { add(OpenUrlRow.RecentRow(it)) }
        }
        adapter.submit(rows)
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

    private fun showQrShareDialog() {
        val host = activity as? MainActivity ?: return
        qrDialog?.dismiss()
        val created = OpenUrlQrDialog(
            context = host,
            onSubmission = { submission -> handleLanUrlSubmission(host, submission) },
            onDismissed = { qrDialog = null },
        )
        qrDialog = created
        created.show()
    }

    private fun handleLanUrlSubmission(host: MainActivity, submission: LanUrlSubmission) {
        if (!isAdded) return
        when (submission.action) {
            LanUrlAction.PLAY -> {
                val label = submission.label.takeIf { it.isNotBlank() }
                ShellPlaybackLauncher.launchUrl(host, submission.url, sourceLabel = label) { intent ->
                    host.launchPlayerIntent(intent)
                }
            }
            LanUrlAction.SAVE -> {
                SavedUrlStore.saveAsync(host, submission.url, defaultLabel = submission.label) { updated ->
                    if (!isAdded || _binding == null) return@saveAsync
                    savedUrls = updated
                    submitMergedRows()
                    val display = submission.label.ifBlank { submission.url }
                    qrDialog?.updateStatus(getString(R.string.shell_open_url_qr_saved_status, display))
                    Toast.makeText(host, R.string.shell_open_url_saved_toast, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun playSavedUrl(saved: SavedStreamUrl) {
        val host = activity as? MainActivity ?: return
        ShellPlaybackLauncher.launchUrl(host, saved.url) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    private fun renameSavedUrl(saved: SavedStreamUrl) {
        val ctx = context ?: return
        showSettingsInputDialog(
            title = getString(R.string.shell_open_url_rename_title),
            message = getString(R.string.shell_open_url_rename_message),
            initialValue = saved.label,
            inputType = InputType.TYPE_CLASS_TEXT,
            validate = { null },
        ) { newLabel ->
            SavedUrlStore.renameAsync(ctx, saved.url, newLabel) { updated ->
                if (!isAdded || _binding == null) return@renameAsync
                savedUrls = updated
                submitMergedRows()
            }
        }
    }

    private fun unstarSavedUrl(saved: SavedStreamUrl, adapterPos: Int) {
        val ctx = context ?: return
        preserveFocusAroundListMutation(targetPos = adapterPos) {
            SavedUrlStore.removeAsync(ctx, saved.url) { updated ->
                if (!isAdded || _binding == null) return@removeAsync
                savedUrls = updated
                submitMergedRows()
                restoreFocusAt(adapterPos)
                Toast.makeText(ctx, R.string.shell_open_url_unsaved_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun starRecentUrl(item: RecentHistoryItem, adapterPos: Int) {
        val ctx = context ?: return
        preserveFocusAroundListMutation(targetPos = adapterPos) {
            SavedUrlStore.saveAsync(ctx, item.launchTarget) { updated ->
                if (!isAdded || _binding == null) return@saveAsync
                savedUrls = updated
                submitMergedRows()
                restoreFocusAt(FIRST_SAVED_ROW_POS)
                Toast.makeText(ctx, R.string.shell_open_url_saved_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun replayUrl(item: RecentHistoryItem) {
        val host = activity as? MainActivity ?: return
        ShellPlaybackLauncher.launchRecentItem(host, item) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    private fun removeUrl(item: RecentHistoryItem, adapterPos: Int) {
        val ctx = context ?: return
        preserveFocusAroundListMutation(targetPos = adapterPos) {
            RecentHistoryStore.removeAsync(ctx, item.id) { loaded ->
                if (!isAdded || _binding == null) return@removeAsync
                recentUrls = loaded.filter { it.origin == RecentOrigin.OPEN_URL }
                submitMergedRows()
                restoreFocusAt(adapterPos)
            }
        }
    }

    private fun preserveFocusAroundListMutation(targetPos: Int, block: () -> Unit) {
        if ((activity as? MainActivity)?.isSettingsPaneFocused == true) {
            binding.shellOpenUrlBody.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            binding.shellOpenUrlBody.requestFocus()
        }
        block()
    }

    private fun restoreFocusAt(preferredPos: Int) {
        val clamped = preferredPos.coerceIn(0, (adapter.itemCount - 1).coerceAtLeast(0))
        binding.shellOpenUrlList.post {
            val b = _binding ?: return@post
            b.shellOpenUrlBody.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            val canFocus = isAdded && !isHidden && (activity as? MainActivity)?.isSettingsPaneFocused == true
            if (!canFocus) return@post
            val target = b.shellOpenUrlList
                .findViewHolderForAdapterPosition(clamped)
                ?.itemView
                ?.findViewById<View>(R.id.shellActionRowPrimary)
            if (target != null) {
                target.requestFocus()
            } else {
                b.shellOpenUrlList.scrollToPosition(clamped)
                b.shellOpenUrlList.post {
                    val b2 = _binding ?: return@post
                    if (!isAdded || isHidden || (activity as? MainActivity)?.isSettingsPaneFocused != true) return@post
                    b2.shellOpenUrlList
                        .findViewHolderForAdapterPosition(clamped)
                        ?.itemView
                        ?.findViewById<View>(R.id.shellActionRowPrimary)
                        ?.requestFocus()
                }
            }
        }
    }

    private class OpenUrlCallbacks(
        val onOpenInput: () -> Unit,
        val onOpenQrShare: () -> Unit,
        val onPlaySaved: (SavedStreamUrl) -> Unit,
        val onRenameSaved: (SavedStreamUrl) -> Unit,
        val onUnstarSaved: (SavedStreamUrl, Int) -> Unit,
        val onReplayRecent: (RecentHistoryItem) -> Unit,
        val onStarRecent: (RecentHistoryItem, Int) -> Unit,
        val onRemoveRecent: (RecentHistoryItem, Int) -> Unit,
        val onLeftFromRow: () -> Unit,
        val onRowFocused: () -> Unit,
    )

    private class OpenUrlAdapter(
        private val callbacks: OpenUrlCallbacks,
    ) : RecyclerView.Adapter<OpenUrlAdapter.ViewHolder>() {
        private var rows: List<OpenUrlRow> = listOf(OpenUrlRow.InputRow, OpenUrlRow.QrShareRow)
        private var accentTint: ColorStateList? = null
        private var dimTint: ColorStateList? = null

        init {
            setHasStableIds(true)
        }

        fun submit(nextRows: List<OpenUrlRow>) {
            if (rows == nextRows) return
            rows = nextRows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemId(position: Int): Long = rows[position].stableId

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.shell_item_action_row, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            when (val row = rows[position]) {
                OpenUrlRow.InputRow -> holder.bindInputRow()
                OpenUrlRow.QrShareRow -> holder.bindQrShareRow()
                is OpenUrlRow.SavedRow -> holder.bindSavedRow(row.saved)
                is OpenUrlRow.RecentRow -> holder.bindRecentRow(row.item)
            }
        }

        private fun ensureTints(view: View) {
            if (accentTint != null) return
            val ctx = view.context
            accentTint = ColorStateList.valueOf(resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot))
            dimTint = ColorStateList.valueOf(resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim))
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val primary: View = view.findViewById(R.id.shellActionRowPrimary)
            private val title: TextView = view.findViewById(R.id.shellActionRowTitle)
            private val subtitle: TextView = view.findViewById(R.id.shellActionRowSubtitle)
            private val badge: TextView = view.findViewById(R.id.shellActionRowBadge)
            private val starBtn: ImageButton = view.findViewById(R.id.shellActionRowStarBtn)
            private val removeBtn: ImageButton = view.findViewById(R.id.shellActionRowRemoveBtn)
            private var boundRow: OpenUrlRow? = null

            init {
                val onFocus = View.OnFocusChangeListener { _, hasFocus -> if (hasFocus) callbacks.onRowFocused() }
                primary.onFocusChangeListener = onFocus
                starBtn.onFocusChangeListener = onFocus
                removeBtn.onFocusChangeListener = onFocus
                primary.setOnClickListener {
                    when (val row = boundRow) {
                        OpenUrlRow.InputRow -> callbacks.onOpenInput()
                        OpenUrlRow.QrShareRow -> callbacks.onOpenQrShare()
                        is OpenUrlRow.SavedRow -> callbacks.onPlaySaved(row.saved)
                        is OpenUrlRow.RecentRow -> callbacks.onReplayRecent(row.item)
                        null -> Unit
                    }
                }
                primary.setOnLongClickListener {
                    val savedRow = boundRow as? OpenUrlRow.SavedRow ?: return@setOnLongClickListener false
                    callbacks.onRenameSaved(savedRow.saved)
                    true
                }
                starBtn.setOnClickListener {
                    when (val row = boundRow) {
                        is OpenUrlRow.SavedRow -> callbacks.onUnstarSaved(row.saved, bindingAdapterPosition)
                        is OpenUrlRow.RecentRow -> callbacks.onStarRecent(row.item, bindingAdapterPosition)
                        else -> Unit
                    }
                }
                removeBtn.setOnClickListener {
                    val recentRow = boundRow as? OpenUrlRow.RecentRow ?: return@setOnClickListener
                    callbacks.onRemoveRecent(recentRow.item, bindingAdapterPosition)
                }
                bindStaticKeyListeners()
            }

            fun bindInputRow() {
                boundRow = OpenUrlRow.InputRow
                title.setText(R.string.shell_open_url_entry_title)
                subtitle.setText(R.string.shell_open_url_entry_subtitle)
                badge.setText(R.string.shell_open_url_badge_input)
                starBtn.isVisible = false
                removeBtn.isVisible = false
            }

            fun bindQrShareRow() {
                boundRow = OpenUrlRow.QrShareRow
                title.setText(R.string.shell_open_url_qr_row_title)
                subtitle.setText(R.string.shell_open_url_qr_row_subtitle)
                badge.setText(R.string.shell_open_url_badge_qr)
                starBtn.isVisible = false
                removeBtn.isVisible = false
            }

            fun bindSavedRow(saved: SavedStreamUrl) {
                boundRow = OpenUrlRow.SavedRow(saved)
                ensureTints(itemView)
                title.text = saved.displayTitle()
                subtitle.text = saved.label.ifBlank { null }
                    ?.let { saved.url }
                    ?: itemView.context.getString(R.string.shell_open_url_saved_badge)
                badge.setText(R.string.shell_open_url_saved_badge)
                starBtn.isVisible = true
                starBtn.setImageResource(R.drawable.ic_star_filled_24dp)
                starBtn.imageTintList = accentTint
                starBtn.contentDescription = itemView.context.getString(R.string.shell_open_url_unstar_action)
                removeBtn.isVisible = false
            }

            fun bindRecentRow(item: RecentHistoryItem) {
                boundRow = OpenUrlRow.RecentRow(item)
                ensureTints(itemView)
                title.text = item.launchTarget
                subtitle.text = item.sourceLabel
                badge.setText(R.string.shell_open_url_badge_recent)
                starBtn.isVisible = true
                starBtn.setImageResource(R.drawable.ic_star_outline_24dp)
                starBtn.imageTintList = dimTint
                starBtn.contentDescription = itemView.context.getString(R.string.shell_open_url_star_action)
                removeBtn.isVisible = true
            }

            private fun bindStaticKeyListeners() {
                primary.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            callbacks.onLeftFromRow()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            when {
                                starBtn.isVisible -> starBtn.requestFocus()
                                removeBtn.isVisible -> removeBtn.requestFocus()
                            }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> bindingAdapterPosition == rows.lastIndex
                        else -> false
                    }
                }
                starBtn.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            primary.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (removeBtn.isVisible) removeBtn.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> bindingAdapterPosition == rows.lastIndex
                        else -> false
                    }
                }
                removeBtn.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            (if (starBtn.isVisible) starBtn else primary).requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> true
                        KeyEvent.KEYCODE_DPAD_DOWN -> bindingAdapterPosition == rows.lastIndex
                        else -> false
                    }
                }
            }
        }
    }

    private companion object {
        const val FIRST_SAVED_ROW_POS = 2
        const val FULL_H_PAD_DP = 24
        const val FULL_TOP_PAD_DP = 22
        const val FULL_BOT_PAD_DP = 18
        const val COMPACT_H_PAD_DP = 16
        const val COMPACT_V_PAD_DP = 16
    }
}
