package app.mpvnova.player

import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneStorageBinding
import `is`.xyz.filepicker.AbstractFilePickerFragment
import `is`.xyz.filepicker.FilePickerFragment
import java.io.File
import java.io.FileFilter

@Suppress("TooManyFunctions")
internal class ShellPaneStorageFragment :
    Fragment(R.layout.shell_pane_storage),
    ShellFocusablePane,
    AbstractFilePickerFragment.OnFilePickedListener,
    MPVFilePickerFragment.OnLocationChangedListener,
    MPVFilePickerFragment.OnPermissionGrantedListener,
    FilePickerFragment.OnPermissionRequiredListener {
    private var _binding: ShellPaneStorageBinding? = null
    private val binding: ShellPaneStorageBinding
        get() = checkNotNull(_binding)

    private var pickerFragment: MPVFilePickerFragment? = null
    private var places: List<StoragePlace> = emptyList()
    private var activePlaceId: String? = null
    private var sortMode: StorageSortMode = StorageSortMode.NAME_ASC
    private var mediaOnlyFilter: Boolean = false
    private var initializedLocation = false
    private var pendingInitialListFocus = false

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
        mediaOnlyFilter = prefs.getBoolean(PREF_FILTER_STATE, false)
        activePlaceId = savedInstanceState?.getString(STATE_ACTIVE_PLACE_ID)
        initializedLocation = savedInstanceState?.getBoolean(STATE_INITIALIZED, false) ?: false
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneStorageBinding.bind(view)
        val restoreState = savedInstanceState != null
        bindControls()
        applyShellTextTreatment(binding.root)
        applyCompactMode((activity as? MainActivity)?.isCompactLayout() == true)

        val cached = StorageVolumesHelper.cachedPlacesOrNull()
        if (cached != null) {
            places = cached
            if (activePlaceId == null || places.none { it.id == activePlaceId }) {
                activePlaceId = places.firstOrNull()?.id
            }
            populateQuickPlaceChips()
            ensurePickerFragment(restoreState = restoreState)
        } else {
            StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { loaded ->
                if (!isAdded || _binding == null) return@loadStoragePlacesAsync
                places = loaded
                if (activePlaceId == null || places.none { it.id == activePlaceId }) {
                    activePlaceId = places.firstOrNull()?.id
                }
                populateQuickPlaceChips()
                ensurePickerFragment(restoreState = restoreState)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null || isHidden) return
        syncFilterFromPrefs()
        refreshVolumesAndPermission()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            syncFilterFromPrefs()
            syncStorageDepthToHost()
            refreshVolumesAndPermission()
        }
    }

    private fun syncFilterFromPrefs() {
        val configured = PreferenceManager.getDefaultSharedPreferences(requireContext())
            .getBoolean(PREF_FILTER_STATE, false)
        if (configured != mediaOnlyFilter) {
            mediaOnlyFilter = configured
            updateControlChipLabels()
            pickerFragment?.filterPredicate = if (mediaOnlyFilter) MEDIA_FILE_FILTER else null
        }
    }

    private fun refreshVolumesAndPermission() {
        StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { refreshedPlaces ->
            if (!isAdded || _binding == null) return@loadStoragePlacesAsync
            if (refreshedPlaces.map { it.id } != places.map { it.id }) {
                places = refreshedPlaces
                if (activePlaceId == null || places.none { it.id == activePlaceId }) {
                    activePlaceId = places.firstOrNull()?.id
                }
                populateQuickPlaceChips()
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

    fun goUp(): Boolean {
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

    override fun onDirPicked(dir: File) = Unit

    override fun onDocumentPicked(uri: Uri, isDir: Boolean) = Unit

    override fun onCancelled() {
        if (!isAdded || _binding == null) return
        if (!FilePickerFragment.hasPermission(requireContext(), File("/"))) {
            showPermissionFallback()
        }
    }

    override fun onLocationChanged(location: String) {
        val b = _binding ?: return
        val currentDir = pickerFragment?.currentDirectory()
        val place = activePlace()
        b.shellStorageTitle.text = place?.label ?: getString(R.string.shell_nav_storage)
        b.shellStoragePath.text = currentDir?.absolutePath ?: location
        val depth = if (pickerFragment?.isBackTop != false) {
            0
        } else {
            computeDirectoryDepth(place?.rootDir ?: pickerFragment?.root, currentDir).coerceAtLeast(1)
        }
        (activity as? MainActivity)?.updateStorageDirectoryDepth(depth)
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
        return isAdded && host.isSettingsPaneFocused && (forceFocus || root.findFocus() == null)
    }

    override fun onStoragePermissionGranted() {
        if (!isAdded || _binding == null) return
        StorageVolumesHelper.loadStoragePlacesAsync(requireContext()) { loaded ->
            if (!isAdded || _binding == null) return@loadStoragePlacesAsync
            places = loaded
            if (activePlaceId == null || places.none { it.id == activePlaceId }) {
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
        binding.shellStorageGrantBtn.setOnClickListener {
            pickerFragment?.requestStoragePermission()
        }
        val focusNotifier = View.OnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellStorageSortBtn.onFocusChangeListener = focusNotifier
        binding.shellStorageFilterBtn.onFocusChangeListener = focusNotifier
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
            handleStripChipKey(keyCode, event, isFirstChip = places.isEmpty(), isLastChip = false)
        }
        binding.shellStorageFilterBtn.setOnKeyListener { _, keyCode, event ->
            handleStripChipKey(keyCode, event, isFirstChip = false, isLastChip = true)
        }
        updateControlChipLabels()
    }

    private fun populateQuickPlaceChips() {
        val container = binding.shellStoragePlacesRow
        container.removeAllViews()
        val marginEnd = CHIP_GAP_DP.dpToPx(requireContext())
        places.forEachIndexed { index, place ->
            val chip = OutlinedButton(requireContext()).apply {
                text = place.label
                isAllCaps = false
                isSingleLine = true
                isFocusable = true
                isClickable = true
                minWidth = 0
                minimumWidth = 0
                minHeight = CHIP_HEIGHT_DP.dpToPx(context)
                minimumHeight = minHeight
                textSize = CHIP_TEXT_SIZE_SP
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(context.colorFromRes(R.color.tv_text))
                setBackgroundResource(R.drawable.bg_shell_chip)
                stateListAnimator = null
                setPadding(CHIP_H_PAD_DP.dpToPx(context), 0, CHIP_H_PAD_DP.dpToPx(context), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    CHIP_HEIGHT_DP.dpToPx(context),
                ).apply {
                    if (index < places.lastIndex) this.marginEnd = marginEnd
                }
                tag = place.id
                setOnClickListener { selectPlace(place) }
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
                }
                setOnKeyListener { _, keyCode, event ->
                    handleStripChipKey(keyCode, event, isFirstChip = index == 0, isLastChip = false)
                }
            }
            container.addView(chip)
        }
        applyShellTextTreatment(container)
        updateActivePlaceChip()
    }

    private fun handleStripChipKey(
        keyCode: Int,
        event: KeyEvent,
        isFirstChip: Boolean,
        isLastChip: Boolean,
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when {
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT && isFirstChip -> {
                (activity as? MainActivity)?.returnFocusToRail()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && isLastChip -> true
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> (activity as? MainActivity)?.isCompactLayout() != true
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                focusListOrGrantButton()
                true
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
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child.isActivated) return child
        }
        return if (container.childCount > 0) container.getChildAt(0) else null
    }

    private fun ensurePickerFragment(restoreState: Boolean) {
        val existing = childFragmentManager.findFragmentById(R.id.shellStoragePickerContainer)
            as? MPVFilePickerFragment
        val hasPerm = FilePickerFragment.hasPermission(requireContext(), File("/"))
        val fragment = existing ?: MPVFilePickerFragment().also { created ->
            created.setAutoRequestPermission(false)
            created.sortMode = sortMode.toPickerSortMode()
            created.filterPredicate = if (mediaOnlyFilter) MEDIA_FILE_FILTER else null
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
            fragment.filterPredicate = if (mediaOnlyFilter) MEDIA_FILE_FILTER else null
            onLocationChanged("")
        }
    }

    private fun applyInitialPlaceConfig(fragment: MPVFilePickerFragment) {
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
        fragment.filterPredicate = if (mediaOnlyFilter) MEDIA_FILE_FILTER else null
        if (!forceReset && fragment.currentDirectory() != null) {
            initializedLocation = true
            onLocationChanged("")
            return
        }
        applyInitialPlaceConfig(fragment)
    }

    private fun selectPlace(place: StoragePlace) {
        activePlaceId = place.id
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
        sortMode = if (sortMode == StorageSortMode.NAME_ASC) {
            StorageSortMode.DATE_DESC
        } else {
            StorageSortMode.NAME_ASC
        }
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putString(PREF_STORAGE_SORT_MODE, sortMode.prefValue)
            .apply()
        updateControlChipLabels()
        pickerFragment?.sortMode = sortMode.toPickerSortMode()
    }

    private fun toggleFileFilter() {
        mediaOnlyFilter = !mediaOnlyFilter
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putBoolean(PREF_FILTER_STATE, mediaOnlyFilter)
            .apply()
        updateControlChipLabels()
        pickerFragment?.filterPredicate = if (mediaOnlyFilter) MEDIA_FILE_FILTER else null
    }

    private fun updateControlChipLabels() {
        val b = _binding ?: return
        val context = requireContext()
        b.shellStorageSortBtn.setText(
            if (sortMode == StorageSortMode.NAME_ASC) R.string.shell_sort_name else R.string.shell_sort_date,
        )
        b.shellStorageFilterBtn.setText(
            if (mediaOnlyFilter) R.string.shell_filter_media else R.string.shell_filter_all,
        )
        b.shellStorageFilterBtn.isActivated = mediaOnlyFilter
        b.shellStorageFilterBtn.setTextColor(
            resolveAttrOrColor(
                context,
                if (mediaOnlyFilter) R.attr.mpvAccentHot else R.attr.mpvTextDim,
                if (mediaOnlyFilter) R.color.tv_purple_hot else R.color.tv_text_dim,
            ),
        )
    }

    private fun updateActivePlaceChip() {
        val container = _binding?.shellStoragePlacesRow ?: return
        val context = requireContext()
        val activeColor = resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
        val dimColor = resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
        for (i in 0 until container.childCount) {
            val chip = container.getChildAt(i)
            val active = chip.tag == activePlaceId
            chip.isActivated = active
            (chip as? android.widget.TextView)?.setTextColor(if (active) activeColor else dimColor)
        }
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
        places.firstOrNull { it.id == activePlaceId } ?: places.firstOrNull()

    private fun applyCompactMode(compact: Boolean) {
        val b = _binding ?: return
        val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(requireContext())
        val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(requireContext())
        val botPad = (if (compact) COMPACT_V_PAD_DP else FULL_BOT_PAD_DP).dpToPx(requireContext())
        b.shellStorageRoot.setPadding(hPad, topPad, hPad, botPad)

        b.shellStorageHeaderRow.orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val titleParams = b.shellStorageTitleGroup.layoutParams as LinearLayout.LayoutParams
        val controlsParams = b.shellStorageControlsScroll.layoutParams as LinearLayout.LayoutParams
        if (compact) {
            titleParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            titleParams.weight = 0f
            controlsParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            controlsParams.marginStart = 0
            controlsParams.topMargin = COMPACT_CONTROLS_TOP_DP.dpToPx(requireContext())
        } else {
            titleParams.width = 0
            titleParams.weight = 1f
            controlsParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
            controlsParams.marginStart = FULL_CONTROLS_GAP_DP.dpToPx(requireContext())
            controlsParams.topMargin = 0
        }
        b.shellStorageTitleGroup.layoutParams = titleParams
        b.shellStorageControlsScroll.layoutParams = controlsParams
    }

    private fun wirePickerRecycler(root: View) {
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
        activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
            TvScrollbars.bind(recycler, thumb)
        }
        for (i in 0 until recycler.childCount) {
            wirePickerRow(recycler, recycler.getChildAt(i))
        }
        recycler.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                wirePickerRow(recycler, view)
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
    }

    private fun wirePickerRow(recycler: RecyclerView, view: View) {
        if (view.getTag(R.id.shell_row_wired) == true) return
        view.setTag(R.id.shell_row_wired, true)
        applyShellTextTreatment(view)
        view.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        view.setOnKeyListener { child, keyCode, event ->
            handlePickerRowKey(recycler, child, keyCode, event)
        }
    }

    private fun handlePickerRowKey(
        recycler: RecyclerView,
        row: View,
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                (activity as? MainActivity)?.returnFocusToRail()
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            KeyEvent.KEYCODE_DPAD_UP -> {
                val pos = recycler.getChildAdapterPosition(row)
                if (pos == 0) focusFirstChip() else false
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val pos = recycler.getChildAdapterPosition(row)
                val count = recycler.adapter?.itemCount ?: 0
                pos != RecyclerView.NO_POSITION && count > 0 && pos >= count - 1
            }
            else -> false
        }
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
    }

    private companion object {
        const val PICKER_CHILD_TAG = "shell_storage_picker_child"
        const val PREF_STORAGE_SORT_MODE = "storage_sort_mode"
        const val PREF_FILTER_STATE = "MainActivity_filter_state"
        const val STATE_ACTIVE_PLACE_ID = "storage_active_place_id"
        const val STATE_INITIALIZED = "storage_initialized"
        const val CHIP_HEIGHT_DP = 44
        const val CHIP_H_PAD_DP = 12
        const val CHIP_GAP_DP = 6
        const val CHIP_TEXT_SIZE_SP = 12f
        const val FULL_H_PAD_DP = 24
        const val FULL_TOP_PAD_DP = 22
        const val FULL_BOT_PAD_DP = 18
        const val COMPACT_H_PAD_DP = 16
        const val COMPACT_V_PAD_DP = 16
        const val COMPACT_CONTROLS_TOP_DP = 10
        const val FULL_CONTROLS_GAP_DP = 16

        val MEDIA_FILE_FILTER = FileFilter { file ->
            file.isDirectory || Utils.MEDIA_EXTENSIONS.contains(file.extension.lowercase())
        }
    }
}
