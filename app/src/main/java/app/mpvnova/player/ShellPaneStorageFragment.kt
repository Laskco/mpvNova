package app.mpvnova.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneStorageBinding
import app.mpvnova.player.preferences.SettingsChoiceItem
import app.mpvnova.player.preferences.bindHorizontalScrollbar
import app.mpvnova.player.preferences.showSettingsChoiceDialog
import app.mpvnova.player.preferences.showSettingsConfirmationDialog
import `is`.xyz.filepicker.AbstractFilePickerFragment
import `is`.xyz.filepicker.FilePickerFragment
import java.io.File

@Suppress("TooManyFunctions", "LargeClass")
internal class ShellPaneStorageFragment :
    Fragment(R.layout.shell_pane_storage),
    ShellFocusablePane,
    AbstractFilePickerFragment.OnFilePickedListener,
    MPVFilePickerFragment.OnLocationChangedListener,
    MPVFilePickerFragment.OnBeforeNavigateListener,
    MPVFilePickerFragment.OnFileLongClickListener,
    MPVFilePickerFragment.OnPermissionGrantedListener,
    FilePickerFragment.OnPermissionRequiredListener {
    private var _binding: ShellPaneStorageBinding? = null
    private val binding: ShellPaneStorageBinding
        get() = checkNotNull(_binding)

    private var pickerFragment: MPVFilePickerFragment? = null
    private var places: List<StoragePlace> = emptyList()
    private var hiddenPresetIds: Set<String> = emptySet()
    private var pinnedFolders: List<PinnedLocalFolder> = emptyList()
    private var pinnedFoldersLoaded = false
    private var activePlaceId: String? = null
    private var lastFocusedPlaceIndex: Int = -1
    private var headerReturnPosition: Int = -1
    private var itemCountLabel: String = ""
    private var sortMode: StorageSortMode = StorageSortMode.NAME_ASC
    private var filterMode: StorageFilterMode = StorageFilterMode.ALL
    private var searchQuery: String = ""
    private var searchBar: ShellInlineSearchBar? = null
    private var lastLocationPath: String? = null
    private var initializedLocation = false
    private var pendingInitialListFocus = false
    private var railReturnTarget: StorageRailReturnTarget = StorageRailReturnTarget.LIST
    private var skipNextResumeRefresh = false
    private var appliedDefaultPathPref: String? = null
    private var volumeReceiverRegistered = false

    private val storageVolumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isAdded || _binding == null) return
            refreshVolumesAndPermission()
        }
    }

    private var lastRenderedWatchedVersion: Long = -1L
    private val pickerLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(
            fm: FragmentManager,
            f: Fragment,
            v: View,
            savedInstanceState: Bundle?,
        ) {
            if (f is MPVFilePickerFragment) {
                wirePickerRecycler(v)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.registerFragmentLifecycleCallbacks(pickerLifecycleCallbacks, false)
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        sortMode = StorageSortMode.fromPrefValue(prefs.getString(PREF_STORAGE_SORT_MODE, null))
        filterMode = StorageFilterMode.readFromPrefs(prefs)
        hiddenPresetIds = prefs.getStringSet(PREF_HIDDEN_PRESET_PLACES, null)?.toSet().orEmpty()
        appliedDefaultPathPref = prefs.getString(PREF_DEFAULT_FILE_MANAGER_PATH, null)
        activePlaceId = savedInstanceState?.getString(STATE_ACTIVE_PLACE_ID)
        initializedLocation = savedInstanceState?.getBoolean(STATE_INITIALIZED, false) ?: false
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneStorageBinding.bind(view)
        val restoreState = savedInstanceState != null
        bindHorizontalScrollbar(
            binding.shellStorageControlsScroll,
            binding.shellStorageScrollbarTrack,
            binding.shellStorageScrollbarThumb,
            collapseWhenHidden = true,
        )
        bindHorizontalScrollbar(
            binding.shellStoragePlacesScroll,
            binding.shellStoragePlacesScrollbarTrack,
            binding.shellStoragePlacesScrollbarThumb,
            collapseWhenHidden = true,
        )
        bindControls()
        applyShellTextTreatment(binding.shellStorageSearchBar)
        applyShellTextTreatment(binding.shellStorageEmptySearchCard)
        applyCompactMode((activity as? MainActivity)?.isCompactLayout() == true)
        skipNextResumeRefresh = true
        WatchedStatusStore.ensureLoadedAsync(requireContext()) {
            if (isAdded && _binding != null) {
                refreshWatchIndicatorsIfVersionChanged()
            }
        }
        PinnedFoldersStore.loadLocalAsync(requireContext()) { loadedPins ->
            if (!isAdded || _binding == null) return@loadLocalAsync
            pinnedFolders = loadedPins
            pinnedFoldersLoaded = true
            val currentActive = activePlaceId
            if (currentActive != null && currentActive.startsWith("pin:") &&
                allPlaceChips().none { it.id == currentActive }
            ) {
                activePlaceId = visiblePlaces().firstOrNull()?.id
            }
            populateQuickPlaceChips()
        }

        val cached = StorageVolumesHelper.cachedPlacesOrNull()
        if (cached != null) {
            places = cached
            if (shouldResetActivePlace()) {
                activePlaceId = visiblePlaces().firstOrNull()?.id
            }
            populateQuickPlaceChips()
            ensurePickerFragment(restoreState = restoreState)
        } else {
            StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { loaded ->
                if (!isAdded || _binding == null) return@loadStoragePlacesAsync
                places = loaded
                if (shouldResetActivePlace()) {
                    activePlaceId = visiblePlaces().firstOrNull()?.id
                }
                populateQuickPlaceChips()
                ensurePickerFragment(restoreState = restoreState)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!volumeReceiverRegistered) {
            ContextCompat.registerReceiver(
                requireContext(),
                storageVolumeReceiver,
                buildStorageVolumeIntentFilter(),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            volumeReceiverRegistered = true
        }
    }

    override fun onStop() {
        if (volumeReceiverRegistered) {
            try {
                requireContext().unregisterReceiver(storageVolumeReceiver)
            } catch (_: IllegalArgumentException) {
                // Receiver already unregistered.
            }
            volumeReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null || isHidden) return
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
            syncFilterFromPrefs()
            return
        }
        syncFilterFromPrefs()
        refreshVolumesAndPermission()
        WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = false) {
            if (isAdded && _binding != null) {
                refreshWatchIndicatorsIfVersionChanged()
            }
        }
    }

    override fun onPause() {
        searchBar?.hideKeyboard()
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            railReturnTarget = StorageRailReturnTarget.LIST
            searchBar?.hideKeyboard()
            return
        }
        if (_binding != null) {
            skipNextResumeRefresh = false
            syncFilterFromPrefs()
            syncStorageDepthToHost()
            val hasPerm = FilePickerFragment.hasPermission(requireContext(), File("/"))
            if (places.isEmpty() || hasPerm != (_binding?.shellStoragePermissionCard?.isVisible == false)) {
                refreshVolumesAndPermission()
            }
            WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = false) {
                if (isAdded && _binding != null) {
                    refreshWatchIndicatorsIfVersionChanged()
                }
            }
        }
    }

    private fun refreshWatchIndicatorsIfVersionChanged() {
        val version = WatchedStatusStore.version()
        if (version == lastRenderedWatchedVersion) return
        lastRenderedWatchedVersion = version
        pickerFragment?.notifyWatchIndicatorsChanged()
    }

    private fun syncFilterFromPrefs() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val configured = StorageFilterMode.readFromPrefs(prefs)
        if (configured != filterMode) {
            filterMode = configured
            updateControlChipLabels()
            applyCombinedPickerFilter()
        }
        val configuredPath = prefs.getString(PREF_DEFAULT_FILE_MANAGER_PATH, null)
        if (configuredPath != appliedDefaultPathPref) {
            appliedDefaultPathPref = configuredPath
            val fragment = pickerFragment
            if (fragment != null && FilePickerFragment.hasPermission(requireContext(), File("/"))) {
                fragment.clearNavigationHistory()
                (activity as? MainActivity)?.updateStorageDirectoryDepth(0)
                applyInitialPlaceConfig(fragment)
            }
        }
    }

    private fun visiblePlaces(): List<StoragePlace> =
        places.filter { !it.isShortcut || it.id !in hiddenPresetIds }

    private fun saveHiddenPresetIds(updated: Set<String>) {
        hiddenPresetIds = updated
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putStringSet(PREF_HIDDEN_PRESET_PLACES, HashSet(updated))
            .apply()
    }

    private fun shouldResetActivePlace(): Boolean {
        val active = activePlaceId ?: return true
        if (active.startsWith("pin:")) {
            return pinnedFoldersLoaded && allPlaceChips().none { it.id == active }
        }
        return visiblePlaces().none { it.id == active }
    }

    private fun refreshVolumesAndPermission() {
        StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { refreshedPlaces ->
            if (!isAdded || _binding == null) return@loadStoragePlacesAsync
            if (refreshedPlaces.map { it.id } != places.map { it.id }) {
                val prevActive = activePlaceId
                val activeIsPin = prevActive?.startsWith("pin:") == true
                places = refreshedPlaces
                val currentVisible = visiblePlaces()
                val activeRemoved = prevActive != null && !activeIsPin &&
                    currentVisible.none { it.id == prevActive }
                if (prevActive == null || activeRemoved) {
                    activePlaceId = currentVisible.firstOrNull()?.id
                }
                populateQuickPlaceChips()
                if (activeRemoved) {
                    currentVisible.firstOrNull()?.let(::selectPlace)
                }
            }
        }
        if (binding.shellStoragePermissionCard.isVisible &&
            FilePickerFragment.hasPermission(requireContext(), File("/"))
        ) {
            onStoragePermissionGranted()
        }
    }

    private fun syncStorageDepthToHost() {
        val currentDir = pickerFragment?.currentDirectory()
        val place = activePlace()
        val depth = if (pickerFragment?.isBackTop != false) {
            0
        } else {
            computeDirectoryDepth(place?.rootDir ?: pickerFragment?.root, currentDir).coerceAtLeast(1)
        }
        (activity as? MainActivity)?.updateStorageDirectoryDepth(depth)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_PLACE_ID, activePlaceId)
        outState.putBoolean(STATE_INITIALIZED, initializedLocation)
    }

    override fun onDestroyView() {
        searchBar?.hideKeyboard()
        searchBar = null
        resetSettingsScrollbarThumb()
        pickerFragment = null
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        childFragmentManager.unregisterFragmentLifecycleCallbacks(pickerLifecycleCallbacks)
        super.onDestroy()
    }

    override fun focusFirstPaneTarget(): Boolean {
        val b = _binding ?: return false
        val returnTarget = railReturnTarget
        railReturnTarget = StorageRailReturnTarget.LIST
        val savedTargetFocus = when (returnTarget) {
            StorageRailReturnTarget.TOOLBAR -> {
                pendingInitialListFocus = false
                focusFirstToolbarButton()
            }
            StorageRailReturnTarget.PLACES -> {
                val firstPlace = firstVisiblePlaceChip(b)
                if (firstPlace != null) {
                    pendingInitialListFocus = false
                    firstPlace.requestFocus()
                } else {
                    false
                }
            }
            StorageRailReturnTarget.LIST -> false
        }
        return when {
            savedTargetFocus -> true
            b.shellStoragePermissionCard.isVisible -> {
                pendingInitialListFocus = false
                b.shellStorageGrantBtn.requestFocus()
            }
            b.shellStorageEmptySearchCard.isVisible -> {
                pendingInitialListFocus = false
                searchBar?.focusInput(showKeyboard = false) == true ||
                    b.shellStorageEmptyClearBtn.requestFocus()
            }
            else -> {
                val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list)
                if (recycler != null && focusFirstRecyclerRow(recycler)) {
                    pendingInitialListFocus = false
                    true
                } else {
                    pendingInitialListFocus = true
                    focusFirstChip()
                }
            }
        }
    }

    override fun onCompactModeChanged(compact: Boolean) {
        applyCompactMode(compact)
    }

    fun clearActiveSearchIfAny(): Boolean {
        val bar = searchBar
        val wasOpen = bar?.isOpen == true
        if (!wasOpen && searchQuery.isEmpty()) return false
        val b = _binding
        val wasEmptyCard = b?.shellStorageEmptySearchCard?.isVisible == true
        val restoreFocus = b != null && (
            b.shellStorageSearchBar.findFocus() != null ||
                b.shellStorageEmptySearchCard.findFocus() != null
            )
        if (restoreFocus) b.shellStorageSearchBtn.requestFocus()
        bar?.close(clearQuery = true, notifyQueryChange = false)
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            pickerFragment?.setSearchQuery("")
        }
        updateControlChipLabels()
        updateStorageToolbarState()
        if (restoreFocus) {
            restoreFocusAfterSearchClear(b, wasEmptyCard)
        }
        return true
    }

    private fun restoreFocusAfterSearchClear(b: ShellPaneStorageBinding, deferForLayout: Boolean) {
        if (!deferForLayout) {
            if (!focusListOrGrantButton()) b.shellStorageSearchBtn.requestFocus()
            return
        }
        b.shellStoragePickerContainer.post {
            if (!isAdded || _binding == null) return@post
            if (!focusListOrGrantButton()) b.shellStorageSearchBtn.requestFocus()
        }
    }

    fun goUp(): Boolean {
        if (clearActiveSearchIfAny()) {
            return true
        }
        return navigateUpDirectory()
    }

    private fun navigateUpDirectory(): Boolean {
        val fragment = pickerFragment ?: return false
        if (_binding?.shellStoragePermissionCard?.isVisible == true || fragment.isBackTop) {
            return false
        }
        fragment.goUp()
        return true
    }

    override fun onFilePicked(file: File) {
        launchLocalFile(file, playFromStart = false)
    }

    override fun onFileLongClicked(file: File) {
        val status = WatchedStatusStore.lookupLocalFile(file)
        val watched = status?.isWatched() == true
        val hasProgress = status?.isInProgress() == true || (status != null && status.positionMs > 0L)
        val options = buildList {
            add(
                SettingsChoiceItem(title = getString(R.string.shell_recent_play)) {
                    launchLocalFile(file, playFromStart = false)
                },
            )
            if (watched || hasProgress) {
                add(
                    SettingsChoiceItem(title = getString(R.string.shell_recent_play_from_start)) {
                        launchLocalFile(file, playFromStart = true)
                    },
                )
                val action = getString(
                    if (watched) R.string.network_mark_unwatched else R.string.network_clear_progress,
                )
                add(
                    SettingsChoiceItem(title = action) {
                        resetLocalFileProgress(file)
                    },
                )
            }
        }
        showSettingsChoiceDialog(file.name, options)
    }

    private fun launchLocalFile(file: File, playFromStart: Boolean) {
        val host = activity as? MainActivity ?: return
        val placeLabel = activePlace()?.label ?: getString(R.string.shell_nav_storage)
        ShellPlaybackLauncher.launchLocalFile(host, file, placeLabel, playFromStart = playFromStart) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    private fun resetLocalFileProgress(file: File) {
        val ctx = context?.applicationContext ?: return
        WatchedStatusStore.resetLocalProgressAsync(ctx, file) { success ->
            if (!success) {
                Toast.makeText(ctx, R.string.network_reset_watch_failed, Toast.LENGTH_SHORT).show()
            }
            if (isAdded && _binding != null) {
                refreshWatchIndicatorsIfVersionChanged()
            }
        }
    }

    override fun onDirPicked(dir: File) {
        val ctx = context ?: return
        val canonicalDir = runCatching { dir.canonicalFile }.getOrDefault(dir)
        val normalized = PinnedFoldersStore.normalizeLocalDirPath(canonicalDir.absolutePath)
        val label = canonicalDir.name.ifEmpty { normalized }
        val matchedPlace = findPlaceByNormalizedPath(normalized)
        if (matchedPlace != null) {
            if (matchedPlace.isShortcut) {
                promptTogglePresetShortcut(ctx, matchedPlace)
            } else {
                Toast.makeText(
                    ctx,
                    getString(R.string.shell_folder_already_quick_place, matchedPlace.label),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return
        }
        promptToggleCustomPin(ctx, normalized, label)
    }

    private fun findPlaceByNormalizedPath(normalizedPath: String): StoragePlace? =
        places.firstOrNull { place ->
            val placeCanonical = runCatching { place.initialDir.canonicalPath }
                .getOrDefault(place.initialDir.absolutePath)
            PinnedFoldersStore.normalizeLocalDirPath(placeCanonical) == normalizedPath
        }

    private fun promptTogglePresetShortcut(ctx: Context, place: StoragePlace) {
        val currentlyVisible = place.id !in hiddenPresetIds
        showPinConfirmation(currentlyVisible, place.label) {
            if (!isAdded || _binding == null) return@showPinConfirmation
            val nextHidden = if (currentlyVisible) {
                hiddenPresetIds + place.id
            } else {
                hiddenPresetIds - place.id
            }
            saveHiddenPresetIds(nextHidden)
            val wasActive = currentlyVisible && activePlaceId == place.id
            if (wasActive) activePlaceId = visiblePlaces().firstOrNull()?.id
            populateQuickPlaceChips()
            if (wasActive) visiblePlaces().firstOrNull()?.let(::selectPlace)
            val toastRes = if (currentlyVisible) {
                R.string.shell_folder_unpinned_toast
            } else {
                R.string.shell_folder_pinned_toast
            }
            Toast.makeText(ctx, getString(toastRes, place.label), Toast.LENGTH_SHORT).show()
        }
    }

    private fun promptToggleCustomPin(ctx: Context, normalized: String, label: String) {
        val alreadyPinned = pinnedFolders.any { it.path == normalized }
        showPinConfirmation(alreadyPinned, label) {
            PinnedFoldersStore.toggleLocalPinAsync(ctx, normalized, label) { pinned, updated ->
                if (!isAdded || _binding == null) return@toggleLocalPinAsync
                pinnedFolders = updated
                if (!pinned && activePlaceId == "pin:$normalized") {
                    activePlaceId = visiblePlaces().firstOrNull()?.id
                }
                populateQuickPlaceChips()
                val toastRes = if (pinned) {
                    R.string.shell_folder_pinned_toast
                } else {
                    R.string.shell_folder_unpinned_toast
                }
                Toast.makeText(ctx, getString(toastRes, label), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showPinConfirmation(isPinned: Boolean, label: String, onConfirm: () -> Unit) {
        val titleRes = if (isPinned) R.string.shell_unpin_folder_title else R.string.shell_pin_folder_title
        val msgRes = if (isPinned) R.string.shell_unpin_folder_message else R.string.shell_pin_folder_message
        val actionRes = if (isPinned) R.string.shell_unpin_action else R.string.shell_pin_action
        showSettingsConfirmationDialog(
            title = getString(titleRes),
            message = getString(msgRes, label),
            confirmText = getString(actionRes),
            onConfirm = onConfirm,
        )
    }

    override fun onBeforeNavigateToDirectory(nextDir: File) {
        headerReturnPosition = -1
        if (searchBar?.isOpen != true && searchQuery.isEmpty()) return
        val nextPath = nextDir.absolutePath
        if (lastLocationPath != null && nextPath != lastLocationPath) {
            closeSearchSilently()
        }
    }

    private fun closeSearchSilently() {
        searchBar?.close(clearQuery = true, notifyQueryChange = false)
        searchQuery = ""
        pickerFragment?.setSearchQuerySilently("")
        updateControlChipLabels()
    }

    override fun onCancelled() {
        if (!isAdded || _binding == null) return
        if (!FilePickerFragment.hasPermission(requireContext(), File("/"))) {
            showPermissionFallback()
        }
    }

    override fun onLocationChanged(location: String) {
        val b = _binding ?: return
        val currentDir = pickerFragment?.currentDirectory()
        lastLocationPath = currentDir?.absolutePath
        headerReturnPosition = -1
        val place = activePlace()
        updateStorageFolderHeader(currentDir, place, location)
        val depth = if (pickerFragment?.isBackTop != false) {
            0
        } else {
            computeDirectoryDepth(place?.rootDir ?: pickerFragment?.root, currentDir).coerceAtLeast(1)
        }
        if (!isHidden) {
            (activity as? MainActivity)?.updateStorageDirectoryDepth(depth)
        }
        updateStorageToolbarState()
        val shouldFocusListNow = pendingInitialListFocus
        if (canRestorePaneFocus(forceFocus = shouldFocusListNow)) {
            pendingInitialListFocus = false
            b.root.post {
                if (canRestorePaneFocus(forceFocus = shouldFocusListNow)) {
                    focusFirstPaneTarget()
                }
            }
        }
    }

    private fun canRestorePaneFocus(forceFocus: Boolean): Boolean {
        val host = activity as? MainActivity ?: return false
        val root = _binding?.root ?: return false
        return isAdded && !isHidden && root.isVisible && host.isSettingsPaneFocused &&
            (forceFocus || root.findFocus() == null)
    }

    override fun onStoragePermissionGranted() {
        if (!isAdded || _binding == null) return
        StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { loaded ->
            if (!isAdded || _binding == null) return@loadStoragePlacesAsync
            places = loaded
            if (shouldResetActivePlace()) {
                activePlaceId = visiblePlaces().firstOrNull()?.id
            }
            populateQuickPlaceChips()
            showPickerContent()
            configureInitialLocation(forceReset = !initializedLocation)
        }
    }

    override fun onStoragePermissionRequired(path: File) {
        if (!isAdded || _binding == null) return
        showPermissionFallback()
    }

    private fun bindControls() {
        binding.shellStorageUpBtn.setOnClickListener { navigateUpDirectory() }
        binding.shellStorageTopBtn.setOnClickListener { jumpToStorageRow(toBottom = false) }
        binding.shellStorageBottomBtn.setOnClickListener { jumpToStorageRow(toBottom = true) }
        binding.shellStorageSortBtn.setOnClickListener { toggleSortMode() }
        binding.shellStorageFilterBtn.setOnClickListener { toggleFileFilter() }
        binding.shellStorageSearchBtn.setOnClickListener { openOrToggleSearchBar() }
        binding.shellStorageRefreshBtn.setOnClickListener { pickerFragment?.reloadCurrentDirectory() }
        bindSearchBar()
        binding.shellStorageGrantBtn.setOnClickListener {
            pickerFragment?.requestStoragePermission()
        }
        binding.shellStorageGrantBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellStorageGrantBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        railReturnTarget = StorageRailReturnTarget.LIST
                        (activity as? MainActivity)?.returnFocusToRail()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> focusFirstChip()
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    -> true
                    else -> false
                }
            } else {
                false
            }
        }
        bindStorageToolbarNavigation(
            binding = binding,
            onLeftFromToolbar = ::handleLeftFromToolbar,
            onDownFromToolbar = ::focusBelowToolbar,
            onFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
            onFocusChanged = { updateStorageStatusText() },
        )
        updateControlChipLabels()
        updateStorageToolbarState()
    }

    private fun bindSearchBar() {
        searchBar = ShellInlineSearchBar(
            container = binding.shellStorageSearchBar,
            icon = binding.shellStorageSearchIcon,
            input = binding.shellStorageSearchInput,
            clearButton = binding.shellStorageSearchClearBtn,
            callbacks = object : ShellInlineSearchBar.Callbacks {
                override fun onQueryChanged(query: String) = setSearchQuery(query)
                override fun onLeftToRail() {
                    railReturnTarget = StorageRailReturnTarget.LIST
                    (activity as? MainActivity)?.returnFocusToRail()
                }
                override fun onUp(): Boolean =
                    findActiveOrFirstPlaceChip()?.requestFocus() == true ||
                        focusToolbarSearchOrFirst()
                override fun onDown(): Boolean = focusListOrGrantButton() || true
                override fun onFocused() {
                    (activity as? MainActivity)?.notifyPaneFocused()
                }
                override fun onVisibilityChanged(open: Boolean) {
                    updateControlChipLabels()
                }
            },
        )
        binding.shellStorageEmptyClearBtn.setOnClickListener { clearActiveSearchIfAny() }
        binding.shellStorageEmptyClearBtn.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellStorageEmptyClearBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    railReturnTarget = StorageRailReturnTarget.LIST
                    (activity as? MainActivity)?.returnFocusToRail()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> searchBar?.focusInput(showKeyboard = false) == true || focusFirstChip()
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN,
                -> true
                else -> false
            }
        }
    }

    private fun allPlaceChips(): List<StoragePlace> {
        val visible = visiblePlaces()
        val visiblePaths = visible.mapTo(HashSet(visible.size)) {
            PinnedFoldersStore.normalizeLocalDirPath(it.initialDir.absolutePath)
        }
        val pinnedPlaces = pinnedFolders
            .filter { it.path !in visiblePaths }
            .map { pin ->
                val dir = File(pin.path)
                StoragePlace(id = pin.placeId, label = pin.label, rootDir = dir, initialDir = dir)
            }
        return visible + pinnedPlaces
    }

    private fun populateQuickPlaceChips() {
        val combined = allPlaceChips()
        binding.shellStoragePlacesScroll.isVisible = combined.isNotEmpty()
        if (combined.isEmpty()) {
            binding.shellStoragePlacesScrollbarTrack.isVisible = false
        } else {
            binding.shellStoragePlacesScroll.requestLayout()
        }
        populateStorageQuickPlaceChips(
            context = requireContext(),
            container = binding.shellStoragePlacesRow,
            combined = combined,
            onSelect = ::selectPlace,
            onUnpin = ::promptUnpinLocalFolder,
            onFocused = { index ->
                lastFocusedPlaceIndex = index
                (activity as? MainActivity)?.notifyPaneFocused()
            },
            onStripKey = { keyCode, event, isFirst, isLast ->
                handleStripChipKey(keyCode, event, isFirst, isLast, isTopControlRow = false)
            },
        )
        updateActivePlaceChip()
    }

    private fun promptUnpinLocalFolder(place: StoragePlace) {
        val ctx = context ?: return
        showSettingsConfirmationDialog(
            title = getString(R.string.shell_unpin_folder_title),
            message = getString(R.string.shell_unpin_folder_message, place.label),
            confirmText = getString(R.string.shell_unpin_action),
        ) {
            val row = _binding?.shellStoragePlacesRow
            val focusedIndex = if (row != null) {
                (0 until row.childCount).firstOrNull { row.getChildAt(it).hasFocus() } ?: -1
            } else {
                -1
            }
            if (place.isShortcut) {
                if (!isAdded || _binding == null) return@showSettingsConfirmationDialog
                saveHiddenPresetIds(hiddenPresetIds + place.id)
                finishPlaceUnpin(ctx, place, focusedIndex)
                return@showSettingsConfirmationDialog
            }
            PinnedFoldersStore.removeLocalPinAsync(ctx, place.initialDir.absolutePath) { updated ->
                if (!isAdded || _binding == null) return@removeLocalPinAsync
                pinnedFolders = updated
                finishPlaceUnpin(ctx, place, focusedIndex)
            }
        }
    }

    private fun finishPlaceUnpin(ctx: Context, place: StoragePlace, focusedIndex: Int) {
        val wasActive = activePlaceId == place.id
        val fallback = visiblePlaces().firstOrNull()
        if (wasActive) activePlaceId = fallback?.id
        populateQuickPlaceChips()
        if (wasActive) fallback?.let(::selectPlace)
        if (focusedIndex >= 0 || binding.root.findFocus() == null) {
            val chips = binding.shellStoragePlacesRow
            val target = if (chips.childCount > 0) {
                val safeIdx = if (focusedIndex >= 0) focusedIndex.coerceAtMost(chips.childCount - 1) else 0
                chips.getChildAt(safeIdx)
            } else {
                firstVisibleStorageToolbarButton(binding)
            }
            target.requestFocus()
        }
        Toast.makeText(
            ctx,
            getString(R.string.shell_folder_unpinned_toast, place.label),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun handleStripChipKey(
        keyCode: Int,
        event: KeyEvent,
        isFirstChip: Boolean,
        isLastChip: Boolean,
        isTopControlRow: Boolean,
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when {
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT && isFirstChip -> {
                railReturnTarget = StorageRailReturnTarget.PLACES
                (activity as? MainActivity)?.returnFocusToRail()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && isLastChip -> {
                if (!isTopControlRow) {
                    focusFirstToolbarButton()
                } else {
                    true
                }
            }
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> {
                if (!isTopControlRow) {
                    focusToolbarSearchOrFirst()
                } else {
                    (activity as? MainActivity)?.isCompactLayout() != true
                }
            }
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                val moved = if (isTopControlRow) {
                    focusBelowToolbar()
                } else {
                    searchBar?.takeIf { it.isOpen }?.focusInput(showKeyboard = false) == true ||
                        focusListOrGrantButton()
                }
                moved || true
            }
            else -> false
        }
    }

    private fun handleLeftFromToolbar(): Boolean {
        val b = _binding ?: return false
        val lastPlace = lastVisiblePlaceChip(b)
        if (lastPlace != null) {
            return lastPlace.requestFocus()
        }
        railReturnTarget = StorageRailReturnTarget.TOOLBAR
        (activity as? MainActivity)?.returnFocusToRail()
        return true
    }

    private fun focusFirstToolbarButton(): Boolean {
        val b = _binding ?: return false
        return firstVisibleStorageToolbarButton(b).requestFocus()
    }

    private fun focusToolbarSearchOrFirst(): Boolean {
        val b = _binding ?: return false
        val target = if (b.shellStorageSearchBtn.isVisible) {
            b.shellStorageSearchBtn
        } else {
            firstVisibleStorageToolbarButton(b)
        }
        return target.requestFocus()
    }

    private fun focusBelowToolbar(): Boolean {
        val b = _binding ?: return false
        val returnPos = headerReturnPosition
        if (returnPos >= 0 && b.shellStoragePickerContainer.isVisible) {
            headerReturnPosition = -1
            if (focusPickerRowAt(returnPos)) return true
        }
        return findActiveOrFirstPlaceChip()?.requestFocus() == true ||
            (searchBar?.isOpen == true && searchBar?.focusInput(showKeyboard = false) == true) ||
            focusListOrGrantButton()
    }

    private fun jumpToStorageRow(toBottom: Boolean) {
        val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list) ?: return
        val count = recycler.adapter?.itemCount ?: 0
        if (count == 0) return
        val targetPos = if (toBottom) count - 1 else if (count > 1) 1 else 0
        headerReturnPosition = -1
        focusPickerRowAt(targetPos)
    }

    private fun focusPickerRowAt(position: Int): Boolean {
        val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list) ?: return false
        val count = recycler.adapter?.itemCount ?: 0
        if (count == 0) return false
        val clamped = position.coerceIn(0, count - 1)
        val existing = recycler.findViewHolderForAdapterPosition(clamped)?.itemView
        if (existing != null && existing.isFocusable && existing.isVisible) {
            recycler.scrollToPosition(clamped)
            return existing.requestFocus()
        }
        recycler.scrollToPosition(clamped)
        recycler.post {
            if (!isAdded || _binding == null) return@post
            recycler.findViewHolderForAdapterPosition(clamped)?.itemView?.requestFocus()
        }
        return true
    }

    private fun focusListOrGrantButton(): Boolean {
        val b = _binding ?: return false
        if (b.shellStoragePermissionCard.isVisible) {
            return b.shellStorageGrantBtn.requestFocus()
        }
        if (b.shellStorageEmptySearchCard.isVisible) {
            return b.shellStorageEmptyClearBtn.requestFocus()
        }
        val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list) ?: return false
        return focusFirstRecyclerRow(recycler)
    }

    private fun focusFirstChip(): Boolean {
        return findActiveOrFirstPlaceChip()?.requestFocus() == true ||
            focusToolbarSearchOrFirst()
    }

    private fun findActiveOrFirstPlaceChip(): View? {
        val container = _binding?.shellStoragePlacesRow ?: return null
        if (container.childCount == 0) return null
        if (lastFocusedPlaceIndex in 0 until container.childCount) {
            return container.getChildAt(lastFocusedPlaceIndex)
        }
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child.isActivated) return child
        }
        return container.getChildAt(0)
    }

    private fun ensurePickerFragment(restoreState: Boolean) {
        val existing = childFragmentManager.findFragmentById(R.id.shellStoragePickerContainer)
            as? MPVFilePickerFragment
        val hasPerm = FilePickerFragment.hasPermission(requireContext(), File("/"))
        val fragment = existing ?: MPVFilePickerFragment().also { created ->
            created.setAutoRequestPermission(false)
            created.sortMode = sortMode.toPickerSortMode()
            created.filterPredicate = filterMode.toFileFilter()
            if (hasPerm && (!restoreState || !initializedLocation)) {
                applyInitialPlaceConfig(created)
            }
            childFragmentManager.beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.shellStoragePickerContainer, created, PICKER_CHILD_TAG)
                .commitNow()
        }
        fragment.setAutoRequestPermission(false)
        pickerFragment = fragment
        fragment.view?.let(::wirePickerRecycler)

        if (!hasPerm) {
            showPermissionFallback()
            return
        }
        showPickerContent()
        if (existing != null && (!restoreState || !initializedLocation)) {
            configureInitialLocation(forceReset = true)
        } else if (existing != null) {
            fragment.sortMode = sortMode.toPickerSortMode()
            fragment.filterPredicate = filterMode.toFileFilter()
            onLocationChanged("")
        }
    }

    private fun applyInitialPlaceConfig(fragment: MPVFilePickerFragment) {
        val customDir = resolveCustomDefaultStorageDir(appliedDefaultPathPref)
        if (customDir != null) {
            val matchedPlace = findBestMatchingPlace(visiblePlaces(), customDir)
            if (matchedPlace != null) {
                activePlaceId = matchedPlace.id
                fragment.root = matchedPlace.rootDir
                fragment.setRootLabel(matchedPlace.label)
                fragment.goToDir(customDir)
                updateStorageFolderHeader(customDir, matchedPlace, customDir.absolutePath)
            } else {
                activePlaceId = null
                val label = customDir.name.ifBlank { getString(R.string.shell_nav_storage) }
                fragment.root = customDir
                fragment.setRootLabel(label)
                fragment.goToDir(customDir)
                binding.shellStorageFolder.text = label
            }
            updateActivePlaceChip()
            initializedLocation = true
            return
        }
        val target = activePlace()
        if (target != null) {
            fragment.root = target.rootDir
            fragment.setRootLabel(target.label)
            fragment.goToDir(target.initialDir)
            updateStorageFolderHeader(target.initialDir, target, target.initialDir.absolutePath)
        } else {
            val fallback = Environment.getExternalStorageDirectory()
            if (fallback.canRead()) {
                fragment.root = fallback
                fragment.setRootLabel(getString(R.string.shell_place_internal))
                fragment.goToDir(fallback)
                binding.shellStorageFolder.text = getString(R.string.shell_place_internal)
            } else {
                Toast.makeText(requireContext(), R.string.storage_browser_unavailable, Toast.LENGTH_LONG).show()
            }
        }
        updateActivePlaceChip()
        initializedLocation = true
    }

    private fun configureInitialLocation(forceReset: Boolean) {
        val fragment = pickerFragment ?: return
        fragment.sortMode = sortMode.toPickerSortMode()
        applyCombinedPickerFilter()
        if (!forceReset && fragment.currentDirectory() != null) {
            initializedLocation = true
            onLocationChanged("")
            return
        }
        applyInitialPlaceConfig(fragment)
    }

    private fun selectPlace(place: StoragePlace) {
        activePlaceId = place.id
        if (searchBar?.isOpen == true || searchQuery.isNotEmpty()) {
            closeSearchSilently()
        }
        updateActivePlaceChip()
        val fragment = pickerFragment ?: return
        if (!FilePickerFragment.hasPermission(requireContext(), place.initialDir)) {
            showPermissionFallback()
            fragment.requestStoragePermission()
            return
        }
        showPickerContent()
        fragment.clearNavigationHistory()
        (activity as? MainActivity)?.updateStorageDirectoryDepth(0)
        fragment.root = place.rootDir
        fragment.setRootLabel(place.label)
        fragment.goToDir(place.initialDir)
        updateStorageFolderHeader(place.initialDir, place, place.initialDir.absolutePath)
        updateStorageToolbarState()
    }

    private fun toggleSortMode() {
        sortMode = sortMode.next()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putString(PREF_STORAGE_SORT_MODE, sortMode.prefValue)
            .apply()
        updateControlChipLabels()
        pickerFragment?.sortMode = sortMode.toPickerSortMode()
    }

    private fun toggleFileFilter() {
        filterMode = filterMode.next()
        StorageFilterMode.writeToPrefs(
            PreferenceManager.getDefaultSharedPreferences(requireContext()),
            filterMode,
        )
        updateControlChipLabels()
        applyCombinedPickerFilter()
    }

    private fun openOrToggleSearchBar() {
        val bar = searchBar ?: return
        if (bar.isOpen && searchQuery.isEmpty()) {
            bar.close(clearQuery = true, notifyQueryChange = true)
            return
        }
        bar.openAndFocus(showKeyboard = true)
    }

    private fun setSearchQuery(query: String) {
        if (searchQuery == query) return
        searchQuery = query
        updateControlChipLabels()
        pickerFragment?.setSearchQuery(query)
        updateStorageToolbarState()
    }

    private fun applyCombinedPickerFilter() {
        pickerFragment?.setSearchQuerySilently(searchQuery)
        pickerFragment?.filterPredicate = filterMode.toFileFilter()
    }

    private fun updateControlChipLabels() {
        val b = _binding ?: return
        applyStorageControlChipLabels(b, requireContext(), sortMode, filterMode, searchQuery, searchBar?.isOpen == true)
        updateStorageStatusText()
    }

    private fun updateActivePlaceChip() {
        val container = _binding?.shellStoragePlacesRow ?: return
        applyStorageActivePlaceChip(container, requireContext(), activePlaceId)
    }

    private fun showPermissionFallback() {
        val b = _binding ?: return
        searchBar?.setVisibleForContext(false)
        b.shellStorageEmptySearchCard.isVisible = false
        b.shellStoragePermissionCard.isVisible = true
        if ((activity as? MainActivity)?.isSettingsPaneFocused == true) {
            b.shellStorageGrantBtn.requestFocus()
        }
        b.shellStoragePickerContainer.isVisible = false
        val place = activePlace()
        b.shellStorageFolder.text = place?.label ?: getString(R.string.shell_nav_storage)
        itemCountLabel = ""
        updateStorageToolbarState()
        (activity as? MainActivity)?.updateStorageDirectoryDepth(0)
    }

    private fun showPickerContent() {
        val b = _binding ?: return
        b.shellStoragePermissionCard.isVisible = false
        searchBar?.setVisibleForContext(true)
        b.shellStoragePickerContainer.isVisible = !b.shellStorageEmptySearchCard.isVisible
        updateStorageToolbarState()
    }

    private fun updateStorageFolderHeader(currentDir: File?, place: StoragePlace?, fallbackLocation: String) {
        val b = _binding ?: return
        val title = resolveStorageFolderTitle(currentDir, place, fallbackLocation)
            .ifBlank { getString(R.string.shell_nav_storage) }
        if (b.shellStorageFolder.text.toString() != title) {
            b.shellStorageFolder.text = title
        }
    }

    private fun updateStorageToolbarState() {
        val b = _binding ?: return
        val hasContent = !b.shellStoragePermissionCard.isVisible
        val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list)
        val adapterCount = recycler?.adapter?.itemCount ?: 0
        val realCount = (adapterCount - 1).coerceAtLeast(0)
        val showEmptySearch = hasContent && searchQuery.isNotEmpty() && adapterCount > 0 && realCount == 0
        if (hasContent) updateEmptySearchCard(b, showEmptySearch)
        itemCountLabel = if (hasContent && adapterCount > 0) {
            getString(
                if (realCount == 1) R.string.shell_recent_count_one else R.string.shell_recent_count_other,
                realCount,
            )
        } else {
            ""
        }
        val canGoUp = hasContent && pickerFragment?.isBackTop == false
        val canJump = hasContent && !showEmptySearch && realCount > 1
        b.shellStorageUpBtn.isVisible = canGoUp
        b.shellStorageTopBtn.isVisible = canJump
        b.shellStorageBottomBtn.isVisible = canJump
        b.shellStorageTopDivider.isVisible = canGoUp && canJump
        b.shellStorageNavDivider.isVisible = canGoUp || canJump
        updateStorageStatusText()
    }

    private fun updateEmptySearchCard(b: ShellPaneStorageBinding, showEmptySearch: Boolean) {
        b.shellStorageEmptySearchCard.isVisible = showEmptySearch
        b.shellStoragePickerContainer.isVisible = !showEmptySearch
        if (showEmptySearch) {
            b.shellStorageEmptySearchBody.text = getString(R.string.shell_search_empty_body, searchQuery)
            resetSettingsScrollbarThumb()
        }
    }

    private fun updateStorageStatusText() {
        val b = _binding ?: return
        applyStorageStatusText(b, requireContext(), itemCountLabel)
    }

    private fun activePlace(): StoragePlace? =
        allPlaceChips().firstOrNull { it.id == activePlaceId } ?: visiblePlaces().firstOrNull()

    private fun applyCompactMode(compact: Boolean) {
        val b = _binding ?: return
        applyStorageCompactLayout(b, requireContext(), compact)
    }

    private fun wirePickerRecycler(root: View) {
        wireStoragePickerRecycler(
            root = root,
            thumb = activity?.findViewById(R.id.settingsScrollbarThumb),
            onNotifyFocused = {
                headerReturnPosition = -1
                (activity as? MainActivity)?.notifyPaneFocused()
            },
            onReturnToRail = {
                railReturnTarget = StorageRailReturnTarget.LIST
                (activity as? MainActivity)?.returnFocusToRail()
            },
            onRightToToolbar = { pos ->
                headerReturnPosition = pos
                focusFirstToolbarButton()
            },
            onFocusFirstChip = {
                searchBar?.takeIf { it.isOpen }?.focusInput(showKeyboard = false) == true || focusFirstChip()
            },
            onItemsChanged = {
                if (isAdded && _binding != null) updateStorageToolbarState()
            },
        )
    }

    private companion object {
        const val PICKER_CHILD_TAG = "shell_storage_picker_child"
        const val PREF_STORAGE_SORT_MODE = "storage_sort_mode"
        const val PREF_DEFAULT_FILE_MANAGER_PATH = "default_file_manager_path"
        const val PREF_HIDDEN_PRESET_PLACES = "storage_hidden_preset_places"
        const val STATE_ACTIVE_PLACE_ID = "storage_active_place_id"
        const val STATE_INITIALIZED = "storage_initialized"
        const val CHIP_HEIGHT_DP = 44
        const val CHIP_GAP_DP = 6
        const val CHIP_TEXT_SIZE_SP = 12f
    }
}

@Suppress("LongParameterList")
private fun wireStoragePickerRecycler(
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
private fun handleStoragePickerRowKey(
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

private const val FULL_H_PAD_DP = 24
private const val STORAGE_CHIP_HEIGHT_DP = 44
private const val STORAGE_CHIP_GAP_DP = 6
private const val STORAGE_CHIP_TEXT_SIZE_SP = 12f

@Suppress("LongParameterList")
private fun populateStorageQuickPlaceChips(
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
private const val COMPACT_H_PAD_DP = 12
private const val COMPACT_V_PAD_DP = 12
private const val FULL_V_PAD_DP = 18
private const val BROWSER_BOTTOM_PAD_DP = 8

private fun resolveStorageFolderTitle(
    currentDir: File?,
    place: StoragePlace?,
    fallbackLocation: String,
): String {
    if (currentDir == null) return place?.label ?: fallbackLocation
    val currentPath = currentDir.absolutePath.trimEnd('/')
    val initialPath = place?.initialDir?.absolutePath?.trimEnd('/')
    if (place != null && initialPath == currentPath) return place.label
    val rootPath = place?.rootDir?.absolutePath?.trimEnd('/')
    if (place != null && rootPath == currentPath) return place.label
    return currentDir.name.ifBlank { place?.label ?: currentPath }
}

private enum class StorageRailReturnTarget { LIST, TOOLBAR, PLACES }

private fun firstVisiblePlaceChip(binding: ShellPaneStorageBinding): View? {
    val row = binding.shellStoragePlacesRow
    return (0 until row.childCount)
        .map { row.getChildAt(it) }
        .firstOrNull { it.isVisible && it.isFocusable }
}

private fun lastVisiblePlaceChip(binding: ShellPaneStorageBinding): View? {
    val row = binding.shellStoragePlacesRow
    return (row.childCount - 1 downTo 0)
        .map { row.getChildAt(it) }
        .firstOrNull { it.isVisible && it.isFocusable }
}

private fun storageToolbarButtons(binding: ShellPaneStorageBinding): List<View> = listOf(
    binding.shellStorageUpBtn,
    binding.shellStorageTopBtn,
    binding.shellStorageBottomBtn,
    binding.shellStorageSortBtn,
    binding.shellStorageFilterBtn,
    binding.shellStorageSearchBtn,
    binding.shellStorageRefreshBtn,
)

private fun firstVisibleStorageToolbarButton(binding: ShellPaneStorageBinding): View =
    storageToolbarButtons(binding).firstOrNull { it.isVisible } ?: binding.shellStorageSortBtn

private fun bindStorageToolbarNavigation(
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

private fun applyStorageStatusText(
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

private fun applyStorageControlChipLabels(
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

private fun applyStorageActivePlaceChip(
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
        (chip as? android.widget.TextView)?.setTextColor(if (active) activeColor else dimColor)
    }
}

private fun applyStorageCompactLayout(
    binding: ShellPaneStorageBinding,
    context: Context,
    compact: Boolean,
) {
    val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(context)
    val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_V_PAD_DP).dpToPx(context)
    val botPad = BROWSER_BOTTOM_PAD_DP.dpToPx(context)
    binding.shellStorageRoot.setPadding(hPad, topPad, hPad, botPad)
}

private fun focusFirstRecyclerRow(recycler: RecyclerView): Boolean {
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

private fun computeDirectoryDepth(rootDir: File?, currentDir: File?): Int {
    if (rootDir == null || currentDir == null) return 0
    val rootPath = rootDir.absolutePath.trimEnd('/')
    val currentPath = currentDir.absolutePath.trimEnd('/')
    if (currentPath == rootPath || !currentPath.startsWith("$rootPath/")) return 0
    return currentPath.removePrefix("$rootPath/").split('/').count { it.isNotEmpty() }
}

private fun StorageSortMode.toPickerSortMode(): MPVFilePickerFragment.SortMode = when (this) {
    StorageSortMode.NAME_ASC -> MPVFilePickerFragment.SortMode.NAME_ASC
    StorageSortMode.DATE_DESC -> MPVFilePickerFragment.SortMode.DATE_DESC
    StorageSortMode.SIZE_DESC -> MPVFilePickerFragment.SortMode.SIZE_DESC
}

private fun resolveCustomDefaultStorageDir(rawPath: String?): File? {
    val trimmed = rawPath?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed == "/sdcard" || trimmed == "/sdcard/") return null
    val candidate = File(trimmed)
    val canonical = runCatching { candidate.canonicalFile }.getOrDefault(candidate)
    val primary = Environment.getExternalStorageDirectory()
    val canonicalPrimary = runCatching { primary.canonicalFile }.getOrDefault(primary)
    if (canonical == canonicalPrimary) return null
    return canonical.takeIf { it.isDirectory && it.canRead() }
}

private fun findBestMatchingPlace(places: List<StoragePlace>, dir: File): StoragePlace? {
    val targetPath = dir.absolutePath.trimEnd('/')
    return places
        .filter { place ->
            val rootPath = place.canonicalRootPath
            targetPath == rootPath || targetPath.startsWith("$rootPath/")
        }
        .maxByOrNull { place ->
            val initialPath = place.canonicalInitialPath
            val rootPath = place.canonicalRootPath
            val exactInitialBonus = if (targetPath == initialPath || targetPath.startsWith("$initialPath/")) {
                initialPath.length + INITIAL_DIR_MATCH_BONUS
            } else {
                0
            }
            maxOf(rootPath.length, exactInitialBonus)
        }
}

private const val INITIAL_DIR_MATCH_BONUS = 1000

private fun buildStorageVolumeIntentFilter(): IntentFilter = IntentFilter().apply {
    addAction(Intent.ACTION_MEDIA_MOUNTED)
    addAction(Intent.ACTION_MEDIA_UNMOUNTED)
    addAction(Intent.ACTION_MEDIA_REMOVED)
    addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
    addAction(Intent.ACTION_MEDIA_EJECT)
    addDataScheme("file")
}
