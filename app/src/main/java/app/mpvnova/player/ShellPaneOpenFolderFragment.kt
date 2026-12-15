package app.mpvnova.player

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.util.Predicate
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ShellPaneOpenFolderBinding
import app.mpvnova.player.preferences.showSettingsInputDialog
import `is`.xyz.filepicker.AbstractFilePickerFragment
import `is`.xyz.filepicker.DocumentPickerFragment
import java.io.File
import java.util.concurrent.Executors

@Suppress("TooManyFunctions")
internal class ShellPaneOpenFolderFragment :
    Fragment(R.layout.shell_pane_open_folder),
    ShellFocusablePane,
    AbstractFilePickerFragment.OnFilePickedListener,
    MPVFilePickerFragment.OnLocationChangedListener,
    MPVDocumentPickerFragment.OnRootUpListener,
    MPVDocumentPickerFragment.OnBeforeNavigateListener {
    private var _binding: ShellPaneOpenFolderBinding? = null
    private val binding: ShellPaneOpenFolderBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: SavedTreesAdapter
    private var savedTrees: List<SavedTreeEntry> = emptyList()
    private var activeTreeUri: Uri? = null
    private var activeTreeTitle: String = ""
    private var docFragment: MPVDocumentPickerFragment? = null
    private var filterMode: StorageFilterMode = StorageFilterMode.ALL
    private var searchQuery: String = ""
    private var pendingFocusBrowserList: Boolean = false
    private var pendingFocusSavedIndex: Int? = null
    private var skipNextResumeRefresh: Boolean = false

    private val documentTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null || !isAdded) return@registerForActivityResult
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            openTreeBrowser(uri, treeDisplayName(uri), focusBrowser = true)
            refreshSavedTrees()
        }

    private val pickerLifecycleCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(
            fm: FragmentManager,
            f: Fragment,
            v: View,
            savedInstanceState: Bundle?,
        ) {
            if (f is MPVDocumentPickerFragment) {
                wireDocRecycler(v)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.registerFragmentLifecycleCallbacks(pickerLifecycleCallbacks, false)
        filterMode = StorageFilterMode.readFromPrefs(
            PreferenceManager.getDefaultSharedPreferences(requireContext()),
        )
        savedInstanceState?.getString(STATE_ACTIVE_TREE_URI)?.let { raw ->
            activeTreeUri = Uri.parse(raw)
            activeTreeTitle = savedInstanceState.getString(STATE_ACTIVE_TREE_TITLE).orEmpty()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = ShellPaneOpenFolderBinding.bind(view)
        adapter = SavedTreesAdapter(
            onGrantClick = ::launchDocumentTreePicker,
            onOpenTree = { entry -> openTreeBrowser(entry.uri, entry.title, focusBrowser = true) },
            onRemoveTree = ::releaseTreePermission,
            onLeftFromRow = { (activity as? MainActivity)?.returnFocusToRail() },
            onRowFocused = { (activity as? MainActivity)?.notifyPaneFocused() },
        )
        binding.shellOpenFolderList.itemAnimator = null
        binding.shellOpenFolderList.adapter = adapter
        val focusNotifier = View.OnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        binding.shellOpenFolderBackBtn.onFocusChangeListener = focusNotifier
        binding.shellOpenFolderFilterBtn.onFocusChangeListener = focusNotifier
        binding.shellOpenFolderSearchBtn.onFocusChangeListener = focusNotifier
        binding.shellOpenFolderBackBtn.setOnClickListener {
            closeTreeBrowser(focusList = true)
        }
        binding.shellOpenFolderBackBtn.setOnKeyListener { _, keyCode, event ->
            handleBrowserHeaderKey(keyCode, event, isLeftMost = true, isRightMost = false)
        }
        binding.shellOpenFolderFilterBtn.setOnClickListener { toggleFileFilter() }
        binding.shellOpenFolderFilterBtn.setOnKeyListener { _, keyCode, event ->
            handleBrowserHeaderKey(keyCode, event, isLeftMost = false, isRightMost = false)
        }
        binding.shellOpenFolderSearchBtn.setOnClickListener { openSearchDialog() }
        binding.shellOpenFolderSearchBtn.setOnKeyListener { _, keyCode, event ->
            handleBrowserHeaderKey(keyCode, event, isLeftMost = false, isRightMost = true)
        }

        applyCompactPadding((activity as? MainActivity)?.isCompactLayout() == true)
        skipNextResumeRefresh = true
        WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = true) {
            if (isAdded && _binding != null) {
                docFragment?.notifyWatchIndicatorsChanged()
            }
        }

        val restoredTree = activeTreeUri
        if (restoredTree != null) {
            val label = activeTreeTitle.ifBlank { treeDisplayName(restoredTree) }
            openTreeBrowser(restoredTree, label, focusBrowser = false)
        } else {
            showSavedTreesMode()
        }
        refreshSavedTrees()
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden && _binding != null) {
            syncFilterFromPrefs()
            syncOpenFolderStateToHost()
            if (skipNextResumeRefresh) {
                skipNextResumeRefresh = false
            } else {
                refreshSavedTrees()
                WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = true) {
                    if (isAdded && _binding != null) {
                        docFragment?.notifyWatchIndicatorsChanged()
                    }
                }
            }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            skipNextResumeRefresh = false
            syncFilterFromPrefs()
            syncOpenFolderStateToHost()
            refreshSavedTrees()
            WatchedStatusStore.ensureLoadedAsync(requireContext(), forceReload = true) {
                if (isAdded && _binding != null) {
                    docFragment?.notifyWatchIndicatorsChanged()
                }
            }
        }
    }

    private fun syncOpenFolderStateToHost() {
        val active = activeTreeUri != null
        val depth = if (active && docFragment?.isBackTop == false) 1 else 0
        (activity as? MainActivity)?.updateOpenFolderState(active = active, depth = depth)
    }

    private fun syncFilterFromPrefs() {
        val configured = StorageFilterMode.readFromPrefs(
            PreferenceManager.getDefaultSharedPreferences(requireContext()),
        )
        if (configured != filterMode) {
            filterMode = configured
            updateFilterButtonLabel()
            applyCombinedDocumentFilter()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_TREE_URI, activeTreeUri?.toString())
        outState.putString(STATE_ACTIVE_TREE_TITLE, activeTreeTitle)
    }

    override fun onDestroyView() {
        (activity as? MainActivity)?.updateOpenFolderState(active = false, depth = 0)
        resetSettingsScrollbarThumb()
        docFragment = null
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        childFragmentManager.unregisterFragmentLifecycleCallbacks(pickerLifecycleCallbacks)
        super.onDestroy()
    }

    override fun focusFirstPaneTarget(): Boolean {
        val b = _binding ?: return false
        b.shellOpenFolderBody.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val handled: Boolean
        if (activeTreeUri != null && b.shellOpenFolderBrowserContainer.isVisible) {
            val recycler = docFragment?.view?.findViewById<RecyclerView>(android.R.id.list)
            handled = (recycler != null && focusFirstRow(recycler)) || b.shellOpenFolderBackBtn.requestFocus()
        } else {
            val recycler = b.shellOpenFolderList
            val first = (0 until recycler.childCount)
                .asSequence()
                .map { recycler.getChildAt(it) }
                .firstOrNull { it.isVisible }
                ?.findViewById<View>(R.id.shellActionRowPrimary)
            if (first == null || !first.requestFocus()) {
                recycler.post {
                    recycler.findViewHolderForAdapterPosition(0)
                        ?.itemView
                        ?.findViewById<View>(R.id.shellActionRowPrimary)
                        ?.requestFocus()
                }
            }
            handled = true
        }
        return handled
    }

    override fun onCompactModeChanged(compact: Boolean) {
        applyCompactPadding(compact)
    }

    fun clearActiveSearchIfAny(): Boolean {
        if (activeTreeUri == null || searchQuery.isEmpty()) return false
        setSearchQuery("")
        return true
    }

    fun handleBackAction(): Boolean {
        if (clearActiveSearchIfAny()) return true
        val fragment = docFragment
        if (activeTreeUri == null || fragment == null) return false
        return if (!fragment.isBackTop) {
            fragment.goUp()
            true
        } else {
            closeTreeBrowser(focusList = true)
            true
        }
    }

    override fun onBeforeNavigateToDocument(nextPath: Uri) {
        if (searchQuery.isEmpty()) return
        searchQuery = ""
        updateSearchButtonLabel()
        docFragment?.setFilterPredicateSilently(filterMode.toDocumentPredicate())
    }

    override fun onFilePicked(file: File) = Unit

    override fun onDirPicked(dir: File) = Unit

    override fun onDocumentPicked(uri: Uri, isDir: Boolean) {
        if (isDir) return
        val host = activity as? MainActivity ?: return
        val displayName = docFragment?.getName(uri)?.takeIf { it.isNotBlank() }
        val sourceLabel = activeTreeTitle.ifBlank { getString(R.string.tv_tile_open_folder) }
        ShellPlaybackLauncher.launchDocumentUri(
            context = host,
            uri = uri,
            sourceLabel = sourceLabel,
            treeUri = activeTreeUri,
            displayTitle = displayName,
        ) { intent ->
            host.launchPlayerIntent(intent)
        }
    }

    override fun onRootUpRequested() {
        closeTreeBrowser(focusList = true)
    }

    override fun onCancelled() = Unit

    override fun onLocationChanged(location: String) {
        val b = _binding ?: return
        if (activeTreeUri == null) return
        val atRoot = docFragment?.isBackTop != false
        b.shellOpenFolderTitle.text = activeTreeTitle
        b.shellOpenFolderSubtitle.text = location.ifBlank {
            getString(R.string.shell_open_folder_root_label)
        }
        (activity as? MainActivity)?.updateOpenFolderState(
            active = true,
            depth = if (atRoot) 0 else 1,
        )
        val shouldFocusBrowser = pendingFocusBrowserList
        pendingFocusBrowserList = false
        val needsFocusRecovery = shouldFocusBrowser ||
            ((activity as? MainActivity)?.isSettingsPaneFocused == true && b.root.findFocus() == null)
        if (needsFocusRecovery) {
            b.root.post {
                if (canRestorePaneFocus(forceFocus = shouldFocusBrowser)) {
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

    private fun applyCompactPadding(compact: Boolean) {
        val b = _binding ?: return
        val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(requireContext())
        val topPad = (if (compact) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(requireContext())
        val botPad = (if (compact) COMPACT_V_PAD_DP else FULL_BOT_PAD_DP).dpToPx(requireContext())
        b.shellOpenFolderRoot.setPadding(hPad, topPad, hPad, botPad)
    }

    private fun launchDocumentTreePicker() {
        val context = requireContext()
        if (!hasDocumentTreePicker(context)) {
            Toast.makeText(context, R.string.document_picker_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        try {
            documentTreeLauncher.launch(null)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.document_picker_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshSavedTrees() {
        val appContext = context?.applicationContext ?: return
        IO_EXECUTOR.execute {
            val persisted = appContext.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .sortedByDescending { it.persistedTime }
            val usable = persisted.mapNotNull { perm ->
                val uri = perm.uri
                val ok = runCatching { DocumentPickerFragment.isTreeUsable(appContext, uri) }
                    .getOrDefault(false)
                if (ok) {
                    SavedTreeEntry(uri = uri, title = treeDisplayName(uri))
                } else {
                    null
                }
            }
            MAIN_HANDLER.post {
                if (!isAdded || _binding == null) return@post
                savedTrees = usable
                adapter.submit(savedTrees)
                val targetIndex = pendingFocusSavedIndex
                pendingFocusSavedIndex = null
                if (targetIndex != null && activeTreeUri == null) {
                    val clamped = targetIndex.coerceIn(0, savedTrees.size)
                    binding.shellOpenFolderList.post {
                        _binding?.shellOpenFolderList
                            ?.findViewHolderForAdapterPosition(clamped)
                            ?.itemView
                            ?.findViewById<View>(R.id.shellActionRowPrimary)
                            ?.requestFocus()
                    }
                }
            }
        }
    }

    private fun releaseTreePermission(entry: SavedTreeEntry) {
        val removedPos = savedTrees.indexOfFirst { it.uri == entry.uri }
        pendingFocusSavedIndex = if (removedPos >= 0) removedPos + 1 else 0
        runCatching {
            requireContext().contentResolver.releasePersistableUriPermission(
                entry.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        refreshSavedTrees()
    }

    private fun openTreeBrowser(uri: Uri, title: String, focusBrowser: Boolean) {
        activeTreeUri = uri
        activeTreeTitle = title
        searchQuery = ""
        pendingFocusBrowserList = focusBrowser
        val b = _binding ?: return
        if (focusBrowser) {
            b.shellOpenFolderBody.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            b.shellOpenFolderBody.requestFocus()
        }
        b.shellOpenFolderBrowserContainer.isVisible = true
        b.shellOpenFolderControlsScroll.isVisible = true
        b.shellOpenFolderBackBtn.isVisible = true
        b.shellOpenFolderFilterBtn.isVisible = true
        b.shellOpenFolderSearchBtn.isVisible = true
        b.shellOpenFolderList.isVisible = false
        b.shellOpenFolderTitle.text = title
        b.shellOpenFolderSubtitle.setText(R.string.shell_open_folder_root_label)
        updateFilterButtonLabel()
        updateSearchButtonLabel()

        val existing = childFragmentManager.findFragmentById(R.id.shellOpenFolderBrowserContainer)
            as? MPVDocumentPickerFragment
        val fragment = if (existing != null && existing.getRoot() == uri) {
            existing.filterPredicate = buildCombinedDocumentPredicate()
            existing
        } else {
            MPVDocumentPickerFragment.newInstance(uri).also { created ->
                created.filterPredicate = buildCombinedDocumentPredicate()
                childFragmentManager.beginTransaction()
                    .setReorderingAllowed(true)
                    .replace(R.id.shellOpenFolderBrowserContainer, created, DOC_CHILD_TAG)
                    .commitNow()
            }
        }
        docFragment = fragment
        fragment.view?.let(::wireDocRecycler)
        (activity as? MainActivity)?.updateOpenFolderState(active = true, depth = 0)
        if (focusBrowser) {
            b.shellOpenFolderBrowserContainer.post { focusFirstPaneTarget() }
        }
    }

    private fun closeTreeBrowser(focusList: Boolean) {
        activeTreeUri = null
        activeTreeTitle = ""
        searchQuery = ""
        pendingFocusBrowserList = false
        docFragment = null
        if (focusList) {
            _binding?.let { b ->
                b.shellOpenFolderBody.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                b.shellOpenFolderBody.requestFocus()
            }
        }
        showSavedTreesMode(focusFirst = focusList)
        childFragmentManager.findFragmentById(R.id.shellOpenFolderBrowserContainer)?.let { existing ->
            childFragmentManager.beginTransaction().remove(existing).commitNowAllowingStateLoss()
        }
        (activity as? MainActivity)?.updateOpenFolderState(active = false, depth = 0)
        if (focusList) {
            binding.shellOpenFolderList.post { focusFirstPaneTarget() }
        }
    }

    private fun showSavedTreesMode(focusFirst: Boolean = false) {
        val b = _binding ?: return
        b.shellOpenFolderList.isVisible = true
        if (focusFirst) {
            focusFirstPaneTarget()
        }
        b.shellOpenFolderBrowserContainer.isVisible = false
        b.shellOpenFolderControlsScroll.isVisible = false
        b.shellOpenFolderBackBtn.isVisible = false
        b.shellOpenFolderFilterBtn.isVisible = false
        b.shellOpenFolderSearchBtn.isVisible = false
        b.shellOpenFolderTitle.setText(R.string.tv_tile_open_folder)
        b.shellOpenFolderSubtitle.setText(R.string.shell_open_folder_subtitle)
        if (b.shellOpenFolderList.getTag(R.id.shell_recycler_wired) != true) {
            b.shellOpenFolderList.setTag(R.id.shell_recycler_wired, true)
            activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
                TvScrollbars.bind(b.shellOpenFolderList, thumb)
            }
        }
    }

    private fun toggleFileFilter() {
        filterMode = filterMode.next()
        StorageFilterMode.writeToPrefs(
            PreferenceManager.getDefaultSharedPreferences(requireContext()),
            filterMode,
        )
        updateFilterButtonLabel()
        applyCombinedDocumentFilter()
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
        updateSearchButtonLabel()
        applyCombinedDocumentFilter()
    }

    private fun applyCombinedDocumentFilter() {
        docFragment?.filterPredicate = buildCombinedDocumentPredicate()
    }

    private fun buildCombinedDocumentPredicate(): Predicate<DocumentPickerFragment.Document>? {
        val base = filterMode.toDocumentPredicate()
        val query = searchQuery
        return if (query.isEmpty()) {
            base
        } else {
            Predicate { doc ->
                doc.displayName.contains(query, ignoreCase = true) &&
                    (base == null || base.test(doc))
            }
        }
    }

    private fun updateSearchButtonLabel() {
        val b = _binding ?: return
        val context = requireContext()
        val active = searchQuery.isNotEmpty()
        b.shellOpenFolderSearchBtn.text = if (active) {
            context.getString(R.string.shell_search_chip_active, searchQuery)
        } else {
            context.getString(R.string.shell_search_chip)
        }
        b.shellOpenFolderSearchBtn.isActivated = active
        b.shellOpenFolderSearchBtn.setTextColor(
            resolveAttrOrColor(
                context,
                if (active) R.attr.mpvAccentHot else R.attr.mpvTextDim,
                if (active) R.color.tv_purple_hot else R.color.tv_text_dim,
            ),
        )
    }

    private fun updateFilterButtonLabel() {
        val b = _binding ?: return
        val context = requireContext()
        b.shellOpenFolderFilterBtn.setText(filterMode.labelRes())
        val filterActive = filterMode != StorageFilterMode.ALL
        b.shellOpenFolderFilterBtn.isActivated = filterActive
        b.shellOpenFolderFilterBtn.setTextColor(
            resolveAttrOrColor(
                context,
                if (filterActive) R.attr.mpvAccentHot else R.attr.mpvTextDim,
                if (filterActive) R.color.tv_purple_hot else R.color.tv_text_dim,
            ),
        )
    }

    private fun handleBrowserHeaderKey(
        keyCode: Int,
        event: KeyEvent,
        isLeftMost: Boolean,
        isRightMost: Boolean,
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when {
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT && isLeftMost -> {
                (activity as? MainActivity)?.returnFocusToRail()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && isRightMost -> true
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> (activity as? MainActivity)?.isCompactLayout() != true
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                val recycler = docFragment?.view?.findViewById<RecyclerView>(android.R.id.list)
                if (recycler != null) focusFirstRow(recycler)
                true
            }
            else -> false
        }
    }

    private fun wireDocRecycler(root: View) {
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
            wireDocRow(recycler, recycler.getChildAt(i))
        }
        recycler.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                wireDocRow(recycler, view)
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
    }

    private fun wireDocRow(recycler: RecyclerView, view: View) {
        if (view.getTag(R.id.shell_row_wired) == true) return
        view.setTag(R.id.shell_row_wired, true)
        view.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) (activity as? MainActivity)?.notifyPaneFocused()
        }
        view.setOnKeyListener { child, keyCode, event ->
            handleDocRowKey(recycler, child, keyCode, event)
        }
    }

    private fun handleDocRowKey(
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
                if (recycler.getChildAdapterPosition(row) == 0) {
                    _binding?.shellOpenFolderBackBtn?.requestFocus() == true
                } else {
                    false
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val pos = recycler.getChildAdapterPosition(row)
                val count = recycler.adapter?.itemCount ?: 0
                pos != RecyclerView.NO_POSITION && count > 0 && pos >= count - 1
            }
            else -> false
        }
    }

    private fun focusFirstRow(recycler: RecyclerView): Boolean {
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

    private fun treeDisplayName(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
        val tail = docId.substringAfterLast(':', docId).substringAfterLast('/')
        return tail.ifBlank { uri.lastPathSegment ?: uri.toString() }
    }

    private data class SavedTreeEntry(
        val uri: Uri,
        val title: String,
    )

    private class SavedTreesAdapter(
        private val onGrantClick: () -> Unit,
        private val onOpenTree: (SavedTreeEntry) -> Unit,
        private val onRemoveTree: (SavedTreeEntry) -> Unit,
        private val onLeftFromRow: () -> Unit,
        private val onRowFocused: () -> Unit,
    ) : RecyclerView.Adapter<SavedTreesAdapter.ViewHolder>() {
        private var entries: List<SavedTreeEntry> = emptyList()

        init {
            setHasStableIds(true)
        }

        fun submit(items: List<SavedTreeEntry>) {
            if (entries == items) return
            entries = items
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = entries.size + 1

        override fun getItemId(position: Int): Long =
            if (position == 0) 0L else entries[position - 1].uri.toString().hashCode().toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.shell_item_action_row, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position == 0) {
                holder.bindGrantRow()
            } else {
                holder.bindSavedRow(entries[position - 1], position)
            }
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            private val primary: View = view.findViewById(R.id.shellActionRowPrimary)
            private val title: TextView = view.findViewById(R.id.shellActionRowTitle)
            private val subtitle: TextView = view.findViewById(R.id.shellActionRowSubtitle)
            private val badge: TextView = view.findViewById(R.id.shellActionRowBadge)
            private val removeBtn: ImageButton = view.findViewById(R.id.shellActionRowRemoveBtn)

            fun bindGrantRow() {
                title.setText(R.string.shell_open_folder_grant_title)
                subtitle.setText(R.string.shell_open_folder_grant_subtitle)
                badge.setText(R.string.shell_open_folder_badge_add)
                removeBtn.isVisible = false
                primary.setOnClickListener { onGrantClick() }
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

            fun bindSavedRow(entry: SavedTreeEntry, position: Int) {
                val isLast = position == entries.size
                title.text = entry.title
                subtitle.text = entry.uri.toString()
                badge.setText(R.string.shell_open_folder_badge_saved)
                removeBtn.isVisible = true
                primary.setOnClickListener { onOpenTree(entry) }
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
                        KeyEvent.KEYCODE_DPAD_DOWN -> isLast
                        else -> false
                    }
                }
                removeBtn.setOnClickListener { onRemoveTree(entry) }
                removeBtn.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onRowFocused() }
                removeBtn.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            primary.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> true
                        KeyEvent.KEYCODE_DPAD_DOWN -> isLast
                        else -> false
                    }
                }
            }
        }
    }

    private companion object {
        const val DOC_CHILD_TAG = "shell_open_folder_doc_child"
        const val STATE_ACTIVE_TREE_URI = "open_folder_active_tree_uri"
        const val STATE_ACTIVE_TREE_TITLE = "open_folder_active_tree_title"
        const val FULL_H_PAD_DP = 24
        const val FULL_TOP_PAD_DP = 22
        const val FULL_BOT_PAD_DP = 18
        const val COMPACT_H_PAD_DP = 16
        const val COMPACT_V_PAD_DP = 16

        val IO_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mpvNova-open-folder").apply { isDaemon = true }
        }
        val MAIN_HANDLER = Handler(Looper.getMainLooper())
    }
}
