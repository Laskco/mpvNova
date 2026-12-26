package app.mpvnova.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellSettingsAboutBinding
import app.mpvnova.player.databinding.ShellSettingsReleaseNotesBinding
import app.mpvnova.player.databinding.ShellSettingsSupportMpvnovaBinding
import app.mpvnova.player.databinding.ShellSettingsUpdatesBinding
import app.mpvnova.player.preferences.AppUpdateAvailability
import app.mpvnova.player.preferences.ReleaseHistoryEntry
import app.mpvnova.player.preferences.ReleaseMarkdownColors
import app.mpvnova.player.preferences.displayTitle
import app.mpvnova.player.preferences.downloadUpdate
import app.mpvnova.player.preferences.normalizedVersion
import app.mpvnova.player.preferences.readReleaseHistoryEntries
import app.mpvnova.player.preferences.renderReleaseMarkdown
import app.mpvnova.player.preferences.versionsMatch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class ShellSettingsAppUpdatesFragment :
    Fragment(R.layout.shell_settings_updates),
    ShellFocusablePane {
    private var _binding: ShellSettingsUpdatesBinding? = null
    private val binding: ShellSettingsUpdatesBinding
        get() = checkNotNull(_binding)

    private val availabilityListener: () -> Unit = {
        if (isAdded && _binding != null) renderUpdateState()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellSettingsUpdatesBinding.bind(view)
        binding.shellUpdatesCheckBtn.setOnClickListener {
            (activity as? MainActivity)?.appUpdateManager()?.checkForUpdates(
                showIfCurrent = true,
                respectIgnored = false,
                showProgress = true,
            )
        }
        binding.shellUpdatesCheckBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    (activity as? MainActivity)?.returnFocusToRail()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> scrollUpdatesDown()
                KeyEvent.KEYCODE_DPAD_RIGHT -> !binding.shellUpdatesInstallBtn.isVisible
                KeyEvent.KEYCODE_DPAD_UP -> scrollUpdatesUpOrFocusBack()
                else -> false
            }
        }
        binding.shellUpdatesCheckBtn.nextFocusUpId = R.id.settings_back_focus_target
        binding.shellUpdatesCheckBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellUpdatesInstallBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    binding.shellUpdatesCheckBtn.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_DOWN -> scrollUpdatesDown()
                KeyEvent.KEYCODE_DPAD_UP -> scrollUpdatesUpOrFocusBack()
                else -> false
            }
        }
        binding.shellUpdatesInstallBtn.nextFocusUpId = R.id.settings_back_focus_target
        binding.shellUpdatesInstallBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellUpdatesScroll, thumb)
        }
    }

    override fun onStart() {
        super.onStart()
        AppUpdateAvailability.addListener(availabilityListener)
        renderUpdateState()
    }

    override fun onStop() {
        AppUpdateAvailability.removeListener(availabilityListener)
        super.onStop()
    }

    override fun onDestroyView() {
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    override fun focusFirstPaneTarget(): Boolean =
        _binding?.shellUpdatesCheckBtn?.requestFocus() == true

    private fun scrollUpdatesUpOrFocusBack(): Boolean {
        val scroll = _binding?.shellUpdatesScroll ?: return false
        if (scroll.canScrollVertically(-1)) {
            scroll.arrowScroll(View.FOCUS_UP)
            return true
        }
        return false
    }

    private fun scrollUpdatesDown(): Boolean {
        val scroll = _binding?.shellUpdatesScroll ?: return true
        if (scroll.canScrollVertically(1)) {
            scroll.arrowScroll(View.FOCUS_DOWN)
        }
        return true
    }

    private fun renderUpdateState() {
        val b = _binding ?: return
        val host = activity as? MainActivity ?: return
        val available = AppUpdateAvailability.availableUpdate(host)
        val manager = host.appUpdateManager()
        if (available != null) {
            b.shellUpdatesHeadline.text = getString(R.string.update_new_version, available.tagName)
            b.shellUpdatesBadge.isVisible = true
            b.shellUpdatesSummary.text = available.displayTitle() ?: getString(
                R.string.shell_updates_current_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
                BuildConfig.BUILD_TYPE,
            )
            val renderedNotes = renderReleaseMarkdown(host, available.notes)
            b.shellUpdatesNotes.text = renderedNotes
            b.shellUpdatesNotes.isVisible = renderedNotes.isNotBlank()
            b.shellUpdatesInstallBtn.isVisible = true
            val hasPending = manager.hasPendingInstall(available.tagName)
            b.shellUpdatesInstallBtn.setText(
                if (hasPending) R.string.shell_updates_install_button else R.string.shell_updates_download_button,
            )
            b.shellUpdatesInstallBtn.setOnClickListener {
                if (hasPending) {
                    manager.installPendingOrDownload(available)
                } else {
                    manager.downloadUpdate(available)
                }
            }
        } else {
            b.shellUpdatesHeadline.text = getString(
                R.string.shell_updates_current_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
                BuildConfig.BUILD_TYPE,
            )
            b.shellUpdatesBadge.isVisible = false
            b.shellUpdatesSummary.setText(R.string.shell_updates_up_to_date)
            b.shellUpdatesNotes.isVisible = false
            if (b.shellUpdatesInstallBtn.hasFocus()) {
                b.shellUpdatesCheckBtn.requestFocus()
            }
            b.shellUpdatesInstallBtn.isVisible = false
        }
    }
}

internal class ShellSettingsReleaseNotesFragment :
    Fragment(R.layout.shell_settings_release_notes),
    ShellFocusablePane {
    private var _binding: ShellSettingsReleaseNotesBinding? = null
    private val binding: ShellSettingsReleaseNotesBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: ReleaseNotesAdapter
    private var entries: List<ReleaseHistoryEntry> = emptyList()

    private val availabilityListener: () -> Unit = {
        if (isAdded && _binding != null) loadEntriesAsync(triggerRemoteRefresh = false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellSettingsReleaseNotesBinding.bind(view)
        adapter = ReleaseNotesAdapter(
            onFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
            onLeftToRail = { (activity as? MainActivity)?.returnFocusToRail() },
            onScrollFocusedCard = ::scrollFocusedReleaseCard,
            onFocusBackTarget = {
                val rv = _binding?.shellReleaseNotesList
                if (rv != null && rv.canScrollVertically(-1)) {
                    (rv.layoutManager as? TvWeightedLinearLayoutManager)?.smoothScrollToTop()
                    true
                } else {
                    activity?.findViewById<View>(R.id.settings_back_focus_target)
                        ?.takeIf { it.isVisible && it.isFocusable }
                        ?.requestFocus() == true
                }
            },
        )
        binding.shellReleaseNotesList.setHasFixedSize(true)
        binding.shellReleaseNotesList.itemAnimator = null
        binding.shellReleaseNotesList.isFocusable = false
        binding.shellReleaseNotesList.adapter = adapter
        binding.shellReleaseNotesCheckBtn.setOnClickListener {
            (activity as? MainActivity)?.appUpdateManager()?.checkForUpdates(
                showIfCurrent = true,
                respectIgnored = false,
                showProgress = true,
            )
        }
        binding.shellReleaseNotesCheckBtn.nextFocusUpId = R.id.settings_back_focus_target
        binding.shellReleaseNotesCheckBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellReleaseNotesCheckBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    (activity as? MainActivity)?.returnFocusToRail()
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN,
                -> true
                else -> false
            }
        }
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellReleaseNotesList, thumb)
        }
    }

    override fun onStart() {
        super.onStart()
        AppUpdateAvailability.addListener(availabilityListener)
        loadEntriesAsync()
    }

    override fun onStop() {
        AppUpdateAvailability.removeListener(availabilityListener)
        super.onStop()
    }

    override fun onDestroyView() {
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    override fun focusFirstPaneTarget(): Boolean {
        val b = _binding ?: return false
        return if (entries.isEmpty()) {
            b.shellReleaseNotesCheckBtn.requestFocus()
        } else {
            val first = b.shellReleaseNotesList.findViewHolderForAdapterPosition(0)?.itemView
            if (first != null && first.requestFocus()) {
                true
            } else {
                b.shellReleaseNotesList.post {
                    b.shellReleaseNotesList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
                true
            }
        }
    }

    private fun loadEntriesAsync(triggerRemoteRefresh: Boolean = true) {
        val ctx = context ?: return
        val appContext = ctx.applicationContext
        val markdownColors = ReleaseMarkdownColors.fromContext(ctx)
        RELEASE_NOTES_EXECUTOR.execute {
            val loaded = appContext.readReleaseHistoryEntries()
            val rendered = loaded.map { entry ->
                RenderedReleaseNote(
                    entry = entry,
                    renderedBody = renderReleaseMarkdown(markdownColors, entry.notes),
                )
            }
            RELEASE_NOTES_HANDLER.post {
                val b = _binding ?: return@post
                if (!isAdded) return@post
                val wasEmpty = entries.isEmpty()
                val emptyBtnFocused = b.shellReleaseNotesCheckBtn.hasFocus()
                entries = loaded
                b.shellReleaseNotesList.isVisible = rendered.isNotEmpty()
                b.shellReleaseNotesEmpty.isVisible = rendered.isEmpty()
                adapter.submit(rendered)
                if (wasEmpty && rendered.isNotEmpty() && emptyBtnFocused) {
                    focusFirstPaneTarget()
                }
                if (triggerRemoteRefresh) {
                    AppUpdateAvailability.refreshReleaseHistoryIfNeeded(
                        appContext,
                        force = loaded.size <= 1,
                    )
                }
            }
        }
    }

    private fun scrollFocusedReleaseCard(cardView: View, direction: Int): Boolean {
        val rv = _binding?.shellReleaseNotesList ?: return false
        val lm = rv.layoutManager as? TvWeightedLinearLayoutManager ?: return false
        val viewportTop = rv.paddingTop
        val viewportBottom = rv.height - rv.paddingBottom
        val viewportHeight = (viewportBottom - viewportTop).coerceAtLeast(1)
        val stepPx = (viewportHeight * CARD_SCROLL_STEP_FRACTION).toInt().coerceAtLeast(1)
        return if (direction > 0) {
            val remainingBelow = lm.getDecoratedBottom(cardView) - viewportBottom
            if (remainingBelow > CARD_SCROLL_SLOP_PX && rv.canScrollVertically(1)) {
                lm.smoothScrollBySpring(stepPx.coerceAtMost(remainingBelow), remainingBelow)
                true
            } else {
                false
            }
        } else {
            val remainingAbove = viewportTop - lm.getDecoratedTop(cardView)
            if (remainingAbove > CARD_SCROLL_SLOP_PX && rv.canScrollVertically(-1)) {
                lm.smoothScrollBySpring(-stepPx.coerceAtMost(remainingAbove), remainingAbove)
                true
            } else {
                false
            }
        }
    }

    private data class RenderedReleaseNote(
        val entry: ReleaseHistoryEntry,
        val renderedBody: CharSequence,
    )

    private class ReleaseNotesAdapter(
        private val onFocused: () -> Unit,
        private val onLeftToRail: () -> Unit,
        private val onScrollFocusedCard: (View, Int) -> Boolean,
        private val onFocusBackTarget: () -> Boolean,
    ) : RecyclerView.Adapter<ReleaseNotesAdapter.ViewHolder>() {
        private var items: List<RenderedReleaseNote> = emptyList()

        init {
            setHasStableIds(true)
        }

        fun submit(newItems: List<RenderedReleaseNote>) {
            if (items.size == newItems.size &&
                items.indices.all { items[it].entry == newItems[it].entry }
            ) {
                return
            }
            items = newItems
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun getItemId(position: Int): Long = items[position].entry.tag.hashCode().toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.shell_item_release_note, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position], position)
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val tag: TextView = view.findViewById(R.id.shellReleaseNoteTag)
            private val badge: TextView = view.findViewById(R.id.shellReleaseNoteBadge)
            private val title: TextView = view.findViewById(R.id.shellReleaseNoteTitle)
            private val body: TextView = view.findViewById(R.id.shellReleaseNoteBody)

            fun bind(item: RenderedReleaseNote, position: Int) {
                val entry = item.entry
                tag.text = entry.tag
                badge.isVisible = versionsMatch(entry.tag, normalizedVersion(BuildConfig.VERSION_NAME))
                if (entry.title.isNullOrBlank()) {
                    title.isVisible = false
                } else {
                    title.isVisible = true
                    title.text = entry.title
                }
                body.text = item.renderedBody
                itemView.nextFocusUpId = if (position == 0) R.id.settings_back_focus_target else View.NO_ID
                itemView.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocused() }
                itemView.setOnKeyListener { view, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            onLeftToRail()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> true
                        KeyEvent.KEYCODE_DPAD_UP -> when {
                            onScrollFocusedCard(view, -1) -> true
                            position == 0 -> onFocusBackTarget()
                            else -> false
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> when {
                            onScrollFocusedCard(view, 1) -> true
                            else -> position == items.lastIndex
                        }
                        else -> false
                    }
                }
            }
        }
    }

    companion object {
        private const val CARD_SCROLL_STEP_FRACTION = 0.45f
        private const val CARD_SCROLL_SLOP_PX = 4
        private val RELEASE_NOTES_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mpvNova-release-notes").apply { isDaemon = true }
        }
        private val RELEASE_NOTES_HANDLER = Handler(Looper.getMainLooper())
    }
}

@Suppress("TooManyFunctions")
internal class ShellSettingsSupportMpvNovaFragment :
    Fragment(R.layout.shell_settings_support_mpvnova),
    ShellFocusablePane {
    private var _binding: ShellSettingsSupportMpvnovaBinding? = null
    private val binding: ShellSettingsSupportMpvnovaBinding
        get() = checkNotNull(_binding)

    private val tiles = mutableListOf<View>()
    private var selectedIndex = -1
    private var showOpenButton = false
    private var isCompactLayout = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellSettingsSupportMpvnovaBinding.bind(view)
        showOpenButton = !isTelevisionDevice()
        isCompactLayout = (activity as? MainActivity)?.isCompactLayout() == true

        val initialIndex = savedInstanceState
            ?.getInt(STATE_SELECTED_INDEX, 0)
            ?.coerceIn(ALL_OPTIONS.indices)
            ?: 0

        configureResponsiveLayout()
        populateOptionGrid()
        bindSponsorHeaderButton()
        bindOpenButton()
        selectOption(initialIndex)
        binding.supportQrStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitQrImageToStage()
        }
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.supportScroll, thumb)
        }
        applyShellTextTreatment(binding.root)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (selectedIndex in ALL_OPTIONS.indices) {
            outState.putInt(STATE_SELECTED_INDEX, selectedIndex)
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            bindSponsorHeaderButton()
            sponsorHeaderButton()?.isActivated = selectedIndex == INDEX_SPONSOR
        }
    }

    override fun onDestroyView() {
        _binding?.supportQrImage?.animate()?.cancel()
        sponsorHeaderButton()?.apply {
            isActivated = false
            setOnClickListener(null)
            onFocusChangeListener = null
            setOnKeyListener(null)
        }
        resetSettingsScrollbarThumb()
        tiles.clear()
        _binding = null
        super.onDestroyView()
    }

    override fun focusFirstPaneTarget(): Boolean {
        if (tiles.isEmpty()) return false
        val target = tiles.getOrNull(selectedIndex) ?: tiles.firstOrNull()
        return target?.requestFocus() == true
    }

    override fun onCompactModeChanged(compact: Boolean) {
        if (isCompactLayout == compact || _binding == null) return
        val hadFocus = binding.root.findFocus() != null || sponsorHeaderButton()?.hasFocus() == true
        isCompactLayout = compact
        configureResponsiveLayout()
        populateOptionGrid()
        bindSponsorHeaderButton()
        bindOpenButton()
        val current = selectedIndex.coerceIn(ALL_OPTIONS.indices)
        tiles.forEachIndexed { idx, tile -> tile.isActivated = idx == current }
        sponsorHeaderButton()?.isActivated = current == INDEX_SPONSOR
        applyShellTextTreatment(binding.root)
        if (hadFocus) {
            if (current == INDEX_SPONSOR) {
                sponsorHeaderButton()?.requestFocus()
            } else {
                tiles.getOrNull(current)?.requestFocus()
            }
        }
    }

    private fun configureResponsiveLayout() {
        val b = _binding ?: return
        b.supportBody.orientation = if (isCompactLayout) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        b.supportBody.layoutParams = b.supportBody.layoutParams.apply {
            height = if (isCompactLayout) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        val leftParams = b.supportOptionsGrid.layoutParams as LinearLayout.LayoutParams
        val rightParams = b.supportQrStage.layoutParams as LinearLayout.LayoutParams
        if (isCompactLayout) {
            leftParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            leftParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            leftParams.weight = 0f
            leftParams.marginEnd = 0
            leftParams.bottomMargin = STACKED_GAP_DP.dpToPx(requireContext())
            rightParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            rightParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            rightParams.weight = 0f
        } else {
            leftParams.width = 0
            leftParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            leftParams.weight = LEFT_WEIGHT
            leftParams.marginEnd = SIDE_GAP_DP.dpToPx(requireContext())
            leftParams.bottomMargin = 0
            rightParams.width = 0
            rightParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            rightParams.weight = RIGHT_WEIGHT
        }
        b.supportOptionsGrid.layoutParams = leftParams
        b.supportQrStage.layoutParams = rightParams

        val qrSizePx = (if (isCompactLayout) QR_SIZE_COMPACT_DP else QR_SIZE_TV_DP).dpToPx(requireContext())
        b.supportQrImage.layoutParams = b.supportQrImage.layoutParams.apply {
            width = qrSizePx
            height = qrSizePx
        }
        b.supportQrStage.post { fitQrImageToStage() }
    }

    private fun fitQrImageToStage() {
        val b = _binding ?: return
        if (isCompactLayout) return
        val stageW = b.supportQrStage.width - b.supportQrStage.paddingLeft - b.supportQrStage.paddingRight
        val stageH = b.supportQrStage.height - b.supportQrStage.paddingTop - b.supportQrStage.paddingBottom
        if (stageW <= 0 || stageH <= 0) return

        val ctx = requireContext()
        val cardPadH = b.supportQrCard.paddingLeft + b.supportQrCard.paddingRight
        val cardPadV = b.supportQrCard.paddingTop + b.supportQrCard.paddingBottom
        val captionReserve = b.supportQrTitle.height +
            b.supportQrUrl.height +
            b.supportQrHint.height +
            (if (b.supportOpenLinkBtn.isVisible) b.supportOpenLinkBtn.height + QR_OPEN_BTN_GAP_DP.dpToPx(ctx) else 0) +
            QR_CAPTION_RESERVE_GAP_DP.dpToPx(ctx)
        val maxPx = QR_SIZE_TV_DP.dpToPx(ctx)
        val minPx = QR_SIZE_MIN_DP.dpToPx(ctx)
        val availW = (stageW - cardPadH).coerceAtLeast(minPx)
        val availH = (stageH - cardPadV - captionReserve).coerceAtLeast(minPx)
        val targetPx = minOf(maxPx, availW, availH).coerceAtLeast(minPx)
        val lp = b.supportQrImage.layoutParams
        if (lp.width != targetPx || lp.height != targetPx) {
            lp.width = targetPx
            lp.height = targetPx
            b.supportQrImage.layoutParams = lp
        }
    }

    private fun populateOptionGrid() {
        tiles.clear()
        binding.supportOptionsGrid.removeAllViews()
        if (isCompactLayout) {
            populateStackedList()
        } else {
            populateTwoByTwoGrid()
        }
    }

    private fun populateStackedList() {
        val gapPx = STACKED_GAP_DP.dpToPx(requireContext())
        SUPPORT_OPTIONS.forEachIndexed { index, option ->
            val tile = createOptionTile(option, index, colIndex = 0)
            tile.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (index > 0) topMargin = gapPx
            }
            tiles.add(tile)
            binding.supportOptionsGrid.addView(tile)
        }
    }

    private fun populateTwoByTwoGrid() {
        val gapPx = GRID_GAP_DP.dpToPx(requireContext())
        val rows = SUPPORT_OPTIONS.chunked(GRID_COLUMNS)
        rows.forEachIndexed { rowIndex, rowOptions ->
            val rowLayout = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ).apply {
                    if (rowIndex > 0) topMargin = gapPx
                }
            }
            rowOptions.forEachIndexed { colIndex, option ->
                val optionIndex = rowIndex * GRID_COLUMNS + colIndex
                val tile = createOptionTile(option, optionIndex, colIndex)
                tile.layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f,
                ).apply {
                    if (colIndex > 0) marginStart = gapPx
                }
                tiles.add(tile)
                rowLayout.addView(tile)
            }
            binding.supportOptionsGrid.addView(rowLayout)
        }
    }

    private fun createOptionTile(option: SupportOption, index: Int, colIndex: Int): View {
        val tile = layoutInflater.inflate(R.layout.item_support_option_tile, binding.supportOptionsGrid, false)
        tile.id = View.generateViewId()

        tile.findViewById<ImageView>(R.id.supportOptionIcon).setImageResource(option.iconRes)
        tile.findViewById<TextView>(R.id.supportOptionTitle).setText(option.titleRes)
        tile.findViewById<TextView>(R.id.supportOptionSummary).setText(option.subtitleRes)
        tile.findViewById<TextView>(R.id.supportOptionUrl).text = option.displayUrl

        val badge = tile.findViewById<TextView>(R.id.supportOptionBadge)
        if (option.badgeRes != null) {
            badge.isVisible = true
            badge.setText(option.badgeRes)
        } else {
            badge.isVisible = false
        }

        if (isCompactLayout && index == 0) {
            tile.nextFocusUpId = R.id.settings_back_focus_target
        } else if (!isCompactLayout && index < GRID_COLUMNS) {
            tile.nextFocusUpId = if (colIndex == 0) {
                R.id.settings_back_focus_target
            } else {
                R.id.shellSubHeaderSponsorBtn
            }
        }
        tile.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                (activity as? MainActivity)?.notifyPaneFocused()
                selectOption(index)
            }
        }
        tile.setOnClickListener {
            val alreadySelected = selectedIndex == index
            selectOption(index)
            if (alreadySelected) openSupportUrl(option.url)
        }
        tile.setOnKeyListener { _, keyCode, event ->
            handleTileKey(index, colIndex, keyCode, event)
        }
        return tile
    }

    private fun handleTileKey(index: Int, colIndex: Int, keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!isCompactLayout && colIndex > 0) {
                    tiles.getOrNull(index - 1)?.requestFocus()
                } else {
                    (activity as? MainActivity)?.returnFocusToRail()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> handleTileDpadRight(index, colIndex)
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (isCompactLayout) {
                    index == tiles.lastIndex && !showOpenButton
                } else {
                    index >= GRID_COLUMNS
                }
            }
            else -> false
        }
    }

    private fun handleTileDpadRight(index: Int, colIndex: Int): Boolean {
        if (isCompactLayout) return false
        return if (colIndex == 0) {
            tiles.getOrNull(index + 1)?.requestFocus() == true
        } else {
            if (showOpenButton) {
                binding.supportOpenLinkBtn.requestFocus()
            }
            true
        }
    }

    private fun sponsorHeaderButton(): View? =
        activity?.findViewById(R.id.shellSubHeaderSponsorBtn)

    private fun bindSponsorHeaderButton() {
        val sponsorBtn = sponsorHeaderButton() ?: return
        sponsorBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                (activity as? MainActivity)?.notifyPaneFocused()
                selectOption(INDEX_SPONSOR)
            }
        }
        sponsorBtn.setOnClickListener {
            val alreadySelected = selectedIndex == INDEX_SPONSOR
            selectOption(INDEX_SPONSOR)
            if (alreadySelected) openSupportUrl(GITHUB_SPONSORS_OPTION.url)
        }
        sponsorBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    activity?.findViewById<View>(R.id.settings_back_focus_target)
                        ?.takeIf { it.isVisible && it.isFocusable }
                        ?.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val target = if (isCompactLayout) {
                        tiles.firstOrNull()
                    } else {
                        tiles.getOrNull(INDEX_BMC) ?: tiles.firstOrNull()
                    }
                    target?.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                -> true
                else -> false
            }
        }
    }

    private fun bindOpenButton() {
        binding.supportOpenLinkBtn.isVisible = showOpenButton
        binding.supportOpenLinkBtn.nextFocusUpId = R.id.shellSubHeaderSponsorBtn
        binding.supportOpenLinkBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.supportOpenLinkBtn.setOnClickListener {
            val active = ALL_OPTIONS[selectedIndex.coerceIn(ALL_OPTIONS.indices)]
            openSupportUrl(active.url)
        }
        binding.supportOpenLinkBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (tiles.isEmpty()) return@setOnKeyListener true
                    val target = if (isCompactLayout) {
                        val tileIdx = selectedIndex.coerceIn(tiles.indices)
                        tiles.getOrNull(tileIdx)
                    } else {
                        val useBottom = selectedIndex in GRID_COLUMNS until SUPPORT_OPTIONS.size
                        tiles.getOrNull(if (useBottom) INDEX_TORBOX else INDEX_BMC)
                    }
                    target?.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN,
                -> true
                else -> false
            }
        }
    }

    private fun selectOption(index: Int) {
        val option = ALL_OPTIONS[index]
        val changed = selectedIndex != index
        val isInitial = selectedIndex < 0
        selectedIndex = index
        tiles.forEachIndexed { idx, tile ->
            tile.isActivated = idx == index
        }
        sponsorHeaderButton()?.isActivated = index == INDEX_SPONSOR
        if (changed) {
            updateQrStage(option, animate = !isInitial)
        }
    }

    private fun updateQrStage(option: SupportOption, animate: Boolean) {
        binding.supportQrTitle.setText(option.titleRes)
        binding.supportQrUrl.text = option.displayUrl

        if (!animate) {
            binding.supportQrImage.setImageResource(option.qrRes)
            binding.supportQrImage.alpha = 1f
            return
        }
        binding.supportQrImage.animate().cancel()
        binding.supportQrImage.alpha = QR_FADE_START_ALPHA
        binding.supportQrImage.setImageResource(option.qrRes)
        binding.supportQrImage.animate()
            .alpha(1f)
            .setDuration(QR_FADE_MS)
            .start()
    }

    private fun isTelevisionDevice(): Boolean {
        val context = context ?: return false
        val uiModeType = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return uiModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    private fun openSupportUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.support_no_browser_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private data class SupportOption(
        @param:StringRes val titleRes: Int,
        @param:StringRes val subtitleRes: Int,
        @param:StringRes val badgeRes: Int?,
        val displayUrl: String,
        val url: String,
        @param:DrawableRes val iconRes: Int,
        @param:DrawableRes val qrRes: Int,
    )

    private companion object {
        const val STATE_SELECTED_INDEX = "support_selected_index"
        const val GRID_COLUMNS = 2
        const val GRID_GAP_DP = 12f
        const val STACKED_GAP_DP = 12f
        const val SIDE_GAP_DP = 14f
        const val LEFT_WEIGHT = 1.30f
        const val RIGHT_WEIGHT = 0.70f
        const val QR_SIZE_TV_DP = 196f
        const val QR_SIZE_COMPACT_DP = 172f
        const val QR_SIZE_MIN_DP = 112f
        const val QR_CAPTION_RESERVE_GAP_DP = 28f
        const val QR_OPEN_BTN_GAP_DP = 12f
        const val QR_FADE_START_ALPHA = 0.65f
        const val QR_FADE_MS = 120L
        const val INDEX_BMC = 1
        const val INDEX_TORBOX = 3
        const val INDEX_SPONSOR = 4

        val GITHUB_SPONSORS_OPTION = SupportOption(
            titleRes = R.string.support_option_github_sponsors_title,
            subtitleRes = R.string.support_option_github_sponsors_summary,
            badgeRes = null,
            displayUrl = "github.com/sponsors/Laskco",
            url = "https://github.com/sponsors/Laskco",
            iconRes = R.drawable.ic_support_github_sponsors,
            qrRes = R.drawable.qr_support_github_sponsors,
        )

        val SUPPORT_OPTIONS = listOf(
            SupportOption(
                titleRes = R.string.support_option_kofi_title,
                subtitleRes = R.string.support_option_kofi_summary,
                badgeRes = R.string.support_badge_zero_fee,
                displayUrl = "ko-fi.com/laskco",
                url = "https://ko-fi.com/laskco",
                iconRes = R.drawable.ic_support_kofi,
                qrRes = R.drawable.qr_support_kofi,
            ),
            SupportOption(
                titleRes = R.string.support_option_bmc_title,
                subtitleRes = R.string.support_option_bmc_summary,
                badgeRes = null,
                displayUrl = "buymeacoffee.com/laskco",
                url = "https://buymeacoffee.com/laskco",
                iconRes = R.drawable.ic_support_bmc,
                qrRes = R.drawable.qr_support_buymeacoffee,
            ),
            SupportOption(
                titleRes = R.string.support_option_paypal_title,
                subtitleRes = R.string.support_option_paypal_summary,
                badgeRes = null,
                displayUrl = "paypal.com/donate",
                url = "https://www.paypal.com/donate/?hosted_button_id=R87TNQANCT8KN",
                iconRes = R.drawable.ic_support_paypal,
                qrRes = R.drawable.qr_support_paypal,
            ),
            SupportOption(
                titleRes = R.string.support_option_torbox_title,
                subtitleRes = R.string.support_option_torbox_summary,
                badgeRes = R.string.support_badge_free,
                displayUrl = "torbox.app (referral)",
                url = "https://torbox.app/subscription?referral=d85753a3-0ae7-4b0d-8501-16781b12cf24",
                iconRes = R.drawable.ic_support_torbox,
                qrRes = R.drawable.qr_support_torbox,
            ),
        )

        val ALL_OPTIONS = SUPPORT_OPTIONS + GITHUB_SPONSORS_OPTION
    }
}

internal class ShellSettingsAboutFragment :
    Fragment(R.layout.shell_settings_about),
    ShellFocusablePane {
    private var _binding: ShellSettingsAboutBinding? = null
    private val binding: ShellSettingsAboutBinding
        get() = checkNotNull(_binding)

    private var pendingLoadRunnable: Runnable? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellSettingsAboutBinding.bind(view)
        val versionLine = getString(
            R.string.shell_about_version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            BuildConfig.BUILD_TYPE,
        )
        binding.shellAboutVersionTitle.text = versionLine
        binding.shellAboutAbiBadge.text = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        binding.shellAboutHorizontalScroll.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!binding.shellAboutHorizontalScroll.canScrollHorizontally(-1)) {
                    (activity as? MainActivity)?.returnFocusToRail()
                    true
                } else {
                    false
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!binding.shellAboutVerticalScroll.canScrollVertically(-1)) {
                        activity?.findViewById<View>(R.id.settings_back_focus_target)
                            ?.takeIf { it.isVisible && it.isFocusable }
                            ?.requestFocus() == true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
        binding.shellAboutHorizontalScroll.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellAboutVerticalScroll, thumb)
        }
        applyShellTextTreatment(binding.root)
        populateFeaturesLog(versionLine)
    }

    override fun onDestroyView() {
        pendingLoadRunnable?.let(MAIN_HANDLER::removeCallbacks)
        pendingLoadRunnable = null
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    override fun focusFirstPaneTarget(): Boolean =
        _binding?.shellAboutHorizontalScroll?.requestFocus() == true

    private fun populateFeaturesLog(headerLine: String) {
        val cached = cachedFeaturesLog
        if (cached != null) {
            binding.shellAboutLogs.text = "$headerLine\n$cached"
            return
        }
        val buffered = MPVLogRingBuffer.latestEnabledFeatures()
        if (buffered != null) {
            cachedFeaturesLog = buffered
            binding.shellAboutLogs.text = "$headerLine\n$buffered"
            return
        }
        binding.shellAboutLogs.text = "$headerLine\n${getString(R.string.shell_about_loading_features)}"
        val appContext = requireContext().applicationContext
        val delayed = Runnable {
            if (!isAdded || _binding == null) return@Runnable
            loadFeaturesInBackground(appContext, headerLine)
        }
        pendingLoadRunnable = delayed
        MAIN_HANDLER.postDelayed(delayed, RAIL_SETTLE_DELAY_MS)
    }

    private fun loadFeaturesInBackground(appContext: Context, headerLine: String) {
        ABOUT_EXECUTOR.execute {
            val resultText = resolveEnabledFeatures(appContext)
            MAIN_HANDLER.post {
                if (!isAdded || _binding == null) return@post
                binding.shellAboutLogs.text = if (resultText.isBlank()) {
                    headerLine
                } else {
                    "$headerLine\n$resultText"
                }
            }
        }
    }

    private fun resolveEnabledFeatures(appContext: Context): String {
        val existing = cachedFeaturesLog ?: MPVLogRingBuffer.latestEnabledFeatures()?.also {
            cachedFeaturesLog = it
        }
        if (existing != null) return existing

        val token = Any()
        if (!MPVRuntimeOwnership.tryAcquire(token)) {
            return MPVLogRingBuffer.latestEnabledFeatures()
                ?: appContext.getString(R.string.about_features_unavailable_during_playback)
        }

        val collected = StringBuilder()
        val featuresLatch = CountDownLatch(1)
        val observer = createAboutLogObserver(collected, featuresLatch)
        var resolved = ""
        try {
            mpvCreate(appContext)
            mpvSetOptionString("config", "no")
            mpvSetOptionString("load-scripts", "no")
            mpvSetOptionString("osc", "no")
            mpvSetOptionString("ytdl", "no")
            addMpvLogObserver(observer)
            mpvInit()
            featuresLatch.await(FEATURES_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            resolved = synchronized(collected) { collected.toString().trim() }
        } catch (_: UnsatisfiedLinkError) {
            resolved = ""
        } catch (_: IllegalStateException) {
            resolved = ""
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            resolved = synchronized(collected) { collected.toString().trim() }
        } finally {
            removeMpvLogObserver(observer)
            runCatching { mpvDestroy() }
            MPVRuntimeOwnership.release(token)
        }
        return resolved
            .ifBlank { MPVLogRingBuffer.latestEnabledFeatures().orEmpty() }
            .also { if (it.isNotBlank()) cachedFeaturesLog = it }
    }

    private fun createAboutLogObserver(
        collected: StringBuilder,
        featuresLatch: CountDownLatch,
    ): MpvLogObserver = MpvLogObserver { prefix, level, text ->
        if (prefix != "cplayer") return@MpvLogObserver
        val trimmed = text.trim()
        val isScriptStatus = trimmed.startsWith("Waiting for scripts", ignoreCase = true) ||
            trimmed.startsWith("Done loading scripts", ignoreCase = true)
        if (level == MpvLogLevel.MPV_LOG_LEVEL_V && !isScriptStatus) {
            synchronized(collected) {
                collected.append(text)
            }
        }
        if (trimmed.startsWith("List of enabled features:", ignoreCase = true)) {
            featuresLatch.countDown()
        }
    }

    private companion object {
        const val RAIL_SETTLE_DELAY_MS = 140L
        const val FEATURES_WAIT_TIMEOUT_MS = 4_000L
        val MAIN_HANDLER = Handler(Looper.getMainLooper())
        val ABOUT_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mpvNova-about-features").apply { isDaemon = true }
        }

        @Volatile
        var cachedFeaturesLog: String? = null
    }
}
