package app.mpvnova.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneStorageBinding
import app.mpvnova.player.preferences.bindHorizontalScrollbar
import app.mpvnova.player.preferences.showSettingsConfirmationDialog
import app.mpvnova.player.preferences.showSettingsInputDialog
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
    MPVFilePickerFragment.OnPermissionGrantedListener,
    FilePickerFragment.OnPermissionRequiredListener {
    private var _binding: ShellPaneStorageBinding? = null
    private val binding: ShellPaneStorageBinding
        get() = checkNotNull(_binding)

    private var pickerFragment: MPVFilePickerFragment? = null
    private var places: List<StoragePlace> = emptyList()
    private var pinnedFolders: List<PinnedLocalFolder> = emptyList()
    private var pinnedFoldersLoaded = false
    private var activePlaceId: String? = null
    private var lastFocusedPlaceIndex: Int = -1
    private var sortMode: StorageSortMode = StorageSortMode.NAME_ASC
    private var filterMode: StorageFilterMode = StorageFilterMode.ALL
    private var searchQuery: String = ""
    private var lastLocationPath: String? = null
    private var initializedLocation = false
    private var pendingInitialListFocus = false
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
        appliedDefaultPathPref = prefs.getString(PREF_DEFAULT_FILE_MANAGER_PATH, null)
        activePlaceId = savedInstanceState?.getString(STATE_ACTIVE_PLACE_ID)
        initializedLocation = savedInstanceState?.getBoolean(STATE_INITIALIZED, false) ?: false
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneStorageBinding.bind(view)
        val restoreState = savedInstanceState != null
        bindHorizontalScrollbar(
            binding.shellStoragePlacesScroll,
            binding.shellStoragePlacesScrollbarTrack,
            binding.shellStoragePlacesScrollbarThumb,
            collapseWhenHidden = true,
        )
        bindControls()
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
                activePlaceId = places.firstOrNull()?.id
            }
            populateQuickPlaceChips()
        }

        val cached = StorageVolumesHelper.cachedPlacesOrNull()
        if (cached != null) {
            places = cached
            if (shouldResetActivePlace(places)) {
                activePlaceId = places.firstOrNull()?.id
            }
            populateQuickPlaceChips()
            ensurePickerFragment(restoreState = restoreState)
        } else {
            StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { loaded ->
                if (!isAdded || _binding == null) return@loadStoragePlacesAsync
                places = loaded
                if (shouldResetActivePlace(places)) {
                    activePlaceId = places.firstOrNull()?.id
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
            runCatching { requireContext().unregisterReceiver(storageVolumeReceiver) }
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

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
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

    private fun shouldResetActivePlace(currentPlaces: List<StoragePlace>): Boolean {
        val active = activePlaceId ?: return true
        if (active.startsWith("pin:")) {
            return pinnedFoldersLoaded && allPlaceChips().none { it.id == active }
        }
        return currentPlaces.none { it.id == active }
    }

    private fun refreshVolumesAndPermission() {
        StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { refreshedPlaces ->
            if (!isAdded || _binding == null) return@loadStoragePlacesAsync
            if (refreshedPlaces.map { it.id } != places.map { it.id }) {
                val prevActive = activePlaceId
                val activeIsPin = prevActive?.startsWith("pin:") == true
                val activeRemoved = prevActive != null && !activeIsPin &&
                    refreshedPlaces.none { it.id == prevActive }
                places = refreshedPlaces
                if (prevActive == null || activeRemoved) {
                    activePlaceId = places.firstOrNull()?.id
                }
                populateQuickPlaceChips()
                if (activeRemoved) {
                    places.firstOrNull()?.let(::selectPlace)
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
        if (b.shellStoragePermissionCard.isVisible) {
            pendingInitialListFocus = false
            return b.shellStorageGrantBtn.requestFocus()
        }
        val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list)
        if (recycler != null && focusFirstRecyclerRow(recycler)) {
            pendingInitialListFocus = false
            return true
        }
        pendingInitialListFocus = true
        return focusFirstChip()
    }

    override fun onCompactModeChanged(compact: Boolean) {
        applyCompactMode(compact)
    }

    fun clearActiveSearchIfAny(): Boolean {
        if (searchQuery.isEmpty()) return false
        setSearchQuery("")
        return true
    }

    fun goUp(): Boolean {
        if (searchQuery.isNotEmpty()) {
            setSearchQuery("")
            return true
        }
        val fragment = pickerFragment ?: return false
        if (_binding?.shellStoragePickerContainer?.isVisible != true || fragment.isBackTop) {
            return false
        }
        fragment.goUp()
        return true
    }

    override fun onFilePicked(file: File) {
        val host = activity as? MainActivity ?: return
        val placeLabel = activePlace()?.label ?: getString(R.string.shell_nav_storage)
        ShellPlaybackLauncher.launchLocalFile(host, file, placeLabel) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    override fun onDirPicked(dir: File) {
        val ctx = context ?: return
        val canonicalDir = runCatching { dir.canonicalFile }.getOrDefault(dir)
        val normalized = PinnedFoldersStore.normalizeLocalDirPath(canonicalDir.absolutePath)
        val label = canonicalDir.name.ifEmpty { normalized }
        val systemPaths = places.mapTo(HashSet(places.size)) { place ->
            val placeCanonical = runCatching { place.initialDir.canonicalPath }
                .getOrDefault(place.initialDir.absolutePath)
            PinnedFoldersStore.normalizeLocalDirPath(placeCanonical)
        }
        if (normalized in systemPaths) {
            Toast.makeText(
                ctx,
                getString(R.string.shell_folder_already_quick_place, label),
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val alreadyPinned = pinnedFolders.any { it.path == normalized }
        val titleRes = if (alreadyPinned) R.string.shell_unpin_folder_title else R.string.shell_pin_folder_title
        val msgRes = if (alreadyPinned) R.string.shell_unpin_folder_message else R.string.shell_pin_folder_message
        val actionRes = if (alreadyPinned) R.string.shell_unpin_action else R.string.shell_pin_action
        showSettingsConfirmationDialog(
            title = getString(titleRes),
            message = getString(msgRes, label),
            confirmText = getString(actionRes),
        ) {
            PinnedFoldersStore.toggleLocalPinAsync(ctx, normalized, label) { pinned, updated ->
                if (!isAdded || _binding == null) return@toggleLocalPinAsync
                pinnedFolders = updated
                if (!pinned && activePlaceId == "pin:$normalized") {
                    activePlaceId = places.firstOrNull()?.id
                }
                populateQuickPlaceChips()
                val msg = getString(
                    if (pinned) R.string.shell_folder_pinned_toast else R.string.shell_folder_unpinned_toast,
                    label,
                )
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onBeforeNavigateToDirectory(nextDir: File) {
        if (searchQuery.isEmpty()) return
        val nextPath = nextDir.absolutePath
        if (lastLocationPath != null && nextPath != lastLocationPath) {
            searchQuery = ""
            updateControlChipLabels()
            pickerFragment?.setFilterPredicateSilently(filterMode.toFileFilter())
        }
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
        val place = activePlace()
        b.shellStorageTitle.text = place?.label ?: getString(R.string.shell_nav_storage)
        b.shellStoragePath.text = currentDir?.absolutePath ?: location
        val depth = if (pickerFragment?.isBackTop != false) {
            0
        } else {
            computeDirectoryDepth(place?.rootDir ?: pickerFragment?.root, currentDir).coerceAtLeast(1)
        }
        if (!isHidden) {
            (activity as? MainActivity)?.updateStorageDirectoryDepth(depth)
        }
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
            if (shouldResetActivePlace(places)) {
                activePlaceId = places.firstOrNull()?.id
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
        binding.shellStorageSortBtn.setOnClickListener { toggleSortMode() }
        binding.shellStorageFilterBtn.setOnClickListener { toggleFileFilter() }
        binding.shellStorageSearchBtn.setOnClickListener { openSearchDialog() }
        binding.shellStorageGrantBtn.setOnClickListener {
            pickerFragment?.requestStoragePermission()
        }
        val focusNotifier = View.OnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellStorageSortBtn.onFocusChangeListener = focusNotifier
        binding.shellStorageFilterBtn.onFocusChangeListener = focusNotifier
        binding.shellStorageSearchBtn.onFocusChangeListener = focusNotifier
        binding.shellStorageGrantBtn.onFocusChangeListener = focusNotifier
        binding.shellStorageGrantBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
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
        binding.shellStorageSortBtn.setOnKeyListener { _, keyCode, event ->
            handleStripChipKey(
                keyCode,
                event,
                isFirstChip = true,
                isLastChip = false,
                isTopControlRow = true,
            )
        }
        binding.shellStorageFilterBtn.setOnKeyListener { _, keyCode, event ->
            handleStripChipKey(
                keyCode,
                event,
                isFirstChip = false,
                isLastChip = false,
                isTopControlRow = true,
            )
        }
        binding.shellStorageSearchBtn.setOnKeyListener { _, keyCode, event ->
            handleStripChipKey(
                keyCode,
                event,
                isFirstChip = false,
                isLastChip = true,
                isTopControlRow = true,
            )
        }
        updateControlChipLabels()
    }

    private fun allPlaceChips(): List<StoragePlace> {
        val systemPaths = places.mapTo(HashSet(places.size)) {
            PinnedFoldersStore.normalizeLocalDirPath(it.initialDir.absolutePath)
        }
        val pinnedPlaces = pinnedFolders
            .filter { it.path !in systemPaths }
            .map { pin ->
                val dir = File(pin.path)
                StoragePlace(id = pin.placeId, label = pin.label, rootDir = dir, initialDir = dir)
            }
        return places + pinnedPlaces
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
            PinnedFoldersStore.removeLocalPinAsync(ctx, place.initialDir.absolutePath) { updated ->
                if (!isAdded || _binding == null) return@removeLocalPinAsync
                pinnedFolders = updated
                val wasActive = activePlaceId == place.id
                if (wasActive) activePlaceId = places.firstOrNull()?.id
                populateQuickPlaceChips()
                if (wasActive) places.firstOrNull()?.let(::selectPlace)
                if (focusedIndex >= 0 || binding.root.findFocus() == null) {
                    val chips = binding.shellStoragePlacesRow
                    val target = if (chips.childCount > 0) {
                        val safeIdx = if (focusedIndex >= 0) focusedIndex.coerceAtMost(chips.childCount - 1) else 0
                        chips.getChildAt(safeIdx)
                    } else {
                        binding.shellStorageSortBtn
                    }
                    target.requestFocus()
                }
                Toast.makeText(
                    ctx,
                    getString(R.string.shell_folder_unpinned_toast, place.label),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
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
                (activity as? MainActivity)?.returnFocusToRail()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && isLastChip -> {
                if (!isTopControlRow) {
                    _binding?.shellStorageSortBtn?.requestFocus() == true
                } else {
                    true
                }
            }
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> {
                if (!isTopControlRow) {
                    _binding?.shellStorageSortBtn?.requestFocus() == true
                } else {
                    (activity as? MainActivity)?.isCompactLayout() != true
                }
            }
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                val moved = if (isTopControlRow) {
                    findActiveOrFirstPlaceChip()?.requestFocus() == true || focusListOrGrantButton()
                } else {
                    focusListOrGrantButton()
                }
                moved || true
            }
            else -> false
        }
    }

    private fun focusListOrGrantButton(): Boolean {
        val b = _binding ?: return false
        if (b.shellStoragePermissionCard.isVisible) {
            return b.shellStorageGrantBtn.requestFocus()
        }
        val recycler = pickerFragment?.view?.findViewById<RecyclerView>(android.R.id.list) ?: return false
        return focusFirstRecyclerRow(recycler)
    }

    private fun focusFirstChip(): Boolean {
        val b = _binding ?: return false
        val target = findActiveOrFirstPlaceChip() ?: b.shellStorageSortBtn
        return target.requestFocus()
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
            val matchedPlace = findBestMatchingPlace(places, customDir)
            if (matchedPlace != null) {
                activePlaceId = matchedPlace.id
                fragment.root = matchedPlace.rootDir
                fragment.setRootLabel(matchedPlace.label)
                fragment.goToDir(customDir)
                binding.shellStorageTitle.text = matchedPlace.label
                binding.shellStoragePath.text = customDir.absolutePath
            } else {
                activePlaceId = null
                val label = customDir.name.ifBlank { getString(R.string.shell_nav_storage) }
                fragment.root = customDir
                fragment.setRootLabel(label)
                fragment.goToDir(customDir)
                binding.shellStorageTitle.text = label
                binding.shellStoragePath.text = customDir.absolutePath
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
            binding.shellStorageTitle.text = target.label
            binding.shellStoragePath.text = target.initialDir.absolutePath
        } else {
            val fallback = Environment.getExternalStorageDirectory()
            if (fallback.canRead()) {
                fragment.root = fallback
                fragment.setRootLabel(getString(R.string.shell_place_internal))
                fragment.goToDir(fallback)
                binding.shellStorageTitle.text = getString(R.string.shell_place_internal)
                binding.shellStoragePath.text = fallback.absolutePath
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
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            updateControlChipLabels()
            pickerFragment?.setFilterPredicateSilently(filterMode.toFileFilter())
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
        binding.shellStorageTitle.text = place.label
        binding.shellStoragePath.text = place.initialDir.absolutePath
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

    private fun openSearchDialog() {
        showSettingsInputDialog(
            title = getString(R.string.shell_search_dialog_title),
            message = getString(R.string.shell_search_dialog_message),
            initialValue = searchQuery,
            inputType = InputType.TYPE_CLASS_TEXT,
            validate = { null },
        ) { value ->
            setSearchQuery(value.trim())
        }
    }

    private fun setSearchQuery(query: String) {
        if (searchQuery == query) return
        searchQuery = query
        updateControlChipLabels()
        applyCombinedPickerFilter()
    }

    private fun applyCombinedPickerFilter() {
        val baseFilter = filterMode.toFileFilter()
        val q = searchQuery
        pickerFragment?.filterPredicate = if (q.isEmpty()) {
            baseFilter
        } else {
            java.io.FileFilter { file ->
                file.name.contains(q, ignoreCase = true) && (baseFilter == null || baseFilter.accept(file))
            }
        }
    }

    private fun updateControlChipLabels() {
        val b = _binding ?: return
        applyStorageControlChipLabels(b, requireContext(), sortMode, filterMode, searchQuery)
    }

    private fun updateActivePlaceChip() {
        val container = _binding?.shellStoragePlacesRow ?: return
        applyStorageActivePlaceChip(container, requireContext(), activePlaceId)
    }

    private fun showPermissionFallback() {
        val b = _binding ?: return
        b.shellStoragePermissionCard.isVisible = true
        if ((activity as? MainActivity)?.isSettingsPaneFocused == true) {
            b.shellStorageGrantBtn.requestFocus()
        }
        b.shellStoragePickerContainer.isVisible = false
        val place = activePlace()
        b.shellStorageTitle.text = place?.label ?: getString(R.string.shell_nav_storage)
        b.shellStoragePath.text = place?.initialDir?.absolutePath.orEmpty()
        (activity as? MainActivity)?.updateStorageDirectoryDepth(0)
    }

    private fun showPickerContent() {
        val b = _binding ?: return
        b.shellStoragePickerContainer.isVisible = true
        b.shellStoragePermissionCard.isVisible = false
    }

    private fun activePlace(): StoragePlace? =
        allPlaceChips().firstOrNull { it.id == activePlaceId } ?: places.firstOrNull()

    private fun applyCompactMode(compact: Boolean) {
        val b = _binding ?: return
        applyStorageCompactLayout(b, requireContext(), compact)
    }

    private fun wirePickerRecycler(root: View) {
        wireStoragePickerRecycler(
            root = root,
            thumb = activity?.findViewById(R.id.settingsScrollbarThumb),
            onNotifyFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
            onReturnToRail = { (activity as? MainActivity)?.returnFocusToRail() },
            onFocusFirstChip = ::focusFirstChip,
        )
    }

    private companion object {
        const val PICKER_CHILD_TAG = "shell_storage_picker_child"
        const val PREF_STORAGE_SORT_MODE = "storage_sort_mode"
        const val PREF_DEFAULT_FILE_MANAGER_PATH = "default_file_manager_path"
        const val STATE_ACTIVE_PLACE_ID = "storage_active_place_id"
        const val STATE_INITIALIZED = "storage_initialized"
        const val CHIP_HEIGHT_DP = 44
        const val CHIP_GAP_DP = 6
        const val CHIP_TEXT_SIZE_SP = 12f
    }
}

private fun wireStoragePickerRecycler(
    root: View,
    thumb: View?,
    onNotifyFocused: () -> Unit,
    onReturnToRail: () -> Unit,
    onFocusFirstChip: () -> Boolean,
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
                handleStoragePickerRowKey(recycler, child, keyCode, event, onReturnToRail, onFocusFirstChip)
            }
        }
    }
    for (i in 0 until recycler.childCount) wireRow(recycler.getChildAt(i))
    recycler.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) = wireRow(view)
        override fun onChildViewDetachedFromWindow(view: View) = Unit
    })
}

private fun handleStoragePickerRowKey(
    recycler: RecyclerView,
    row: View,
    keyCode: Int,
    event: KeyEvent,
    onReturnToRail: () -> Unit,
    onFocusFirstChip: () -> Boolean,
): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN) return false
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            onReturnToRail()
            true
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> true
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
        val isPinned = place.id.startsWith("pin:")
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
            if (isPinned) {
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
private const val FULL_TOP_PAD_DP = 22
private const val FULL_BOT_PAD_DP = 18
private const val COMPACT_H_PAD_DP = 16
private const val COMPACT_V_PAD_DP = 16
private const val FULL_CONTROLS_GAP_DP = 12
private const val TITLE_MIN_WIDTH_DP = 180
private const val COMPACT_CONTROLS_TOP_DP = 12

private fun applyStorageControlChipLabels(
    binding: ShellPaneStorageBinding,
    context: Context,
    sortMode: StorageSortMode,
    filterMode: StorageFilterMode,
    searchQuery: String,
) {
    val sortLabelRes = when (sortMode) {
        StorageSortMode.NAME_ASC -> R.string.shell_sort_name
        StorageSortMode.DATE_DESC -> R.string.shell_sort_date
        StorageSortMode.SIZE_DESC -> R.string.shell_sort_size
    }
    binding.shellStorageSortBtn.setText(sortLabelRes)
    binding.shellStorageFilterBtn.setText(filterMode.labelRes())
    val filterActive = filterMode != StorageFilterMode.ALL
    binding.shellStorageFilterBtn.isActivated = filterActive
    binding.shellStorageFilterBtn.setTextColor(
        resolveAttrOrColor(
            context,
            if (filterActive) R.attr.mpvAccentHot else R.attr.mpvTextDim,
            if (filterActive) R.color.tv_purple_hot else R.color.tv_text_dim,
        ),
    )
    val searchActive = searchQuery.isNotEmpty()
    binding.shellStorageSearchBtn.text = if (searchActive) {
        context.getString(R.string.shell_search_chip_active, searchQuery)
    } else {
        context.getString(R.string.shell_search_chip)
    }
    binding.shellStorageSearchBtn.isActivated = searchActive
    binding.shellStorageSearchBtn.setTextColor(
        resolveAttrOrColor(
            context,
            if (searchActive) R.attr.mpvAccentHot else R.attr.mpvTextDim,
            if (searchActive) R.color.tv_purple_hot else R.color.tv_text_dim,
        ),
    )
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
    val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(context)
    val botPad = (if (compact) COMPACT_V_PAD_DP else FULL_BOT_PAD_DP).dpToPx(context)
    binding.shellStorageRoot.setPadding(hPad, topPad, hPad, botPad)

    val titleParams = binding.shellStorageTitleGroup.layoutParams as ConstraintLayout.LayoutParams
    val controlsParams = binding.shellStorageControlsScroll.layoutParams as ConstraintLayout.LayoutParams
    if (compact) {
        titleParams.width = 0
        titleParams.matchConstraintMinWidth = 0
        titleParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        titleParams.endToStart = ConstraintLayout.LayoutParams.UNSET
        titleParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        titleParams.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        titleParams.bottomToBottom = ConstraintLayout.LayoutParams.UNSET

        controlsParams.width = 0
        controlsParams.constrainedWidth = true
        controlsParams.startToEnd = ConstraintLayout.LayoutParams.UNSET
        controlsParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        controlsParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        controlsParams.topToBottom = R.id.shellStorageTitleGroup
        controlsParams.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
        controlsParams.marginStart = 0
        controlsParams.topMargin = COMPACT_CONTROLS_TOP_DP.dpToPx(context)
    } else {
        titleParams.width = 0
        titleParams.matchConstraintMinWidth = TITLE_MIN_WIDTH_DP.dpToPx(context)
        titleParams.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        titleParams.endToEnd = ConstraintLayout.LayoutParams.UNSET
        titleParams.endToStart = R.id.shellStorageControlsScroll
        titleParams.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        titleParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID

        controlsParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
        controlsParams.constrainedWidth = true
        controlsParams.startToStart = ConstraintLayout.LayoutParams.UNSET
        controlsParams.startToEnd = R.id.shellStorageTitleGroup
        controlsParams.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        controlsParams.topToBottom = ConstraintLayout.LayoutParams.UNSET
        controlsParams.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        controlsParams.horizontalBias = 1.0f
        controlsParams.marginStart = FULL_CONTROLS_GAP_DP.dpToPx(context)
        controlsParams.topMargin = 0
    }
    binding.shellStorageTitleGroup.layoutParams = titleParams
    binding.shellStorageControlsScroll.layoutParams = controlsParams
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
