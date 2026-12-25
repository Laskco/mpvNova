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

private const val PREF_NETWORK_SORT_MODE = "network_file_sort_mode"
private const val PREF_NETWORK_FILTER_MODE = "network_file_filter_mode"
private const val STATE_ACTIVE_SERVER_ID = "network_active_server_id"
private const val STATE_CURRENT_PATH = "network_current_path"
private const val LOADING_INDICATOR_DELAY_MS = 220L
private const val MAX_CACHED_DIRS = 64
