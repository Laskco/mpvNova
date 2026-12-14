package app.mpvnova.player

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.ShellPaneNetworkBinding
import app.mpvnova.player.network.DiscoveredLanServer
import app.mpvnova.player.network.LanDiscoveryManager
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import app.mpvnova.player.network.NetworkServerDialog
import app.mpvnova.player.network.NetworkServerStore
import app.mpvnova.player.network.NetworkStreamProxy
import app.mpvnova.player.preferences.showSettingsConfirmationDialog

@Suppress("TooManyFunctions")
internal class ShellPaneNetworkFragment :
    Fragment(R.layout.shell_pane_network),
    ShellFocusablePane,
    NetworkListCallbacks {
    private var _binding: ShellPaneNetworkBinding? = null
    private val binding: ShellPaneNetworkBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: ShellNetworkListAdapter
    private var discoveryManager: LanDiscoveryManager? = null

    private var savedServers: List<NetworkServer> = emptyList()
    private var discoveredServers: List<DiscoveredLanServer> = emptyList()
    private var activeServer: NetworkServer? = null
    private var currentPath: String = ""
    private var rawEntries: List<NetworkEntry> = emptyList()
    private var sortMode: StorageSortMode = StorageSortMode.NAME_ASC
    private var filterMode: StorageFilterMode = StorageFilterMode.ALL
    private var loadGeneration: Int = 0
    private var isLoading: Boolean = false
    private var lastError: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        sortMode = StorageSortMode.fromPrefValue(prefs.getString(PREF_NETWORK_SORT_MODE, null))
        filterMode = StorageFilterMode.fromPrefValueOrDefault(prefs.getString(PREF_NETWORK_FILTER_MODE, null))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneNetworkBinding.bind(view)
        adapter = ShellNetworkListAdapter(this)
        binding.shellNetworkList.layoutManager = TvWeightedLinearLayoutManager(requireContext())
        binding.shellNetworkList.itemAnimator = null
        binding.shellNetworkList.adapter = adapter
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellNetworkList, thumb)
        }
        discoveryManager = LanDiscoveryManager(
            context = requireContext(),
            onServersChanged = { found ->
                if (!isAdded || _binding == null) return@LanDiscoveryManager
                discoveredServers = found
                if (activeServer == null) renderCurrentView()
            },
            onScanFinished = { count ->
                if (!isAdded || _binding == null) return@LanDiscoveryManager
                updateScanChip()
                val msg = if (count > 0) {
                    getString(R.string.network_scan_found_count, count)
                } else {
                    getString(R.string.network_scan_none_found)
                }
                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
            },
        )
        bindControls()
        applyShellTextTreatment(binding.root)
        applyCompactMode((activity as? MainActivity)?.isCompactLayout() == true)
        reloadServers()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            stopLanScan()
        } else if (_binding != null) {
            syncBrowserStateToHost()
            if (activeServer == null) reloadServers()
        }
    }

    override fun onResume() {
        super.onResume()
        val b = _binding ?: return
        if (isHidden) return
        val act = activity as? MainActivity ?: return
        if (act.currentFocus == null) {
            b.shellNetworkList.post {
                if (isAdded && !isHidden && _binding != null && activity?.currentFocus == null) {
                    focusFirstPaneTarget()
                }
            }
        }
    }

    override fun onStop() {
        stopLanScan()
        super.onStop()
    }

    override fun onDestroyView() {
        stopLanScan()
        discoveryManager = null
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    override fun focusFirstPaneTarget(): Boolean {
        val b = _binding ?: return false
        return when {
            b.shellNetworkList.isVisible && adapter.itemCount > 0 -> focusFirstListRow(b)
            b.shellNetworkStatusCard.isVisible -> b.shellNetworkStatusPrimaryBtn.requestFocus()
            else -> (if (activeServer == null) b.shellNetworkAddBtn else b.shellNetworkServersBtn).requestFocus()
        }
    }

    private fun focusFirstListRow(b: ShellPaneNetworkBinding, deferAfterLayout: Boolean = false): Boolean {
        if (!deferAfterLayout) {
            val firstChild = b.shellNetworkList.getChildAt(0)
            val target = firstChild?.findViewById<View>(R.id.networkServerPrimary)
                ?: firstChild?.findViewById<View>(R.id.networkEntryRow)
            if (target != null && target.requestFocus()) return true
        }
        b.shellNetworkList.post {
            val list = _binding?.shellNetworkList ?: return@post
            if (!list.isVisible || adapter.itemCount == 0) return@post
            val vh = list.findViewHolderForAdapterPosition(0)?.itemView
                ?: list.getChildAt(0)
            (vh?.findViewById<View>(R.id.networkServerPrimary)
                ?: vh?.findViewById<View>(R.id.networkEntryRow))?.requestFocus()
        }
        return true
    }

    override fun onCompactModeChanged(compact: Boolean) {
        applyCompactMode(compact)
    }

    fun handleBackAction(): Boolean {
        val server = activeServer ?: return false
        if (currentPath.isNotEmpty()) {
            val parent = NetworkModels.parentRelativePath(currentPath)
            loadDirectory(server, parent)
            return true
        }
        closeActiveServer()
        return true
    }

    override fun onOpenSavedServer(server: NetworkServer) {
        stopLanScan()
        NetworkServerStore.touchLastUsedAsync(requireContext(), server.id)
        activeServer = server
        currentPath = ""
        lastError = null
        syncBrowserStateToHost()
        loadDirectory(server, "")
    }

    override fun onEditSavedServer(server: NetworkServer) {
        val ctx = context ?: return
        NetworkServerDialog.show(ctx, initial = server) { updated ->
            NetworkStreamProxy.invalidateServerHandles(updated.id)
            NetworkServerStore.upsertAsync(ctx, updated) { list ->
                if (!isAdded || _binding == null) return@upsertAsync
                savedServers = list
                if (activeServer?.id == updated.id) {
                    activeServer = updated
                    loadDirectory(updated, currentPath)
                } else {
                    renderCurrentView()
                }
            }
        }
    }

    override fun onDeleteSavedServer(server: NetworkServer) {
        showSettingsConfirmationDialog(
            title = getString(R.string.network_delete_server),
            message = getString(R.string.network_delete_confirm_message, server.displayTitle()),
            confirmText = getString(R.string.network_delete_server),
        ) {
            val ctx = context ?: return@showSettingsConfirmationDialog
            NetworkStreamProxy.invalidateServerHandles(server.id)
            NetworkServerStore.removeAsync(ctx, server.id) { remaining ->
                if (!isAdded || _binding == null) return@removeAsync
                savedServers = remaining
                if (activeServer?.id == server.id) {
                    closeActiveServer()
                } else {
                    renderCurrentView()
                    focusFirstPaneTarget()
                }
            }
        }
    }

    override fun onAddDiscoveredServer(discovered: DiscoveredLanServer) {
        val ctx = context ?: return
        val prefill = NetworkServer(
            name = discovered.serviceName,
            protocol = discovered.protocol,
            host = discovered.host,
            port = discovered.port.takeIf { it != discovered.protocol.defaultPort },
            useHttps = discovered.useHttps,
            createdAtMs = 0L,
        )
        NetworkServerDialog.show(ctx, initial = prefill) { created ->
            NetworkServerStore.upsertAsync(ctx, created) { list ->
                if (!isAdded || _binding == null) return@upsertAsync
                savedServers = list
                renderCurrentView()
            }
        }
    }

    override fun onOpenRemoteEntry(entry: NetworkEntry) {
        val server = activeServer ?: return
        if (entry.isDirectory) {
            loadDirectory(server, entry.path)
            return
        }
        val host = activity as? MainActivity ?: return
        if (!NetworkRepository.isPlayableMediaEntry(entry)) {
            Toast.makeText(host, R.string.network_unsupported_file, Toast.LENGTH_SHORT).show()
            return
        }
        val sidecarSubs = NetworkRepository.findMatchingSidecarSubtitles(entry, rawEntries)
        val queuedFollowing = buildNetworkAutoNextUrls(host, server, entry)
        ShellPlaybackLauncher.launchNetworkFile(
            context = host,
            server = server,
            entry = entry,
            sidecarSubtitles = sidecarSubs,
            queuedFollowingUrls = queuedFollowing,
        ) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    private fun buildNetworkAutoNextUrls(
        host: MainActivity,
        server: NetworkServer,
        selected: NetworkEntry,
    ): ArrayList<String> {
        val autoNextEnabled = PreferenceManager.getDefaultSharedPreferences(host)
            .getBoolean(PREF_LOCAL_AUTO_NEXT, true)
        if (!autoNextEnabled) return arrayListOf()
        val selectedExt = selected.extensionLower()
        val isVideoFamily = selectedExt in Utils.VIDEO_EXTENSIONS
        val isAudioFamily = selectedExt in Utils.AUDIO_EXTENSIONS
        if (!isVideoFamily && !isAudioFamily) return arrayListOf()

        val ordered = NetworkRepository.filterAndSort(rawEntries, filterMode, sortMode)
            .filter { candidate ->
                !candidate.isDirectory && if (isVideoFamily) {
                    candidate.extensionLower() in Utils.VIDEO_EXTENSIONS
                } else {
                    candidate.extensionLower() in Utils.AUDIO_EXTENSIONS
                }
            }
        val startIdx = ordered.indexOfFirst { it.path == selected.path }
        if (startIdx < 0 || startIdx >= ordered.lastIndex) return arrayListOf()

        val queued = ArrayList<String>()
        val limit = (startIdx + 1 + MAX_NETWORK_QUEUE_FOLLOWING).coerceAtMost(ordered.size)
        for (i in (startIdx + 1) until limit) {
            val nextEntry = ordered[i]
            val nextSubs = NetworkRepository.findMatchingSidecarSubtitles(nextEntry, rawEntries)
                .map { sub -> NetworkStreamProxy.registerFile(server, sub.path, sub.name) }
            queued.add(
                NetworkStreamProxy.registerFile(
                    server = server,
                    relativePath = nextEntry.path,
                    fileName = nextEntry.name,
                    sidecarSubUrls = nextSubs,
                ),
            )
        }
        return queued
    }

    override fun onLeftFromRow() {
        (activity as? MainActivity)?.returnFocusToRail()
    }

    override fun onRowFocused() {
        (activity as? MainActivity)?.notifyPaneFocused()
    }

    private fun bindControls() {
        binding.shellNetworkAddBtn.setOnClickListener { openAddServerDialog() }
        binding.shellNetworkScanBtn.setOnClickListener { toggleLanScan() }
        binding.shellNetworkServersBtn.setOnClickListener { closeActiveServer() }
        binding.shellNetworkUpBtn.setOnClickListener {
            val server = activeServer ?: return@setOnClickListener
            if (currentPath.isNotEmpty()) {
                loadDirectory(server, NetworkModels.parentRelativePath(currentPath))
            }
        }
        binding.shellNetworkSortBtn.setOnClickListener { cycleSortMode() }
        binding.shellNetworkFilterBtn.setOnClickListener { cycleFilterMode() }
        binding.shellNetworkRefreshBtn.setOnClickListener {
            activeServer?.let { loadDirectory(it, currentPath) }
        }
        val leftEdgeViews = listOf(
            binding.shellNetworkAddBtn,
            binding.shellNetworkServersBtn,
            binding.shellNetworkStatusPrimaryBtn,
        )
        leftEdgeViews.forEach { chip ->
            chip.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    (activity as? MainActivity)?.returnFocusToRail()
                    true
                } else {
                    false
                }
            }
        }
        listOf(
            binding.shellNetworkAddBtn,
            binding.shellNetworkScanBtn,
            binding.shellNetworkServersBtn,
            binding.shellNetworkUpBtn,
            binding.shellNetworkSortBtn,
            binding.shellNetworkFilterBtn,
            binding.shellNetworkRefreshBtn,
            binding.shellNetworkStatusPrimaryBtn,
            binding.shellNetworkStatusSecondaryBtn,
        ).forEach { chip ->
            chip.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
            }
        }
        updateSortAndFilterChipLabels()
    }

    private fun openAddServerDialog() {
        val ctx = context ?: return
        NetworkServerDialog.show(ctx, initial = null) { created ->
            NetworkServerStore.upsertAsync(ctx, created) { list ->
                if (!isAdded || _binding == null) return@upsertAsync
                savedServers = list
                renderCurrentView()
            }
        }
    }

    private fun toggleLanScan() {
        val manager = discoveryManager ?: return
        if (manager.isScanning()) {
            stopLanScan()
        } else {
            val started = manager.startScan()
            if (!started) {
                Toast.makeText(requireContext(), R.string.network_error_title, Toast.LENGTH_SHORT).show()
            }
            updateScanChip()
        }
    }

    private fun stopLanScan() {
        discoveryManager?.stopScan()
        if (_binding != null) updateScanChip()
    }

    private fun updateScanChip() {
        val scanning = discoveryManager?.isScanning() == true
        val labelRes = if (scanning) R.string.network_scanning_lan else R.string.network_scan_lan
        binding.shellNetworkScanBtn.setText(labelRes)
        if (activeServer == null && binding.shellNetworkStatusSecondaryBtn.isVisible) {
            binding.shellNetworkStatusSecondaryBtn.setText(labelRes)
        }
        val color = if (scanning) {
            resolveAttrOrColor(requireContext(), R.attr.mpvAccentHot, R.color.tv_purple_hot)
        } else {
            resolveAttrOrColor(requireContext(), R.attr.mpvTextDim, R.color.tv_text_dim)
        }
        binding.shellNetworkScanBtn.setTextColor(color)
        binding.shellNetworkScanBtn.isActivated = scanning
    }

    private fun reloadServers() {
        val ctx = context ?: return
        NetworkServerStore.loadAllAsync(ctx) { list ->
            if (!isAdded || _binding == null) return@loadAllAsync
            savedServers = list
            if (activeServer == null) renderCurrentView()
        }
    }

    private fun loadDirectory(server: NetworkServer, path: String) {
        val gen = ++loadGeneration
        currentPath = NetworkModels.normalizeRelativePath(path)
        isLoading = true
        lastError = null
        syncBrowserStateToHost()
        renderCurrentView()

        NetworkRepository.listDirectoryAsync(
            server = server,
            relativePath = currentPath,
            onSuccess = { entries ->
                if (!isAdded || _binding == null || gen != loadGeneration) return@listDirectoryAsync
                isLoading = false
                rawEntries = entries
                lastError = null
                renderCurrentView()
                binding.shellNetworkList.scrollToPosition(0)
                if (binding.shellNetworkList.isVisible && adapter.itemCount > 0) {
                    focusFirstListRow(binding, deferAfterLayout = true)
                } else {
                    focusFirstPaneTarget()
                }
            },
            onError = { message ->
                if (!isAdded || _binding == null || gen != loadGeneration) return@listDirectoryAsync
                isLoading = false
                rawEntries = emptyList()
                lastError = message
                renderCurrentView()
                focusFirstPaneTarget()
            },
        )
    }

    private fun closeActiveServer() {
        loadGeneration++
        activeServer = null
        currentPath = ""
        rawEntries = emptyList()
        isLoading = false
        lastError = null
        syncBrowserStateToHost()
        renderCurrentView()
        binding.shellNetworkList.scrollToPosition(0)
        if (binding.shellNetworkList.isVisible && adapter.itemCount > 0) {
            focusFirstListRow(binding, deferAfterLayout = true)
        } else {
            focusFirstPaneTarget()
        }
    }

    private fun cycleSortMode() {
        sortMode = sortMode.next()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putString(PREF_NETWORK_SORT_MODE, sortMode.prefValue)
            .apply()
        updateSortAndFilterChipLabels()
        renderCurrentView()
    }

    private fun cycleFilterMode() {
        filterMode = filterMode.next()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putString(PREF_NETWORK_FILTER_MODE, filterMode.prefValue)
            .apply()
        updateSortAndFilterChipLabels()
        renderCurrentView()
    }

    private fun updateSortAndFilterChipLabels() {
        val ctx = requireContext()
        val sortLabelRes = when (sortMode) {
            StorageSortMode.NAME_ASC -> R.string.shell_sort_name
            StorageSortMode.DATE_DESC -> R.string.shell_sort_date
            StorageSortMode.SIZE_DESC -> R.string.shell_sort_size
        }
        binding.shellNetworkSortBtn.setText(sortLabelRes)
        binding.shellNetworkFilterBtn.setText(filterMode.labelRes())
        val filterActive = filterMode != StorageFilterMode.ALL
        binding.shellNetworkFilterBtn.isActivated = filterActive
        binding.shellNetworkFilterBtn.setTextColor(
            if (filterActive) {
                resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
            } else {
                resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
            },
        )
    }

    private fun renderCurrentView() {
        val server = activeServer
        val browsing = server != null
        binding.shellNetworkAddBtn.isVisible = !browsing
        binding.shellNetworkScanBtn.isVisible = !browsing
        binding.shellNetworkServersBtn.isVisible = browsing
        binding.shellNetworkUpBtn.isVisible = browsing && currentPath.isNotEmpty()
        binding.shellNetworkSortBtn.isVisible = browsing
        binding.shellNetworkFilterBtn.isVisible = browsing
        binding.shellNetworkRefreshBtn.isVisible = browsing

        if (server == null) {
            renderServerList()
        } else {
            renderBrowser(server)
        }
    }

    private fun renderServerList() {
        binding.shellNetworkTitle.setText(R.string.shell_nav_network)
        binding.shellNetworkSubtitle.setText(R.string.shell_network_subtitle)
        binding.shellNetworkLoadingState.isVisible = false

        val savedHostKeys = savedServers.map { "${it.protocol.wireValue}|${it.host}|${it.effectivePort()}" }.toSet()
        val rows = buildList {
            savedServers.forEach { add(NetworkListRow.SavedServer(it)) }
            discoveredServers
                .filterNot { it.stableKey in savedHostKeys }
                .forEach { add(NetworkListRow.DiscoveredServer(it)) }
        }
        if (rows.isEmpty()) {
            binding.shellNetworkList.isVisible = false
            binding.shellNetworkStatusCard.isVisible = true
            binding.shellNetworkStatusTitle.setText(R.string.network_empty_title)
            binding.shellNetworkStatusBody.setText(R.string.network_empty_body)
            binding.shellNetworkStatusPrimaryBtn.setText(R.string.network_add_server)
            binding.shellNetworkStatusPrimaryBtn.setOnClickListener { openAddServerDialog() }
            val scanLabel = if (discoveryManager?.isScanning() == true) {
                R.string.network_scanning_lan
            } else {
                R.string.network_scan_lan
            }
            binding.shellNetworkStatusSecondaryBtn.isVisible = true
            binding.shellNetworkStatusSecondaryBtn.setText(scanLabel)
            binding.shellNetworkStatusSecondaryBtn.setOnClickListener { toggleLanScan() }
        } else {
            binding.shellNetworkStatusCard.isVisible = false
            binding.shellNetworkList.isVisible = true
            adapter.submit(rows)
        }
    }

    private fun renderBrowser(server: NetworkServer) {
        binding.shellNetworkTitle.text = server.displayTitle()
        binding.shellNetworkSubtitle.text = if (currentPath.isEmpty()) {
            server.subtitleSummary()
        } else {
            "/$currentPath"
        }
        if (isLoading) {
            binding.shellNetworkList.isVisible = false
            binding.shellNetworkStatusCard.isVisible = false
            binding.shellNetworkLoadingState.isVisible = true
            return
        }
        binding.shellNetworkLoadingState.isVisible = false
        val err = lastError
        if (err != null) {
            binding.shellNetworkList.isVisible = false
            binding.shellNetworkStatusCard.isVisible = true
            binding.shellNetworkStatusTitle.setText(R.string.network_error_title)
            binding.shellNetworkStatusBody.text = err
            binding.shellNetworkStatusPrimaryBtn.setText(R.string.network_retry)
            binding.shellNetworkStatusPrimaryBtn.setOnClickListener { loadDirectory(server, currentPath) }
            binding.shellNetworkStatusSecondaryBtn.isVisible = true
            binding.shellNetworkStatusSecondaryBtn.setText(R.string.network_edit_server)
            binding.shellNetworkStatusSecondaryBtn.setOnClickListener { onEditSavedServer(server) }
            return
        }
        val visible = NetworkRepository.filterAndSort(rawEntries, filterMode, sortMode)
        if (visible.isEmpty()) {
            binding.shellNetworkList.isVisible = false
            binding.shellNetworkStatusCard.isVisible = true
            binding.shellNetworkStatusTitle.setText(R.string.network_folder_empty_title)
            binding.shellNetworkStatusBody.setText(R.string.network_folder_empty_body)
            binding.shellNetworkStatusPrimaryBtn.setText(R.string.network_refresh)
            binding.shellNetworkStatusPrimaryBtn.setOnClickListener { loadDirectory(server, currentPath) }
            binding.shellNetworkStatusSecondaryBtn.isVisible = currentPath.isNotEmpty()
            binding.shellNetworkStatusSecondaryBtn.setText(R.string.network_folder_up)
            binding.shellNetworkStatusSecondaryBtn.setOnClickListener { handleBackAction() }
        } else {
            binding.shellNetworkStatusCard.isVisible = false
            binding.shellNetworkList.isVisible = true
            adapter.submit(visible.map { NetworkListRow.RemoteEntry(it) })
        }
    }

    private fun syncBrowserStateToHost() {
        val active = activeServer != null
        val depth = if (!active || currentPath.isEmpty()) 0 else currentPath.split('/').size
        (activity as? MainActivity)?.updateNetworkBrowserState(active = active, depth = depth)
    }

    private fun applyCompactMode(compact: Boolean) {
        val b = _binding ?: return
        val ctx = requireContext()
        val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(ctx)
        val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(ctx)
        val botPad = (if (compact) COMPACT_V_PAD_DP else FULL_BOT_PAD_DP).dpToPx(ctx)
        b.shellNetworkRoot.setPadding(hPad, topPad, hPad, botPad)
        b.shellNetworkHeaderRow.orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val titleLp = b.shellNetworkTitleGroup.layoutParams as LinearLayout.LayoutParams
        val scrollLp = b.shellNetworkControlsScroll.layoutParams as LinearLayout.LayoutParams
        if (compact) {
            titleLp.width = LinearLayout.LayoutParams.MATCH_PARENT
            titleLp.weight = 0f
            scrollLp.width = LinearLayout.LayoutParams.MATCH_PARENT
            scrollLp.marginStart = 0
            scrollLp.topMargin = COMPACT_CONTROLS_TOP_DP.dpToPx(ctx)
        } else {
            titleLp.width = 0
            titleLp.weight = 1f
            scrollLp.width = LinearLayout.LayoutParams.WRAP_CONTENT
            scrollLp.marginStart = FULL_CONTROLS_START_DP.dpToPx(ctx)
            scrollLp.topMargin = 0
        }
        b.shellNetworkTitleGroup.layoutParams = titleLp
        b.shellNetworkControlsScroll.layoutParams = scrollLp
    }

    companion object {
        private const val PREF_NETWORK_SORT_MODE = "network_file_sort_mode"
        private const val PREF_NETWORK_FILTER_MODE = "network_file_filter_mode"
        private const val FULL_H_PAD_DP = 24
        private const val FULL_TOP_PAD_DP = 22
        private const val FULL_BOT_PAD_DP = 18
        private const val COMPACT_H_PAD_DP = 12
        private const val COMPACT_V_PAD_DP = 12
        private const val COMPACT_CONTROLS_TOP_DP = 10
        private const val FULL_CONTROLS_START_DP = 16
        private const val MAX_NETWORK_QUEUE_FOLLOWING = 64
    }
}
