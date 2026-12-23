package app.mpvnova.player

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.marginTop
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import app.mpvnova.player.databinding.ShellPaneNetworkBinding
import app.mpvnova.player.network.DiscoveredLanServer
import app.mpvnova.player.network.LanDiscoveryManager
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkProtocol
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import app.mpvnova.player.network.NetworkServerDialog
import app.mpvnova.player.network.NetworkServerReorderDialog
import app.mpvnova.player.network.NetworkServerStore
import app.mpvnova.player.network.NetworkStreamProxy
import app.mpvnova.player.network.SshHostKeyStore
import app.mpvnova.player.preferences.SettingsChoiceItem
import app.mpvnova.player.preferences.bindHorizontalScrollbar
import app.mpvnova.player.preferences.showSettingsChoiceDialog
import app.mpvnova.player.preferences.showSettingsConfirmationDialog
import org.json.JSONException
import org.json.JSONObject

@Suppress("TooManyFunctions", "LargeClass")
internal class ShellPaneNetworkFragment :
    Fragment(R.layout.shell_pane_network),
    ShellFocusablePane,
    NetworkListCallbacks {
    private var _binding: ShellPaneNetworkBinding? = null
    private val binding: ShellPaneNetworkBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: ShellNetworkListAdapter
    private var discoveryManager: LanDiscoveryManager? = null
    private var activeServerDialog: AlertDialog? = null

    private var savedServers: List<NetworkServer> = emptyList()
    private var pinnedFolders: List<PinnedNetworkFolder> = emptyList()
    private var discoveredServers: List<DiscoveredLanServer> = emptyList()
    private var activeServer: NetworkServer? = null
    private var pendingRestoreServerId: String? = null
    private var pendingRestorePath: String = ""
    private var currentPath: String = ""
    private val folderLabels = mutableMapOf<String, String>()
    private var rawEntries: List<NetworkEntry> = emptyList()
    private val dirCache = object : LinkedHashMap<String, List<NetworkEntry>>(MAX_CACHED_DIRS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<NetworkEntry>>): Boolean =
            size > MAX_CACHED_DIRS
    }
    private data class FolderAnchor(val path: String, val offset: Int)
    private val folderAnchors = HashMap<String, FolderAnchor>()
    private var sortMode: StorageSortMode = StorageSortMode.NAME_ASC
    private val browserPrefs
        get() = requireContext().getSharedPreferences("network_browser", android.content.Context.MODE_PRIVATE)
    private var filterMode: StorageFilterMode = StorageFilterMode.ALL
    private var searchQuery: String = ""
    private var searchBar: ShellInlineSearchBar? = null
    private var headerReturnPath: String? = null
    private var lastFocusedPinnedIndex: Int = 0
    private var loadGeneration: Int = 0
    private var reorderGeneration: Int = 0
    private var isLoading: Boolean = false
    private var showLoadingSpinner: Boolean = false
    private var isLaunching: Boolean = false
    private var serversLoadedOnce: Boolean = false
    private var pendingInitialFocus: Boolean = false
    private var railReturnTarget: NetworkRailReturnTarget = NetworkRailReturnTarget.LIST
    private var lastError: String? = null
    private var lastRenderedWatchedVersion: Long = -1L
    private val showLoadingRunnable = Runnable {
        if (!isAdded || _binding == null || !isLoading) return@Runnable
        parkFocusInBody()
        showLoadingSpinner = true
        renderCurrentView()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        sortMode = StorageSortMode.fromPrefValue(prefs.getString(PREF_NETWORK_SORT_MODE, null))
        filterMode = StorageFilterMode.fromPrefValueOrDefault(prefs.getString(PREF_NETWORK_FILTER_MODE, null))
        pendingRestoreServerId = savedInstanceState?.getString(STATE_ACTIVE_SERVER_ID)
        pendingRestorePath = savedInstanceState?.getString(STATE_CURRENT_PATH).orEmpty()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_SERVER_ID, activeServer?.id ?: pendingRestoreServerId)
        outState.putString(STATE_CURRENT_PATH, if (activeServer != null) currentPath else pendingRestorePath)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneNetworkBinding.bind(view)
        adapter = ShellNetworkListAdapter(this)
        configureNetworkRecycler(requireContext(), binding, adapter)
        bindHorizontalScrollbar(
            binding.shellNetworkControlsScroll,
            binding.shellNetworkScrollbarTrack,
            binding.shellNetworkScrollbarThumb,
            collapseWhenHidden = true,
        )
        bindHorizontalScrollbar(
            binding.shellNetworkPinnedScroll,
            binding.shellNetworkPinnedScrollbarTrack,
            binding.shellNetworkPinnedScrollbarThumb,
            collapseWhenHidden = true,
        )
        binding.shellNetworkBody.setOnKeyListener { _, keyCode, event ->
            handleNetworkBodyKey(keyCode, event, ::releaseBodyFocus, ::onLeftFromRow, ::onUpFromFirstRow)
        }
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(binding.shellNetworkList, thumb)
        }
        discoveryManager = LanDiscoveryManager(
            context = requireContext(),
            onServersChanged = ::handleDiscoveredServersChanged,
            onScanFinished = ::handleLanScanFinished,
        )
        bindControls()
        applyShellTextTreatment(binding.root)
        applyCompactMode((activity as? MainActivity)?.isCompactLayout() == true)
        syncBrowserStateToHost()
        WatchedStatusStore.ensureLoadedAsync(requireContext()) {
            if (isAdded && _binding != null && activeServer != null) {
                renderIfWatchedVersionChanged()
            }
        }
        PinnedFoldersStore.loadNetworkAsync(requireContext()) { loadedPins ->
            if (!isAdded || _binding == null) return@loadNetworkAsync
            pinnedFolders = loadedPins
            refreshPinnedChips()
        }
        reloadServers()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            railReturnTarget = NetworkRailReturnTarget.LIST
            searchBar?.hideKeyboard()
            stopLanScan()
        } else if (_binding != null) {
            isLaunching = false
            syncBrowserStateToHost()
            WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = false) {
                if (isAdded && _binding != null && activeServer != null) {
                    renderIfWatchedVersionChanged()
                }
            }
            if (activeServer == null) reloadServers()
        }
    }

    override fun onResume() {
        super.onResume()
        isLaunching = false
        val b = _binding ?: return
        if (!isHidden) {
            WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = false) {
                if (isAdded && _binding != null && activeServer != null) {
                    renderIfWatchedVersionChanged()
                }
            }
        }
        if (!canFocusPane()) return
        val act = activity as? MainActivity ?: return
        if (act.currentFocus == null) {
            b.shellNetworkList.post {
                if (canFocusPane() && activity?.currentFocus == null) {
                    focusFirstPaneTarget()
                }
            }
        }
    }

    override fun onPause() {
        searchBar?.hideKeyboard()
        super.onPause()
    }

    override fun onStop() {
        stopLanScan()
        super.onStop()
    }

    private fun renderIfWatchedVersionChanged() {
        val version = WatchedStatusStore.version()
        if (version == lastRenderedWatchedVersion) return
        lastRenderedWatchedVersion = version
        renderCurrentView()
    }

    private fun handleDiscoveredServersChanged(found: List<DiscoveredLanServer>) {
        if (!isAdded || _binding == null) return
        val hadList = binding.shellNetworkList.isVisible
        discoveredServers = found
        if (activeServer == null) {
            renderCurrentView()
            if (!hadList && binding.shellNetworkList.isVisible && canFocusPane()) {
                focusFirstListRow(binding, deferAfterLayout = true)
            }
        }
    }

    private fun handleLanScanFinished(count: Int) {
        if (!isAdded || _binding == null) return
        updateScanChip()
        if (!isHidden) showLanScanToast(requireContext(), count)
    }

    override fun onDestroyView() {
        searchBar?.hideKeyboard()
        searchBar = null
        _binding?.root?.removeCallbacks(showLoadingRunnable)
        val dialogToDismiss = activeServerDialog
        activeServerDialog = null
        dialogToDismiss?.dismiss()
        discoveryManager?.release()
        discoveryManager = null
        resetSettingsScrollbarThumb()
        _binding = null
        super.onDestroyView()
    }

    private fun canFocusPane(): Boolean {
        val host = activity as? MainActivity ?: return false
        val root = _binding?.root ?: return false
        return isAdded && !isHidden && root.isVisible && host.isSettingsPaneFocused
    }

    private fun parkFocusInBody() {
        val b = _binding ?: return
        if (!canFocusPane()) return
        b.shellNetworkBody.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        b.shellNetworkBody.requestFocus()
    }

    private fun releaseBodyFocus() {
        _binding?.shellNetworkBody?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    }

    override fun focusFirstPaneTarget(): Boolean {
        val b = _binding ?: return false
        releaseBodyFocus()
        val returnTarget = railReturnTarget
        railReturnTarget = NetworkRailReturnTarget.LIST
        if (returnTarget == NetworkRailReturnTarget.HEADER) {
            firstVisibleNetworkHeaderChip(b)?.let { chip ->
                pendingInitialFocus = false
                return chip.requestFocus()
            }
        }
        if (
            returnTarget == NetworkRailReturnTarget.PIN &&
            activeServer == null &&
            b.shellNetworkPinnedScroll.isVisible &&
            b.shellNetworkPinnedRow.childCount > 0
        ) {
            pendingInitialFocus = false
            return b.shellNetworkPinnedRow.getChildAt(0).requestFocus()
        }
        return when {
            b.shellNetworkList.isVisible && adapter.itemCount > 0 -> {
                pendingInitialFocus = false
                focusFirstListRow(b)
            }
            b.shellNetworkStatusCard.isVisible -> {
                pendingInitialFocus = false
                b.shellNetworkStatusPrimaryBtn.requestFocus()
            }
            else -> {
                if (!serversLoadedOnce && activeServer == null) {
                    pendingInitialFocus = true
                }
                (if (activeServer == null) b.shellNetworkAddBtn else b.shellNetworkServersBtn).requestFocus()
            }
        }
    }

    private fun focusListRowAt(
        b: ShellPaneNetworkBinding,
        position: Int = 0,
        deferAfterLayout: Boolean = false,
    ): Boolean = focusNetworkListRowAt(
        list = b.shellNetworkList,
        adapterCount = { adapter.itemCount },
        position = position,
        deferAfterLayout = deferAfterLayout,
        canFocus = ::canFocusPane,
        releaseBodyFocus = ::releaseBodyFocus,
    )

    private fun focusFirstListRow(b: ShellPaneNetworkBinding, deferAfterLayout: Boolean = false): Boolean =
        focusListRowAt(b, position = 0, deferAfterLayout = deferAfterLayout)

    override fun onCompactModeChanged(compact: Boolean) {
        applyCompactMode(compact)
    }

    fun handleBackAction(): Boolean {
        val server = activeServer ?: return false
        if (clearActiveSearchIfAny()) {
            return true
        }
        if (currentPath.isNotEmpty()) {
            val parent = NetworkModels.parentRelativePath(currentPath)
            loadDirectory(server, parent)
            return true
        }
        closeActiveServer()
        return true
    }

    private fun clearActiveSearchIfAny(): Boolean {
        val bar = searchBar
        val wasOpen = bar?.isOpen == true
        if (!wasOpen && searchQuery.isEmpty()) return false
        val b = _binding
        val restoreFromSearchOrCard = b != null && (
            b.shellNetworkSearchBar.findFocus() != null ||
                b.shellNetworkStatusCard.findFocus() != null
            )
        val restoreBodyFocus = b != null && b.shellNetworkBody.findFocus() != null
        val shouldRestoreFocus = (restoreFromSearchOrCard || restoreBodyFocus) && canFocusPane()
        if (shouldRestoreFocus) parkFocusInBody()
        bar?.close(clearQuery = true, notifyQueryChange = false)
        searchQuery = ""
        updateSortAndFilterChipLabels()
        renderCurrentView()
        if (shouldRestoreFocus && canFocusPane()) {
            focusListOrPaneDeferred()
        } else {
            releaseBodyFocus()
        }
        return true
    }

    override fun onOpenSavedServer(server: NetworkServer) {
        val path = browserPrefs.getString("path:${server.id}", null).orEmpty()
        openServer(server, path, restoring = true)
    }

    private fun openServer(
        server: NetworkServer,
        path: String,
        restoring: Boolean = false,
        label: String? = null,
        rememberPath: Boolean = true,
    ) {
        if (isLoading) return
        stopLanScan()
        NetworkServerStore.touchLastUsedAsync(requireContext(), server.id)
        dirCache.clear()
        folderAnchors.clear()
        searchBar?.close(clearQuery = true, notifyQueryChange = false)
        searchQuery = ""
        activeServer = server
        folderLabels.clear()
        val normalizedPath = NetworkModels.normalizeRelativePath(path)
        if (restoring && normalizedPath == browserPrefs.getString("path:${server.id}", null)) {
            restoreFolderLabels(browserPrefs, server.id, normalizedPath, folderLabels)
        }
        label?.takeIf { it.isNotBlank() }?.let { folderLabels[normalizedPath] = it }
        val legacy = PreferenceManager.getDefaultSharedPreferences(requireContext())
            .getString(PREF_NETWORK_SORT_MODE, null)
        sortMode = StorageSortMode.fromPrefValue(browserPrefs.getString("sort:${server.id}", legacy))
        updateSortAndFilterChipLabels()
        currentPath = normalizedPath
        lastError = null
        syncBrowserStateToHost()
        loadDirectory(server, normalizedPath, restoring = restoring, rememberPath = rememberPath)
    }

    override fun onEditSavedServer(server: NetworkServer) {
        val ctx = context ?: return
        activeServerDialog?.dismiss()
        activeServerDialog = NetworkServerDialog.show(ctx, initial = server) { updated ->
            NetworkServerStore.upsertAsync(ctx, updated) { list ->
                if (!isAdded || _binding == null) return@upsertAsync
                savedServers = list ?: return@upsertAsync showServerSaveError()
                NetworkStreamProxy.invalidateServerHandles(updated.id)
                val changed = !server.hasSameConnection(updated)
                if (changed) {
                    browserPrefs.edit()
                        .remove("path:${updated.id}")
                        .remove("label:${updated.id}")
                        .remove("labels:${updated.id}")
                        .apply()
                    if (activeServer?.id == updated.id) folderLabels.clear()
                }
                if (activeServer?.id == updated.id) {
                    dirCache.clear()
                    activeServer = updated
                    loadDirectory(updated, if (changed) "" else currentPath, forceRefresh = true)
                } else {
                    renderCurrentView()
                    if (canFocusPane()) focusListOrPaneDeferred()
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
            NetworkServerStore.removeAsync(ctx, server.id) { remaining ->
                if (!isAdded || _binding == null) return@removeAsync
                savedServers = remaining ?: return@removeAsync showServerSaveError()
                clearDeletedServer(ctx, server)
                if (activeServer?.id == server.id) {
                    closeActiveServer()
                } else {
                    parkFocusInBody()
                    renderCurrentView()
                    if (canFocusPane()) focusListOrPaneDeferred() else releaseBodyFocus()
                }
            }
        }
    }

    private fun showServerSaveError() {
        Toast.makeText(requireContext(), R.string.network_save_failed, Toast.LENGTH_LONG).show()
    }

    private fun clearDeletedServer(ctx: android.content.Context, server: NetworkServer) {
        browserPrefs.edit()
            .remove("path:${server.id}")
            .remove("label:${server.id}")
            .remove("labels:${server.id}")
            .remove("sort:${server.id}")
            .apply()
        NetworkStreamProxy.invalidateServerHandles(server.id)
        if (server.protocol == NetworkProtocol.SFTP) {
            val host = server.host
            val port = server.effectivePort()
            NetworkRepository.runBackground {
                SshHostKeyStore.clearHostKey(host, port)
            }
        }
        PinnedFoldersStore.removeNetworkPinsForServerAsync(ctx, server.id) { updatedPins ->
            if (isAdded && _binding != null) {
                pinnedFolders = updatedPins
                refreshPinnedChips()
            }
        }
    }

    override fun onAddDiscoveredServer(discovered: DiscoveredLanServer) {
        val ctx = context ?: return
        activeServerDialog?.dismiss()
        activeServerDialog = NetworkServerDialog.show(ctx, initial = prefillFromDiscovered(discovered)) { created ->
            NetworkServerStore.upsertAsync(ctx, created) { list ->
                if (!isAdded || _binding == null) return@upsertAsync
                savedServers = list ?: return@upsertAsync showServerSaveError()
                renderCurrentView()
                if (canFocusPane()) focusListOrPaneDeferred()
            }
        }
    }

    override fun onOpenRemoteEntry(entry: NetworkEntry) {
        val server = activeServer ?: return
        if (entry.isDirectory) {
            if (!isLoading) {
                folderLabels[NetworkModels.normalizeRelativePath(entry.path)] = entry.name
                val lm = binding.shellNetworkList.layoutManager as? LinearLayoutManager
                val row = lm?.findViewByPosition(adapter.indexOfRemotePath(entry.path))
                val offset = if (row != null) lm.getDecoratedTop(row) - row.marginTop - lm.paddingTop else 0
                folderAnchors[currentPath] = FolderAnchor(entry.path, offset)
                loadDirectory(server, entry.path)
            }
            return
        }
        launchRemoteFile(server, entry)
    }

    override fun onLongClickRemoteEntry(entry: NetworkEntry) {
        val server = activeServer ?: return
        if (!entry.isDirectory) {
            showFileActions(server, entry)
            return
        }
        val ctx = context ?: return
        val cleanPath = NetworkModels.normalizeRelativePath(entry.path)
        val alreadyPinned = pinnedFolders.any { it.serverId == server.id && it.relativePath == cleanPath }
        val chipLabel = "${server.displayTitle()} / ${entry.name}"
        val titleRes = if (alreadyPinned) R.string.shell_unpin_folder_title else R.string.shell_pin_folder_title
        val msgRes = if (alreadyPinned) R.string.shell_unpin_folder_message else R.string.shell_pin_folder_message
        val actionRes = if (alreadyPinned) R.string.shell_unpin_action else R.string.shell_pin_action
        showSettingsConfirmationDialog(getString(titleRes), getString(msgRes, chipLabel), getString(actionRes)) {
            PinnedFoldersStore.toggleNetworkPinAsync(ctx, server.id, cleanPath, chipLabel) { _, updated ->
                if (!isAdded || _binding == null) return@toggleNetworkPinAsync
                pinnedFolders = updated
                refreshPinnedChips()
            }
        }
    }

    private fun showFileActions(server: NetworkServer, entry: NetworkEntry) {
        val status = resolveNetworkEntryWatchStatus(server, entry)
        val watched = status?.isWatched() == true
        val hasProgress = status?.isInProgress() == true || (status != null && status.positionMs > 0L)
        val options = buildList {
            add(
                SettingsChoiceItem(title = getString(R.string.shell_recent_play)) {
                    launchRemoteFile(server, entry)
                },
            )
            if (watched || hasProgress) {
                add(
                    SettingsChoiceItem(title = getString(R.string.shell_recent_play_from_start)) {
                        launchRemoteFile(server, entry, playFromStart = true)
                    },
                )
                val action = getString(
                    if (watched) R.string.network_mark_unwatched else R.string.network_clear_progress,
                )
                add(
                    SettingsChoiceItem(title = action) {
                        resetNetworkProgress(server, entry)
                    },
                )
            }
        }
        showSettingsChoiceDialog(entry.name, options)
    }

    private fun resetNetworkProgress(server: NetworkServer, entry: NetworkEntry) {
        val ctx = requireContext().applicationContext
        WatchedStatusStore.resetNetworkProgressAsync(ctx, server.id, entry.path) { success ->
            if (!success) Toast.makeText(ctx, R.string.network_reset_watch_failed, Toast.LENGTH_SHORT).show()
            if (_binding != null && activeServer?.id == server.id) renderIfWatchedVersionChanged()
        }
    }

    private fun launchRemoteFile(server: NetworkServer, entry: NetworkEntry, playFromStart: Boolean = false) {
        val host = activity as? MainActivity ?: return
        if (!NetworkRepository.isPlayableMediaEntry(entry)) {
            Toast.makeText(host, R.string.network_unsupported_file, Toast.LENGTH_SHORT).show()
            return
        }
        if (isLaunching) return
        isLaunching = true
        val entriesSnapshot = rawEntries
        val currentFilter = filterMode
        val currentSort = sortMode
        if (server.protocol == NetworkProtocol.JELLYFIN) {
            NetworkRepository.fetchJellyfinSubtitlesAsync(server, entry.path) { extraSubUrls ->
                val currentHost = activity as? MainActivity
                if (!isAdded || currentHost == null) {
                    isLaunching = false
                    return@fetchJellyfinSubtitlesAsync
                }
                launchNetworkRemoteFileAsync(
                    host = currentHost,
                    server = server,
                    entry = entry,
                    rawEntries = entriesSnapshot,
                    filterMode = currentFilter,
                    sortMode = currentSort,
                    playFromStart = playFromStart,
                    extraSubtitleUrls = extraSubUrls,
                    isStillActive = { isAdded && !currentHost.isFinishing && !currentHost.isDestroyed },
                    onFailed = { isLaunching = false },
                )
            }
            return
        }
        launchNetworkRemoteFileAsync(
            host = host,
            server = server,
            entry = entry,
            rawEntries = entriesSnapshot,
            filterMode = currentFilter,
            sortMode = currentSort,
            playFromStart = playFromStart,
            isStillActive = { isAdded && !host.isFinishing && !host.isDestroyed },
            onFailed = { isLaunching = false },
        )
    }

    override fun onLeftFromRow() {
        railReturnTarget = NetworkRailReturnTarget.LIST
        (activity as? MainActivity)?.returnFocusToRail()
    }

    override fun onUpFromFirstRow(): Boolean {
        val b = _binding ?: return false
        if (activeServer != null && searchBar?.isOpen == true && searchBar?.focusInput(showKeyboard = false) == true) {
            return true
        }
        if (focusPinnedChip(b)) return true
        val target = when {
            activeServer == null -> b.shellNetworkAddBtn
            b.shellNetworkSearchBtn.isVisible -> b.shellNetworkSearchBtn
            else -> b.shellNetworkServersBtn
        }
        return target.requestFocus()
    }

    override fun onRightFromEntry(entry: NetworkEntry): Boolean {
        val b = _binding ?: return false
        headerReturnPath = entry.path
        return b.shellNetworkServersBtn.requestFocus()
    }

    override fun onRowFocused() {
        headerReturnPath = null
        (activity as? MainActivity)?.notifyPaneFocused()
    }

    private fun jumpToRow(position: Int) {
        val b = _binding ?: return
        val list = b.shellNetworkList
        if (isLoading || !list.isVisible || position !in 0 until adapter.itemCount) return
        headerReturnPath = null
        releaseBodyFocus()
        val existing = list.findViewHolderForAdapterPosition(position)?.itemView
            ?.findViewById<View>(R.id.networkEntryRow)
        if (existing != null) {
            list.scrollToPosition(position)
            existing.requestFocus()
            return
        }
        list.scrollToPosition(position)
        list.post {
            if (_binding?.shellNetworkList !== list || !canFocusPane() || !list.isVisible) return@post
            list.findViewHolderForAdapterPosition(position)?.itemView
                ?.findViewById<View>(R.id.networkEntryRow)?.requestFocus()
        }
    }

    private fun bindControls() {
        binding.shellNetworkTopBtn.setOnClickListener { jumpToRow(0) }
        binding.shellNetworkBottomBtn.setOnClickListener { jumpToRow(adapter.itemCount - 1) }
        bindNetworkControlClicks(
            binding = binding,
            onAdd = ::openAddServerDialog,
            onScan = ::toggleLanScan,
            onReorder = ::openReorderServersDialog,
            onServers = ::closeActiveServer,
            onUp = {
                activeServer?.let { srv ->
                    if (currentPath.isNotEmpty()) loadDirectory(srv, NetworkModels.parentRelativePath(currentPath))
                }
            },
            onSort = ::cycleSortMode,
            onFilter = ::cycleFilterMode,
            onSearch = ::openOrToggleSearchBar,
            onRefresh = { activeServer?.let { loadDirectory(it, currentPath, forceRefresh = true) } },
        )
        searchBar = ShellInlineSearchBar(
            container = binding.shellNetworkSearchBar,
            icon = binding.shellNetworkSearchIcon,
            input = binding.shellNetworkSearchInput,
            clearButton = binding.shellNetworkSearchClearBtn,
            callbacks = object : ShellInlineSearchBar.Callbacks {
                override fun onQueryChanged(query: String) = setSearchQuery(query)
                override fun onLeftToRail() {
                    railReturnTarget = NetworkRailReturnTarget.LIST
                    (activity as? MainActivity)?.returnFocusToRail()
                }
                override fun onUp(): Boolean = binding.shellNetworkSearchBtn.requestFocus()
                override fun onDown(): Boolean = focusListOrStatusCard()
                override fun onFocused() {
                    (activity as? MainActivity)?.notifyPaneFocused()
                }
                override fun onVisibilityChanged(open: Boolean) {
                    updateSortAndFilterChipLabels()
                }
            },
        )
        bindHeaderNavigationListeners(
            binding = binding,
            onLeftFromHeader = {
                railReturnTarget = NetworkRailReturnTarget.HEADER
                (activity as? MainActivity)?.returnFocusToRail()
            },
            onLeftToRail = {
                railReturnTarget = NetworkRailReturnTarget.LIST
                (activity as? MainActivity)?.returnFocusToRail()
            },
            onDownFromHeader = ::focusBodyFromHeader,
            onUpFromStatusCard = ::onUpFromFirstRow,
            onFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
        )
        updateSortAndFilterChipLabels()
    }

    private fun focusBodyFromHeader(): Boolean {
        val b = _binding ?: return false
        val index = headerReturnPath?.let(adapter::indexOfRemotePath) ?: -1
        if (index >= 0 && b.shellNetworkList.isVisible) return focusListRowAt(b, index)
        if (activeServer != null && searchBar?.isOpen == true && searchBar?.focusInput(showKeyboard = false) == true) {
            return true
        }
        if (focusPinnedChip(b)) return true
        return focusListOrStatusCard()
    }

    private fun focusPinnedChip(b: ShellPaneNetworkBinding): Boolean {
        val row = b.shellNetworkPinnedRow
        if (activeServer != null || !b.shellNetworkPinnedScroll.isVisible || row.childCount == 0) return false
        val targetIndex = lastFocusedPinnedIndex.coerceIn(0, row.childCount - 1)
        return row.getChildAt(targetIndex).requestFocus()
    }

    private fun focusListOrStatusCard(): Boolean {
        val b = _binding ?: return false
        return when {
            b.shellNetworkList.isVisible && adapter.itemCount > 0 -> focusFirstListRow(b)
            b.shellNetworkStatusCard.isVisible -> b.shellNetworkStatusPrimaryBtn.requestFocus()
            else -> true
        }
    }

    private fun openPinnedNetworkFolder(pin: PinnedNetworkFolder) {
        val server = savedServers.firstOrNull { it.id == pin.serverId } ?: return
        openServer(server, pin.relativePath, label = pin.label.substringAfter(" / "), rememberPath = false)
    }

    private fun promptUnpinNetworkFolder(pin: PinnedNetworkFolder) {
        val ctx = context ?: return
        val row = binding.shellNetworkPinnedRow
        val focusedIndex = (0 until row.childCount).firstOrNull { row.getChildAt(it).hasFocus() }
        showSettingsConfirmationDialog(
            title = getString(R.string.shell_unpin_folder_title),
            message = getString(R.string.shell_unpin_folder_message, pin.label),
            confirmText = getString(R.string.shell_unpin_action),
        ) {
            PinnedFoldersStore.removeNetworkPinAsync(ctx, pin.serverId, pin.relativePath) { updated ->
                if (!isAdded || _binding == null) return@removeNetworkPinAsync
                pinnedFolders = updated
                refreshPinnedChips()
                if (canFocusPane()) {
                    val b = _binding ?: return@removeNetworkPinAsync
                    val count = b.shellNetworkPinnedRow.childCount
                    if (b.shellNetworkPinnedScroll.isVisible && count > 0) {
                        val nextIdx = (focusedIndex ?: 0).coerceIn(0, count - 1)
                        b.shellNetworkPinnedRow.getChildAt(nextIdx).requestFocus()
                    } else {
                        focusFirstPaneTarget()
                    }
                }
            }
        }
    }

    private fun refreshPinnedChips() {
        val b = _binding ?: return
        populateNetworkPinnedChips(
            ctx = requireContext(),
            binding = b,
            visible = activeServer == null,
            savedServers = savedServers,
            pinnedFolders = pinnedFolders,
            onOpenPin = ::openPinnedNetworkFolder,
            onUnpin = ::promptUnpinNetworkFolder,
            onLeftToRail = {
                railReturnTarget = NetworkRailReturnTarget.PIN
                (activity as? MainActivity)?.returnFocusToRail()
            },
            onUpToHeader = { b.shellNetworkAddBtn.requestFocus() },
            onDownToBody = ::focusListOrStatusCard,
            onFocused = { index ->
                lastFocusedPinnedIndex = index
                (activity as? MainActivity)?.notifyPaneFocused()
            },
        )
    }

    private fun focusListOrPaneDeferred() {
        val b = _binding ?: return
        if (b.shellNetworkList.isVisible && adapter.itemCount > 0) {
            focusFirstListRow(b, deferAfterLayout = true)
        } else {
            focusFirstPaneTarget()
        }
    }

    private fun openAddServerDialog() {
        val ctx = context ?: return
        activeServerDialog?.dismiss()
        activeServerDialog = NetworkServerDialog.show(ctx, initial = null) { created ->
            NetworkServerStore.upsertAsync(ctx, created) { list ->
                if (!isAdded || _binding == null) return@upsertAsync
                savedServers = list ?: return@upsertAsync showServerSaveError()
                renderCurrentView()
                if (canFocusPane()) focusListOrPaneDeferred()
            }
        }
    }

    private fun openReorderServersDialog() {
        val ctx = context ?: return
        if (savedServers.size < 2) return
        activeServerDialog?.dismiss()
        var reorderDialog: AlertDialog? = null
        reorderDialog = NetworkServerReorderDialog.show(
            context = ctx,
            servers = savedServers,
            onOrderChanged = { reordered ->
                if (!isAdded || _binding == null) return@show
                savedServers = reordered
                renderCurrentView()
                val gen = ++reorderGeneration
                NetworkServerStore.reorderAsync(ctx, reordered.map(NetworkServer::id)) { persisted ->
                    if (!isAdded || _binding == null || gen != reorderGeneration) return@reorderAsync
                    if (persisted == null) {
                        showServerSaveError()
                        reloadServers()
                    } else {
                        savedServers = persisted
                        if (activeServer == null) renderCurrentView()
                    }
                }
            },
            onDismissed = {
                if (activeServerDialog !== reorderDialog) return@show
                activeServerDialog = null
                val b = _binding ?: return@show
                if (canFocusPane()) {
                    if (b.shellNetworkReorderBtn.isVisible) {
                        b.shellNetworkReorderBtn.requestFocus()
                    } else {
                        focusFirstPaneTarget()
                    }
                }
            },
        )
        activeServerDialog = reorderDialog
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
        applyNetworkScanChip(
            ctx = requireContext(),
            binding = binding,
            scanning = discoveryManager?.isScanning() == true,
            isServerListVisible = activeServer == null,
        )
    }

    private fun reloadServers() {
        val ctx = context ?: return
        NetworkServerStore.loadAllAsync(ctx) { list ->
            if (!isAdded || _binding == null) return@loadAllAsync
            serversLoadedOnce = true
            savedServers = list
            val restoreId = pendingRestoreServerId
            if (restoreId != null && activeServer == null) {
                pendingRestoreServerId = null
                val restorePath = pendingRestorePath
                pendingRestorePath = ""
                val restored = list.firstOrNull { it.id == restoreId }
                if (restored != null) {
                    openServer(restored, restorePath, restoring = true)
                    return@loadAllAsync
                }
                syncBrowserStateToHost()
            }
            if (activeServer == null) {
                renderCurrentView()
                if (pendingInitialFocus && canFocusPane()) {
                    pendingInitialFocus = false
                    focusListOrPaneDeferred()
                }
            }
        }
    }

    private fun clearSearchSilently() {
        if (searchBar?.isOpen != true && searchQuery.isEmpty()) return
        searchBar?.close(clearQuery = true, notifyQueryChange = false)
        searchQuery = ""
        updateSortAndFilterChipLabels()
    }

    private fun loadDirectory(
        server: NetworkServer,
        path: String,
        forceRefresh: Boolean = false,
        restoring: Boolean = false,
        rememberPath: Boolean = true,
    ) {
        val gen = ++loadGeneration
        val normalized = NetworkModels.normalizeRelativePath(path)
        val resetSearch = normalized != currentPath || !forceRefresh
        headerReturnPath = null
        currentPath = normalized
        if (resetSearch) clearSearchSilently()
        binding.root.removeCallbacks(showLoadingRunnable)
        val cached = if (!forceRefresh) dirCache[normalized] else null
        if (cached != null) {
            applyLoadedDirectory(cached, rememberPath = rememberPath)
            return
        }
        isLoading = true
        showLoadingSpinner = false
        lastError = null
        syncBrowserStateToHost()
        binding.root.postDelayed(showLoadingRunnable, LOADING_INDICATOR_DELAY_MS)

        NetworkRepository.listDirectoryAsync(
            server = server,
            relativePath = normalized,
            onSuccess = { entries ->
                if (!isAdded || _binding == null || gen != loadGeneration) return@listDirectoryAsync
                binding.root.removeCallbacks(showLoadingRunnable)
                dirCache[normalized] = entries
                applyLoadedDirectory(entries, rememberPath = rememberPath)
            },
            onError = { message ->
                if (!isAdded || _binding == null || gen != loadGeneration) return@listDirectoryAsync
                binding.root.removeCallbacks(showLoadingRunnable)
                if (restoring && normalized.isNotEmpty() && !isServerUnreachableError(message)) {
                    loadDirectory(server, "")
                    return@listDirectoryAsync
                }
                isLoading = false
                showLoadingSpinner = false
                rawEntries = emptyList()
                lastError = message
                parkFocusInBody()
                renderCurrentView()
                if (canFocusPane()) focusFirstPaneTarget() else releaseBodyFocus()
            },
        )
    }

    private fun applyLoadedDirectory(entries: List<NetworkEntry>, rememberPath: Boolean = true) {
        if (rememberPath) {
            activeServer?.let { server ->
                saveRememberedDirectory(browserPrefs, server.id, currentPath, folderLabels)
            }
        }
        isLoading = false
        showLoadingSpinner = false
        rawEntries = entries
        lastError = null
        syncBrowserStateToHost()
        // Park focus right before mutating the list (same instant as Storage) so header chips never flash
        // and the previously clicked row stays highlighted until the new list is ready to swap in.
        parkFocusInBody()
        renderCurrentView()
        val anchor = folderAnchors.remove(currentPath)
        val targetFocusPos = anchor?.let { adapter.indexOfRemotePath(it.path) }?.takeIf { it >= 0 }
        val manager = binding.shellNetworkList.layoutManager as? LinearLayoutManager
        if (targetFocusPos != null && anchor != null) {
            manager?.scrollToPositionWithOffset(targetFocusPos, anchor.offset)
        } else {
            manager?.scrollToPositionWithOffset(0, 0)
        }
        binding.shellNetworkList.revealNativeScrollbar()
        if (canFocusPane()) {
            if (binding.shellNetworkList.isVisible && adapter.itemCount > 0) {
                focusListRowAt(binding, targetFocusPos ?: 0, deferAfterLayout = true)
            } else {
                focusFirstPaneTarget()
            }
        } else {
            releaseBodyFocus()
        }
    }

    private fun closeActiveServer() {
        loadGeneration++
        binding.root.removeCallbacks(showLoadingRunnable)
        parkFocusInBody()
        dirCache.clear()
        folderAnchors.clear()
        activeServer = null
        folderLabels.clear()
        currentPath = ""
        searchBar?.close(clearQuery = true, notifyQueryChange = false)
        searchQuery = ""
        rawEntries = emptyList()
        isLoading = false
        showLoadingSpinner = false
        lastError = null
        updateSortAndFilterChipLabels()
        syncBrowserStateToHost()
        renderCurrentView()
        binding.shellNetworkList.scrollToPosition(0)
        if (canFocusPane()) {
            focusListOrPaneDeferred()
        } else {
            releaseBodyFocus()
        }
    }

    private fun cycleSortMode() {
        val server = activeServer ?: return
        sortMode = sortMode.next()
        browserPrefs.edit().putString("sort:${server.id}", sortMode.prefValue).apply()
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

    private fun openOrToggleSearchBar() {
        if (activeServer == null) return
        val bar = searchBar ?: return
        if (bar.isOpen && searchQuery.isEmpty()) {
            bar.close(clearQuery = true, notifyQueryChange = true)
            return
        }
        bar.openAndFocus(showKeyboard = true)
    }

    private fun setSearchQuery(query: String) {
        if (searchQuery == query) return
        val restoreBodyFocus = canFocusPane() && binding.shellNetworkBody.findFocus() != null
        if (restoreBodyFocus) parkFocusInBody()
        searchQuery = query
        updateSortAndFilterChipLabels()
        renderCurrentView()
        if (restoreBodyFocus) {
            focusListOrPaneDeferred()
        } else {
            releaseBodyFocus()
        }
    }

    private fun updateSortAndFilterChipLabels() {
        applyNetworkSortAndFilterChips(
            requireContext(),
            binding,
            sortMode,
            filterMode,
            searchQuery,
            searchBar?.isOpen == true,
        )
    }

    private fun renderCurrentView() {
        if (binding.shellNetworkLocation.isVisible != (activeServer != null)) {
            applyCompactMode((activity as? MainActivity)?.isCompactLayout() == true)
        }
        renderNetworkPane(
            ctx = requireContext(),
            binding = binding,
            adapter = adapter,
            state = NetworkPaneRenderState(
                activeServer = activeServer,
                currentPath = currentPath,
                folderLabels = folderLabels,
                savedServers = savedServers,
                discoveredServers = discoveredServers,
                rawEntries = rawEntries,
                folderCounts = dirCache.mapValues { it.value.size },
                filterMode = filterMode,
                sortMode = sortMode,
                searchQuery = searchQuery,
                isLoading = isLoading,
                showLoadingSpinner = showLoadingSpinner,
                lastError = lastError,
                isScanning = discoveryManager?.isScanning() == true,
            ),
            actions = NetworkPaneRenderActions(
                onResetScrollbar = ::resetSettingsScrollbarThumb,
                onAddServer = ::openAddServerDialog,
                onToggleScan = ::toggleLanScan,
                onReload = { srv -> loadDirectory(srv, currentPath, forceRefresh = true) },
                onEditServer = ::onEditSavedServer,
                onNavigateUp = { handleBackAction() },
                onClearSearch = { clearActiveSearchIfAny() },
            ),
        )
        searchBar?.setVisibleForContext(activeServer != null)
        refreshPinnedChips()
    }

    private fun syncBrowserStateToHost() {
        if (isHidden) return
        val active = activeServer != null
        val depth = if (!active || currentPath.isEmpty()) 0 else currentPath.split('/').count { it.isNotEmpty() }
        (activity as? MainActivity)?.updateNetworkBrowserState(active = active, depth = depth)
    }

    private fun applyCompactMode(compact: Boolean) {
        val b = _binding ?: return
        applyCompactNetworkLayout(requireContext(), b, compact, browsing = activeServer != null)
    }
}

private data class NetworkPaneRenderState(
    val activeServer: NetworkServer?,
    val currentPath: String,
    val folderLabels: Map<String, String>,
    val savedServers: List<NetworkServer>,
    val discoveredServers: List<DiscoveredLanServer>,
    val rawEntries: List<NetworkEntry>,
    val folderCounts: Map<String, Int>,
    val filterMode: StorageFilterMode,
    val sortMode: StorageSortMode,
    val searchQuery: String,
    val isLoading: Boolean,
    val showLoadingSpinner: Boolean,
    val lastError: String?,
    val isScanning: Boolean,
)

private class NetworkPaneRenderActions(
    val onResetScrollbar: () -> Unit,
    val onAddServer: () -> Unit,
    val onToggleScan: () -> Unit,
    val onReload: (NetworkServer) -> Unit,
    val onEditServer: (NetworkServer) -> Unit,
    val onNavigateUp: () -> Unit,
    val onClearSearch: () -> Unit,
)

private fun renderNetworkPane(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    val server = state.activeServer
    val browsing = server != null
    binding.shellNetworkItemCount.isVisible = browsing && !state.isLoading && state.lastError == null
    binding.shellNetworkAddBtn.isVisible = !browsing
    binding.shellNetworkScanBtn.isVisible = !browsing
    binding.shellNetworkReorderBtn.isVisible = !browsing && state.savedServers.size > 1
    binding.shellNetworkServersBtn.isVisible = browsing
    binding.shellNetworkUpBtn.isVisible = browsing && state.currentPath.isNotEmpty()
    binding.shellNetworkTitleGroup.isVisible = !browsing
    binding.shellNetworkLocation.isVisible = browsing
    binding.shellNetworkActionLabel.isVisible = browsing
    binding.shellNetworkSearchDivider.isVisible = browsing
    binding.shellNetworkSortBtn.isVisible = browsing
    binding.shellNetworkFilterBtn.isVisible = browsing
    binding.shellNetworkSearchBtn.isVisible = browsing
    binding.shellNetworkRefreshBtn.isVisible = browsing
    if (server == null) {
        renderNetworkServerList(ctx, binding, adapter, state, actions)
    } else {
        renderNetworkBrowser(ctx, binding, adapter, server, state, actions)
    }
    val canJump = browsing && !state.isLoading && binding.shellNetworkList.isVisible && adapter.itemCount > 1
    binding.shellNetworkTopDivider.isVisible = canJump
    binding.shellNetworkTopBtn.isVisible = canJump
    binding.shellNetworkBottomBtn.isVisible = canJump
}

private fun renderNetworkServerList(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    val rows = buildServerListRows(state.savedServers, state.discoveredServers)
    binding.shellNetworkLoadingState.isVisible = false
    if (rows.isEmpty()) {
        val scanLabel = if (state.isScanning) R.string.network_scanning_lan else R.string.network_scan_lan
        adapter.submit(emptyList())
        actions.onResetScrollbar()
        bindNetworkStatusCard(
            binding,
            R.string.network_empty_title,
            ctx.getString(R.string.network_empty_body),
            R.string.network_add_server,
            actions.onAddServer,
            scanLabel,
            actions.onToggleScan,
        )
    } else {
        binding.shellNetworkStatusCard.isVisible = false
        binding.shellNetworkList.isVisible = true
        adapter.submit(rows)
    }
}

private fun networkItemCount(ctx: android.content.Context, count: Int): String =
    ctx.getString(if (count == 1) R.string.shell_recent_count_one else R.string.shell_recent_count_other, count)

private fun networkEntryDetails(
    ctx: android.content.Context,
    entry: NetworkEntry,
    meta: String,
    folderCounts: Map<String, Int>,
): String {
    if (!entry.isDirectory) return meta
    val size = folderCounts[NetworkModels.normalizeRelativePath(entry.path)] ?: return meta
    val items = networkItemCount(ctx, size)
    return if (meta.isBlank()) items else ctx.getString(R.string.network_folder_summary, items, meta)
}

private fun bindNetworkLocation(
    binding: ShellPaneNetworkBinding,
    server: NetworkServer,
    state: NetworkPaneRenderState,
) {
    val path = state.currentPath
    val opaque = server.protocol == NetworkProtocol.JELLYFIN || server.protocol == NetworkProtocol.DLNA
    val folder = state.folderLabels[path] ?: path.substringAfterLast('/').takeUnless { opaque }
    val title = folder?.takeIf { it.isNotBlank() } ?: server.displayTitle()
    val iconRes = if (path.isEmpty()) R.drawable.ic_network_server else R.drawable.ic_network_folder
    binding.shellNetworkLocationIcon.setImageResource(iconRes)
    if (binding.shellNetworkFolder.text.toString() != title) binding.shellNetworkFolder.text = title
}

private fun saveRememberedDirectory(
    prefs: android.content.SharedPreferences,
    serverId: String,
    currentPath: String,
    folderLabels: Map<String, String>,
) {
    val chain = JSONObject()
    var cursor = currentPath
    while (cursor.isNotEmpty()) {
        folderLabels[cursor]?.takeIf { it.isNotBlank() }?.let { chain.put(cursor, it) }
        val parent = NetworkModels.parentRelativePath(cursor)
        if (parent == cursor) break
        cursor = parent
    }
    val editor = prefs.edit().putString("path:$serverId", currentPath)
    val leaf = folderLabels[currentPath]
    if (leaf != null) editor.putString("label:$serverId", leaf) else editor.remove("label:$serverId")
    if (chain.length() > 0) {
        editor.putString("labels:$serverId", chain.toString())
    } else {
        editor.remove("labels:$serverId")
    }
    editor.apply()
}

private fun restoreFolderLabels(
    prefs: android.content.SharedPreferences,
    serverId: String,
    path: String,
    target: MutableMap<String, String>,
) {
    val rawJson = prefs.getString("labels:$serverId", null)
    if (!rawJson.isNullOrBlank()) {
        try {
            val obj = JSONObject(rawJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key, "").takeIf { it.isNotBlank() }
                if (value != null) target[key] = value
            }
        } catch (_: JSONException) {
            // Fall back to legacy single-label key below.
        }
    }
    if (path.isNotEmpty() && path !in target) {
        prefs.getString("label:$serverId", null)?.takeIf { it.isNotBlank() }?.let { target[path] = it }
    }
}

private fun isServerUnreachableError(message: String): Boolean {
    val lower = message.lowercase()
    return UNREACHABLE_ERROR_MARKERS.any { marker -> marker in lower }
}

private val UNREACHABLE_ERROR_MARKERS = listOf(
    "timed out",
    "timeout",
    "refused",
    "unreachable",
    "unknown host",
    "unable to resolve",
    "no route",
    "failed to connect",
    "connection reset",
    "authentication failed",
    "login failed",
    "http 401",
    "http 403",
    "api key",
)

private fun renderNetworkBrowser(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    server: NetworkServer,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    bindNetworkLocation(binding, server, state)
    if (state.isLoading) {
        if (state.showLoadingSpinner) {
            binding.shellNetworkList.isVisible = false
            actions.onResetScrollbar()
            binding.shellNetworkStatusCard.isVisible = false
            binding.shellNetworkLoadingState.isVisible = true
        }
        return
    }
    binding.shellNetworkLoadingState.isVisible = false
    val err = state.lastError
    if (err != null) {
        adapter.submit(emptyList())
        actions.onResetScrollbar()
        bindNetworkStatusCard(
            binding,
            R.string.network_error_title,
            err,
            R.string.network_retry,
            { actions.onReload(server) },
            R.string.network_edit_server,
            { actions.onEditServer(server) },
        )
        return
    }
    val sorted = NetworkRepository.filterAndSort(state.rawEntries, state.filterMode, state.sortMode)
    val visible = if (state.searchQuery.isEmpty()) {
        sorted
    } else {
        sorted.filter { it.name.contains(state.searchQuery, ignoreCase = true) }
    }
    binding.shellNetworkItemCount.text = networkItemCount(ctx, visible.size)
    if (visible.isEmpty()) {
        renderNetworkBrowserEmpty(ctx, binding, adapter, server, state, actions)
    } else {
        binding.shellNetworkStatusCard.isVisible = false
        binding.shellNetworkList.isVisible = true
        adapter.submit(
            visible.map { entry ->
                val status = resolveNetworkEntryWatchStatus(server, entry)
                val meta = adapter.formatEntryMeta(ctx, entry)
                val details = networkEntryDetails(ctx, entry, meta, state.folderCounts)
                NetworkListRow.RemoteEntry(entry, status, details)
            },
        )
    }
}

private fun resolveNetworkEntryWatchStatus(server: NetworkServer, entry: NetworkEntry): WatchedStatus? {
    if (entry.isDirectory) return null
    val local = WatchedStatusStore.lookupNetworkFile(server.id, entry.path)
    if (local != null) return local
    return if (entry.played || entry.resumePositionMs > 0L) {
        WatchedStatus(
            positionMs = entry.resumePositionMs,
            durationMs = entry.durationMs,
            completed = entry.played,
            updatedAtMs = 0L,
        )
    } else {
        null
    }
}

private fun renderNetworkBrowserEmpty(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    server: NetworkServer,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    adapter.submit(emptyList())
    actions.onResetScrollbar()
    if (state.searchQuery.isNotEmpty()) {
        bindNetworkStatusCard(
            binding,
            R.string.shell_search_empty_title,
            ctx.getString(R.string.shell_search_empty_body, state.searchQuery),
            R.string.shell_search_clear,
            actions.onClearSearch,
            null,
            {},
        )
    } else {
        bindNetworkStatusCard(
            binding,
            R.string.network_folder_empty_title,
            ctx.getString(R.string.network_folder_empty_body),
            R.string.network_refresh,
            { actions.onReload(server) },
            if (state.currentPath.isNotEmpty()) R.string.network_folder_up else null,
            actions.onNavigateUp,
        )
    }
}

private const val PREF_NETWORK_SORT_MODE = "network_file_sort_mode"

private fun configureNetworkRecycler(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
) {
    val lm = TvWeightedLinearLayoutManager(ctx).apply {
        initialPrefetchItemCount = NETWORK_LIST_PREFETCH_COUNT
    }
    binding.shellNetworkList.setHasFixedSize(true)
    binding.shellNetworkList.layoutManager = lm
    binding.shellNetworkList.itemAnimator = null
    binding.shellNetworkList.setItemViewCacheSize(NETWORK_LIST_VIEW_CACHE_SIZE)
    binding.shellNetworkList.adapter = adapter
}

private fun showLanScanToast(ctx: android.content.Context, count: Int) {
    val msg = if (count > 0) {
        ctx.getString(R.string.network_scan_found_count, count)
    } else {
        ctx.getString(R.string.network_scan_none_found)
    }
    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
}

@Suppress("LongParameterList")
private fun bindNetworkControlClicks(
    binding: ShellPaneNetworkBinding,
    onAdd: () -> Unit,
    onScan: () -> Unit,
    onReorder: () -> Unit,
    onServers: () -> Unit,
    onUp: () -> Unit,
    onSort: () -> Unit,
    onFilter: () -> Unit,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
) {
    binding.shellNetworkAddBtn.setOnClickListener { onAdd() }
    binding.shellNetworkScanBtn.setOnClickListener { onScan() }
    binding.shellNetworkReorderBtn.setOnClickListener { onReorder() }
    binding.shellNetworkServersBtn.setOnClickListener { onServers() }
    binding.shellNetworkUpBtn.setOnClickListener { onUp() }
    binding.shellNetworkSortBtn.setOnClickListener { onSort() }
    binding.shellNetworkFilterBtn.setOnClickListener { onFilter() }
    binding.shellNetworkSearchBtn.setOnClickListener { onSearch() }
    binding.shellNetworkRefreshBtn.setOnClickListener { onRefresh() }
}

private fun handleNetworkBodyKey(
    keyCode: Int,
    event: KeyEvent,
    releaseBodyFocus: () -> Unit,
    onLeftToRail: () -> Unit,
    onUpToHeader: () -> Boolean,
): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN) return false
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            releaseBodyFocus()
            onLeftToRail()
            true
        }
        KeyEvent.KEYCODE_DPAD_UP -> {
            releaseBodyFocus()
            onUpToHeader()
        }
        else -> false
    }
}

private fun prefillFromDiscovered(discovered: DiscoveredLanServer): NetworkServer {
    val defaultPortForScheme = NetworkServer(
        name = "",
        protocol = discovered.protocol,
        host = discovered.host,
        useHttps = discovered.useHttps,
    ).effectivePort()
    return NetworkServer(
        name = discovered.serviceName,
        protocol = discovered.protocol,
        host = discovered.host,
        port = discovered.port.takeIf { it != defaultPortForScheme },
        basePath = discovered.basePath,
        useHttps = discovered.useHttps,
        createdAtMs = 0L,
    )
}


private fun focusNetworkListRowAt(
    list: TvNativeScrollbarRecyclerView,
    adapterCount: () -> Int,
    position: Int,
    deferAfterLayout: Boolean,
    canFocus: () -> Boolean,
    releaseBodyFocus: () -> Unit,
): Boolean {
    val targetPos = position.coerceAtLeast(0)
    if (!deferAfterLayout && targetPos == 0) {
        releaseBodyFocus()
        val firstChild = list.getChildAt(0)
        val target = firstChild?.findViewById<View>(R.id.networkServerPrimary)
            ?: firstChild?.findViewById<View>(R.id.networkEntryRow)
        if (target != null && target.requestFocus()) return true
    }
    // Wait until pending scroll offsets and adapter changes have been applied.
    list.doOnPreDraw {
        releaseBodyFocus()
        val count = adapterCount()
        if (!canFocus() || !list.isVisible || count == 0) return@doOnPreDraw
        val clamped = targetPos.coerceAtMost(count - 1)
        val vh = list.findViewHolderForAdapterPosition(clamped)?.itemView
            ?: if (clamped == 0) list.getChildAt(0) else null
        val rowFocusTarget = vh?.findViewById<View>(R.id.networkServerPrimary)
            ?: vh?.findViewById<View>(R.id.networkEntryRow)
        if (rowFocusTarget != null) {
            rowFocusTarget.requestFocus()
        } else {
            list.scrollToPosition(clamped)
            list.post {
                if (!canFocus()) return@post
                val vh2 = list.findViewHolderForAdapterPosition(clamped)?.itemView
                (vh2?.findViewById<View>(R.id.networkServerPrimary)
                    ?: vh2?.findViewById<View>(R.id.networkEntryRow))?.requestFocus()
            }
        }
    }
    return true
}
private const val PREF_NETWORK_FILTER_MODE = "network_file_filter_mode"
private const val STATE_ACTIVE_SERVER_ID = "network_active_server_id"
private const val STATE_CURRENT_PATH = "network_current_path"
private const val LOADING_INDICATOR_DELAY_MS = 220L
private const val MAX_CACHED_DIRS = 64
private const val NETWORK_LIST_PREFETCH_COUNT = 12
private const val NETWORK_LIST_VIEW_CACHE_SIZE = 20
private const val FULL_H_PAD_DP = 24
private const val PIN_CHIP_HEIGHT_DP = 40
private const val PIN_CHIP_GAP_DP = 6
private const val PIN_CHIP_TEXT_SIZE_SP = 12f
private const val SERVER_BODY_TOP_MARGIN_DP = 16
private const val PINNED_BODY_TOP_MARGIN_DP = 8
private const val BROWSER_BODY_TOP_MARGIN_DP = 6

private fun updateNetworkBodyTopMargin(
    ctx: android.content.Context,
    body: View,
    isServerList: Boolean,
    hasPins: Boolean,
) {
    val bodyMarginDp = when {
        !isServerList -> BROWSER_BODY_TOP_MARGIN_DP
        hasPins -> PINNED_BODY_TOP_MARGIN_DP
        else -> SERVER_BODY_TOP_MARGIN_DP
    }
    (body.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
        val px = bodyMarginDp.dpToPx(ctx)
        if (lp.topMargin != px) {
            lp.topMargin = px
            body.layoutParams = lp
        }
    }
}

@Suppress("LongParameterList")
private fun populateNetworkPinnedChips(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    visible: Boolean,
    savedServers: List<NetworkServer>,
    pinnedFolders: List<PinnedNetworkFolder>,
    onOpenPin: (PinnedNetworkFolder) -> Unit,
    onUnpin: (PinnedNetworkFolder) -> Unit,
    onLeftToRail: () -> Unit,
    onUpToHeader: () -> Boolean,
    onDownToBody: () -> Boolean,
    onFocused: (Int) -> Unit,
) {
    val serverIds = savedServers.mapTo(HashSet(savedServers.size)) { it.id }
    val validPins = if (visible) pinnedFolders.filter { it.serverId in serverIds } else emptyList()
    val hasPins = validPins.isNotEmpty()
    binding.shellNetworkPinnedScroll.isVisible = hasPins
    if (!hasPins) binding.shellNetworkPinnedScrollbarTrack.isVisible = false
    else binding.shellNetworkPinnedScroll.requestLayout()
    updateNetworkBodyTopMargin(ctx, binding.shellNetworkBody, isServerList = visible, hasPins = hasPins)
    val container = binding.shellNetworkPinnedRow
    val desiredKeys = validPins.map { "${it.stableKey}|${it.label}" }
    if (container.tag == desiredKeys) return
    container.tag = desiredKeys
    container.removeAllViews()
    if (validPins.isEmpty()) return

    val chipHeight = PIN_CHIP_HEIGHT_DP.dpToPx(ctx)
    val chipGap = PIN_CHIP_GAP_DP.dpToPx(ctx)
    val accentColor = resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
    validPins.forEachIndexed { index, pin ->
        val chip = ShellChipButton(ctx).apply {
            text = pin.label
            isFocusable = true
            isClickable = true
            minHeight = chipHeight
            minimumHeight = chipHeight
            textSize = PIN_CHIP_TEXT_SIZE_SP
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setBackgroundResource(R.drawable.bg_shell_chip)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                chipHeight,
            ).apply {
                if (index < validPins.lastIndex) marginEnd = chipGap
            }
            setOnClickListener { onOpenPin(pin) }
            setOnLongClickListener { onUnpin(pin); true }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocused(index) }
            setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (index == 0) {
                        onLeftToRail()
                        true
                    } else {
                        false
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (index == validPins.lastIndex) onUpToHeader() else false
                    KeyEvent.KEYCODE_DPAD_UP -> onUpToHeader()
                    KeyEvent.KEYCODE_DPAD_DOWN -> onDownToBody()
                    else -> false
                }
            }
        }
        container.addView(chip)
    }
    applyShellTextTreatment(container)
}

private fun buildServerListRows(
    savedServers: List<NetworkServer>,
    discoveredServers: List<DiscoveredLanServer>,
): List<NetworkListRow> {
    val savedHostKeys = savedServers.map { "${it.protocol.wireValue}|${it.host}|${it.effectivePort()}" }.toSet()
    return buildList {
        savedServers.forEach { add(NetworkListRow.SavedServer(it)) }
        discoveredServers.filterNot { it.stableKey in savedHostKeys }
            .forEach { add(NetworkListRow.DiscoveredServer(it)) }
    }
}

private fun applyNetworkScanChip(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
    scanning: Boolean,
    isServerListVisible: Boolean,
) {
    val labelRes = if (scanning) R.string.network_scanning_lan else R.string.network_scan_lan
    binding.shellNetworkScanBtn.setText(labelRes)
    if (isServerListVisible && binding.shellNetworkStatusSecondaryBtn.isVisible) {
        binding.shellNetworkStatusSecondaryBtn.setText(labelRes)
    }
    val color = if (scanning) {
        resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
    } else {
        resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
    }
    binding.shellNetworkScanBtn.setTextColor(color)
    binding.shellNetworkScanBtn.isActivated = scanning
}

@Suppress("LongParameterList")
private fun launchNetworkRemoteFileAsync(
    host: MainActivity,
    server: NetworkServer,
    entry: NetworkEntry,
    rawEntries: List<NetworkEntry>,
    filterMode: StorageFilterMode,
    sortMode: StorageSortMode,
    playFromStart: Boolean,
    extraSubtitleUrls: List<String> = emptyList(),
    isStillActive: () -> Boolean,
    onFailed: () -> Unit,
) {
    val appContext = host.applicationContext
    val autoNextEnabled = PreferenceManager.getDefaultSharedPreferences(appContext)
        .getBoolean(PREF_LOCAL_AUTO_NEXT, true)
    NetworkRepository.runBackground {
        val prepared = runCatching {
            val subtitleIndex = NetworkRepository.buildSidecarSubtitleIndex(rawEntries)
            val sidecarSubs = NetworkRepository.findMatchingSidecarSubtitles(entry, rawEntries, subtitleIndex)
            val queues = if (autoNextEnabled) {
                buildNetworkPlaylistQueues(
                    server = server,
                    selected = entry,
                    rawEntries = rawEntries,
                    subtitleIndex = subtitleIndex,
                    filterMode = filterMode,
                    sortMode = sortMode,
                    initialSidecarCount = sidecarSubs.size,
                )
            } else {
                NetworkPlaylistQueues()
            }
            var builtIntent: android.content.Intent? = null
            ShellPlaybackLauncher.launchNetworkFile(
                context = appContext,
                server = server,
                entry = entry,
                sidecarSubtitles = sidecarSubs,
                extraSubtitleUrls = extraSubtitleUrls,
                queuedPrecedingUrls = queues.precedingUrls,
                queuedFollowingUrls = queues.followingUrls,
                playFromStart = playFromStart,
            ) { intent ->
                if (playFromStart) intent.putExtra(EXTRA_KEEP_NETWORK_PROGRESS, true)
                builtIntent = intent
            }
            builtIntent
        }.getOrNull()
        NetworkRepository.postMain {
            if (prepared != null && isStillActive()) {
                host.launchPlayerIntent(prepared)
            } else {
                onFailed()
            }
        }
    }
}

private fun applyNetworkSortAndFilterChips(
    ctx: android.content.Context,
    binding: ShellPaneNetworkBinding,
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
    binding.shellNetworkSortBtn.setText(value)
    binding.shellNetworkSortBtn.contentDescription = ctx.getString(label)
    binding.shellNetworkFilterBtn.setText(filterMode.labelRes())
    binding.shellNetworkFilterBtn.contentDescription =
        ctx.getString(R.string.network_filter_label, ctx.getString(filterMode.labelRes()))
    binding.shellNetworkFilterBtn.isActivated = filterMode != StorageFilterMode.ALL
    binding.shellNetworkSearchBtn.contentDescription = if (searchQuery.isNotEmpty()) {
        ctx.getString(R.string.shell_search_chip_active, searchQuery)
    } else {
        ctx.getString(R.string.shell_search_chip)
    }
    binding.shellNetworkSearchBtn.isActivated = searchBarOpen || searchQuery.isNotEmpty()
    listOf(binding.shellNetworkSortBtn, binding.shellNetworkFilterBtn, binding.shellNetworkSearchBtn).forEach {
        TooltipCompat.setTooltipText(it, it.contentDescription)
    }
    updateNetworkActionLabel(binding)
}

private fun updateNetworkActionLabel(binding: ShellPaneNetworkBinding) {
    val focused = binding.shellNetworkControlsContainer.findFocus()
    binding.shellNetworkActionLabel.text = focused?.contentDescription
}

private fun bindNetworkStatusCard(
    binding: ShellPaneNetworkBinding,
    titleRes: Int,
    bodyText: String,
    primaryLabelRes: Int,
    onPrimary: () -> Unit,
    secondaryLabelRes: Int?,
    onSecondary: () -> Unit,
) {
    binding.shellNetworkList.isVisible = false
    binding.shellNetworkStatusCard.isVisible = true
    binding.shellNetworkStatusTitle.setText(titleRes)
    binding.shellNetworkStatusBody.text = bodyText
    binding.shellNetworkStatusPrimaryBtn.setText(primaryLabelRes)
    binding.shellNetworkStatusPrimaryBtn.setOnClickListener { onPrimary() }
    binding.shellNetworkStatusSecondaryBtn.isVisible = secondaryLabelRes != null
    if (secondaryLabelRes != null) {
        binding.shellNetworkStatusSecondaryBtn.setText(secondaryLabelRes)
        binding.shellNetworkStatusSecondaryBtn.setOnClickListener { onSecondary() }
    }
}
private const val FULL_TOP_PAD_DP = 22
private const val FULL_BOT_PAD_DP = 18
private const val COMPACT_H_PAD_DP = 12
private const val COMPACT_V_PAD_DP = 12
private const val COMPACT_CONTROLS_TOP_DP = 6
private const val BROWSER_BOTTOM_PAD_DP = 8
private const val FULL_CONTROLS_START_DP = 16

private enum class NetworkRailReturnTarget { LIST, HEADER, PIN }

private fun networkHeaderChips(binding: ShellPaneNetworkBinding): List<View> = listOf(
    binding.shellNetworkAddBtn,
    binding.shellNetworkScanBtn,
    binding.shellNetworkReorderBtn,
    binding.shellNetworkServersBtn,
    binding.shellNetworkUpBtn,
    binding.shellNetworkTopBtn,
    binding.shellNetworkBottomBtn,
    binding.shellNetworkSortBtn,
    binding.shellNetworkFilterBtn,
    binding.shellNetworkSearchBtn,
    binding.shellNetworkRefreshBtn,
)

private fun firstVisibleNetworkHeaderChip(binding: ShellPaneNetworkBinding): View? =
    networkHeaderChips(binding).firstOrNull { it.isVisible }

private fun bindHeaderNavigationListeners(
    binding: ShellPaneNetworkBinding,
    onLeftFromHeader: () -> Unit,
    onLeftToRail: () -> Unit,
    onDownFromHeader: () -> Boolean,
    onUpFromStatusCard: () -> Boolean,
    onFocused: () -> Unit,
) {
    val headerChips = networkHeaderChips(binding)
    headerChips.forEach { chip ->
        if (chip.contentDescription != null) TooltipCompat.setTooltipText(chip, chip.contentDescription)
        chip.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val visibleChips = headerChips.filter { it.isVisible }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (chip === visibleChips.firstOrNull()) {
                        onLeftFromHeader()
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (chip === visibleChips.lastOrNull() && visibleChips.size > 1) {
                        visibleChips.first().requestFocus()
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> onDownFromHeader()
                else -> false
            }
        }
    }
    binding.shellNetworkStatusPrimaryBtn.setOnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onLeftToRail()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> onUpFromStatusCard()
            else -> false
        }
    }
    binding.shellNetworkStatusSecondaryBtn.setOnKeyListener { _, keyCode, event ->
        event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP && onUpFromStatusCard()
    }
    (headerChips + listOf(binding.shellNetworkStatusPrimaryBtn, binding.shellNetworkStatusSecondaryBtn))
        .forEach { chip ->
            chip.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) onFocused()
                updateNetworkActionLabel(binding)
            }
        }
}

private const val NETWORK_TITLE_MIN_WIDTH_DP = 180

private fun applyCompactNetworkLayout(
    ctx: android.content.Context,
    b: ShellPaneNetworkBinding,
    compact: Boolean,
    browsing: Boolean,
) {
    val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(ctx)
    val topPad = (if (compact || browsing) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(ctx)
    val botPad = when {
        browsing -> BROWSER_BOTTOM_PAD_DP
        compact -> COMPACT_V_PAD_DP
        else -> FULL_BOT_PAD_DP
    }.dpToPx(ctx)
    b.shellNetworkRoot.setPadding(hPad, topPad, hPad, botPad)
    val titleLp = b.shellNetworkTitleGroup.layoutParams as ConstraintLayout.LayoutParams
    val scrollLp = b.shellNetworkControlsScroll.layoutParams as ConstraintLayout.LayoutParams
    scrollLp.matchConstraintDefaultWidth = ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD
    scrollLp.topToTop = ConstraintLayout.LayoutParams.UNSET
    if (compact || browsing) {
        titleLp.matchConstraintMinWidth = 0
        titleLp.endToStart = ConstraintLayout.LayoutParams.UNSET
        titleLp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        titleLp.bottomToBottom = ConstraintLayout.LayoutParams.UNSET

        scrollLp.width = 0
        scrollLp.constrainedWidth = false
        scrollLp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        scrollLp.topToBottom = R.id.shellNetworkTitleGroup
        scrollLp.topMargin = if (browsing) 0 else COMPACT_CONTROLS_TOP_DP.dpToPx(ctx)
    } else {
        titleLp.matchConstraintMinWidth = NETWORK_TITLE_MIN_WIDTH_DP.dpToPx(ctx)
        titleLp.endToEnd = ConstraintLayout.LayoutParams.UNSET
        titleLp.endToStart = R.id.shellNetworkControlsScroll
        titleLp.bottomToBottom = R.id.shellNetworkControlsScroll

        scrollLp.width = ViewGroup.LayoutParams.WRAP_CONTENT
        scrollLp.constrainedWidth = true
        scrollLp.startToStart = ConstraintLayout.LayoutParams.UNSET
        scrollLp.topToBottom = ConstraintLayout.LayoutParams.UNSET
        scrollLp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        scrollLp.topMargin = 0
    }
    scrollLp.startToEnd = ConstraintLayout.LayoutParams.UNSET
    scrollLp.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
    scrollLp.marginStart = 0
    titleLp.marginEnd = if (compact || browsing) 0 else FULL_CONTROLS_START_DP.dpToPx(ctx)
    b.shellNetworkTitleGroup.layoutParams = titleLp
    b.shellNetworkControlsScroll.layoutParams = scrollLp
}
