package app.mpvnova.player

import android.app.Activity
import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.DialogNetworkFilePickerBinding
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkProtocol
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import app.mpvnova.player.network.NetworkServerStore
import app.mpvnova.player.network.NetworkStreamProxy
import kotlin.math.roundToInt

internal enum class NetworkFilePickerMode {
    SUBTITLE,
    AUDIO,
}

@Suppress("TooManyFunctions")
class NetworkFilePickerDialogFragment : DialogFragment() {

    private var _binding: DialogNetworkFilePickerBinding? = null
    private val binding: DialogNetworkFilePickerBinding
        get() = checkNotNull(_binding)

    private lateinit var adapter: NetworkFilePickerAdapter
    private var savedServers: List<NetworkServer> = emptyList()
    private var activeServer: NetworkServer? = null
    private var currentPath: String = ""
    private var rawEntries: List<NetworkEntry> = emptyList()
    private var showAllFiles: Boolean = false
    private var isLoading: Boolean = false
    private var hasLoadedServers: Boolean = false
    private var lastError: String? = null
    private var loadGeneration: Int = 0
    private var resultDelivered: Boolean = false
    private val dirCache = LinkedHashMap<String, List<NetworkEntry>>()
    private val folderAnchors = HashMap<String, String>()
    private val folderLabels = HashMap<String, String>()
    private var lastServerAnchorId: String? = null

    private val showLoadingRunnable = Runnable {
        if (_binding != null && isLoading) {
            parkFocusInBody()
            TvScrollbars.resetThumb(binding.networkPickerScrollbarThumb)
            binding.networkPickerLoading.isVisible = true
            binding.networkPickerList.isVisible = false
            binding.networkPickerStatusCard.isVisible = false
        }
    }

    private val pickerMode: NetworkFilePickerMode
        get() = when (arguments?.getString(ARG_MODE)) {
            NetworkFilePickerMode.AUDIO.name -> NetworkFilePickerMode.AUDIO
            else -> NetworkFilePickerMode.SUBTITLE
        }

    private val requestKey: String
        get() = arguments?.getString(ARG_REQUEST_KEY).orEmpty().ifBlank { DEFAULT_REQUEST_KEY }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        _binding = DialogNetworkFilePickerBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(requireContext())
            .setView(binding.root)
            .create()
        dialog.setOnKeyListener { _, _, _ ->
            (activity as? MPVActivity)?.noteScreensaverActivity()
            false
        }
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!handleNavigateBack()) {
                        isEnabled = false
                        dialog.onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? = _binding?.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val title = arguments?.getString(ARG_TITLE).orEmpty().ifBlank {
            getString(R.string.open_external_sub)
        }
        binding.pickerTitle.text = title
        showAllFiles = savedInstanceState?.getBoolean(STATE_SHOW_ALL, false) ?: false

        adapter = NetworkFilePickerAdapter(
            onServerClick = ::openServerRoot,
            onEntryClick = ::onEntrySelected,
        )
        binding.networkPickerList.layoutManager = LinearLayoutManager(requireContext())
        binding.networkPickerList.adapter = adapter
        binding.networkPickerList.itemAnimator = null
        TvScrollbars.bind(binding.networkPickerList, binding.networkPickerScrollbarThumb)

        bindControls()
        UiFont.applyToViewTree(binding.root)
        AppearanceTheme.applyTextPaletteToViewTree(binding.root)

        val restoredAfterLoad = savedInstanceState?.getBoolean(STATE_HAS_LOADED, false) == true
        val initialServerId = if (restoredAfterLoad) {
            savedInstanceState.getString(STATE_SERVER_ID)
        } else {
            arguments?.getString(ARG_INITIAL_SERVER_ID)
        }
        val initialPath = if (restoredAfterLoad) {
            savedInstanceState.getString(STATE_PATH).orEmpty()
        } else {
            arguments?.getString(ARG_INITIAL_PATH).orEmpty()
        }
        loadSavedServers(initialServerId, initialPath)
    }

    override fun onStart() {
        super.onStart()
        configureDialogWindow()
        (activity as? MPVActivity)?.let { host ->
            dialog?.let { activeDialog -> StackedDialogManager.register(host, activeDialog) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_HAS_LOADED, hasLoadedServers)
        outState.putString(STATE_SERVER_ID, activeServer?.id)
        outState.putString(STATE_PATH, currentPath)
        outState.putBoolean(STATE_SHOW_ALL, showAllFiles)
    }

    override fun onCancel(dialog: DialogInterface) {
        deliverCanceledIfNeeded()
        super.onCancel(dialog)
    }

    override fun onDismiss(dialog: DialogInterface) {
        deliverCanceledIfNeeded()
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        loadGeneration++
        _binding?.root?.removeCallbacks(showLoadingRunnable)
        _binding?.networkPickerScrollbarThumb?.let(TvScrollbars::resetThumb)
        _binding = null
        super.onDestroyView()
    }

    private fun bindControls() {
        binding.cancelBtn.setOnClickListener {
            deliverCanceledIfNeeded()
            dismissAllowingStateLoss()
        }
        binding.allServersBtn.setOnClickListener { showServerList() }
        binding.upBtn.setOnClickListener { navigateUp() }
        binding.topBtn.setOnClickListener { jumpToListEdge(toBottom = false) }
        binding.bottomBtn.setOnClickListener { jumpToListEdge(toBottom = true) }
        binding.refreshBtn.setOnClickListener {
            activeServer?.let { loadDirectory(it, currentPath, forceRefresh = true) }
        }
        binding.filterToggleBtn.setOnClickListener {
            showAllFiles = !showAllFiles
            renderCurrentState(focusList = false)
        }
        binding.networkPickerRetryBtn.setOnClickListener {
            activeServer?.let { loadDirectory(it, currentPath, forceRefresh = true) }
        }
        bindToolbarFocusHints()
    }

    private fun bindToolbarFocusHints() {
        val labeledButtons = listOf(
            binding.upBtn to R.string.network_folder_up,
            binding.topBtn to R.string.network_jump_top,
            binding.bottomBtn to R.string.network_jump_bottom,
            binding.allServersBtn to R.string.network_servers_back,
            binding.refreshBtn to R.string.network_refresh,
        )
        labeledButtons.forEach { (button, labelRes) ->
            button.setOnFocusChangeListener { _, hasFocus ->
                if (_binding == null) return@setOnFocusChangeListener
                if (hasFocus) {
                    binding.actionLabel.setText(labelRes)
                } else if (labeledButtons.none { it.first.hasFocus() }) {
                    binding.actionLabel.text = ""
                }
            }
        }
    }

    private fun jumpToListEdge(toBottom: Boolean) {
        val count = adapter.itemCount
        if (count <= 0) return
        val target = if (toBottom) count - 1 else 0
        focusListPosition(target)
    }

    private fun loadSavedServers(initialServerId: String?, initialPath: String) {
        val gen = ++loadGeneration
        isLoading = true
        binding.root.postDelayed(showLoadingRunnable, LOADING_DELAY_MS)
        NetworkServerStore.loadAllAsync(requireContext()) { allServers ->
            if (!isAdded || _binding == null || gen != loadGeneration) return@loadAllAsync
            binding.root.removeCallbacks(showLoadingRunnable)
            isLoading = false
            hasLoadedServers = true
            savedServers = allServers.filter { it.protocol.supportsFileBrowsing() }
            val startServer = initialServerId?.let { id -> savedServers.firstOrNull { it.id == id } }
            if (startServer != null) {
                activeServer = startServer
                lastServerAnchorId = startServer.id
                loadDirectory(
                    server = startServer,
                    path = initialPath,
                    fallbackToRootOnError = initialPath.isNotEmpty(),
                )
            } else {
                showServerList()
            }
        }
    }

    private fun openServerRoot(server: NetworkServer) {
        activeServer = server
        lastServerAnchorId = server.id
        dirCache.clear()
        folderAnchors.clear()
        folderLabels.clear()
        loadDirectory(server, "")
    }

    private fun showServerList() {
        loadGeneration++
        binding.root.removeCallbacks(showLoadingRunnable)
        parkFocusInBody()
        activeServer = null
        currentPath = ""
        rawEntries = emptyList()
        isLoading = false
        lastError = null
        dirCache.clear()
        folderAnchors.clear()
        folderLabels.clear()
        renderCurrentState(focusList = true)
    }

    private fun parkFocusInBody() {
        val body = _binding?.networkPickerBody ?: return
        body.isFocusable = true
        body.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        body.requestFocus()
    }

    private fun releaseBodyFocus() {
        val body = _binding?.networkPickerBody ?: return
        body.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        body.isFocusable = false
    }

    private fun navigateUp() {
        val server = activeServer ?: return
        if (currentPath.isEmpty()) {
            showServerList()
            return
        }
        val parent = NetworkModels.parentRelativePath(currentPath)
        folderAnchors[parent] = currentPath
        loadDirectory(server, parent)
    }

    private fun loadDirectory(
        server: NetworkServer,
        path: String,
        forceRefresh: Boolean = false,
        fallbackToRootOnError: Boolean = false,
    ) {
        val gen = ++loadGeneration
        val normalized = NetworkModels.normalizeRelativePath(path)
        currentPath = normalized
        binding.root.removeCallbacks(showLoadingRunnable)
        val cached = if (!forceRefresh) dirCache[normalized] else null
        if (cached != null) {
            isLoading = false
            lastError = null
            rawEntries = cached
            renderCurrentState(focusList = true)
            return
        }
        isLoading = true
        lastError = null
        renderChrome()
        updateToolbarListButtons(0)
        binding.root.postDelayed(showLoadingRunnable, LOADING_DELAY_MS)
        NetworkRepository.listDirectoryAsync(
            server = server,
            relativePath = normalized,
            onSuccess = { entries ->
                if (!isAdded || _binding == null || gen != loadGeneration) return@listDirectoryAsync
                binding.root.removeCallbacks(showLoadingRunnable)
                isLoading = false
                lastError = null
                dirCache[normalized] = entries
                rawEntries = entries
                renderCurrentState(focusList = true)
            },
            onError = { message ->
                if (!isAdded || _binding == null || gen != loadGeneration) return@listDirectoryAsync
                binding.root.removeCallbacks(showLoadingRunnable)
                if (fallbackToRootOnError && normalized.isNotEmpty() && !isServerUnreachableError(message)) {
                    loadDirectory(server, "", forceRefresh = true, fallbackToRootOnError = false)
                    return@listDirectoryAsync
                }
                isLoading = false
                rawEntries = emptyList()
                lastError = message
                renderCurrentState(focusList = true)
            },
        )
    }

    private fun onEntrySelected(entry: NetworkEntry) {
        val server = activeServer ?: return
        if (entry.isDirectory) {
            val targetPath = NetworkModels.normalizeRelativePath(entry.path)
            folderAnchors[currentPath] = entry.path
            folderLabels[targetPath] = entry.name
            loadDirectory(server, targetPath)
            return
        }
        val streamUrl = entry.directStreamUrl?.takeIf { it.isNotBlank() } ?: run {
            val networkValues = requireContext().networkOverrides()
            NetworkStreamProxy.setStreamTimeoutSeconds(
                networkValues[NetworkSetting.TIMEOUT]?.toIntOrNull(),
            )
            NetworkStreamProxy.setHttpAcceleratorConfig(
                requireContext().currentHttpAcceleratorConfig(networkValues),
            )
            NetworkStreamProxy.registerFile(server, entry.path, entry.name)
        }
        deliverSuccess(streamUrl, entry.name)
    }

    private fun renderChrome() {
        val server = activeServer
        val browsing = server != null
        binding.pickerServerHeader.isVisible = !browsing
        binding.pickerBrowserHeader.isVisible = browsing
        if (!browsing) {
            binding.actionLabel.text = ""
            return
        }
        val canGoUp = currentPath.isNotEmpty()
        binding.upBtn.isVisible = canGoUp
        binding.allServersBtn.isVisible = savedServers.size > 1
        binding.pickerLocation.text = when {
            currentPath.isEmpty() -> server.displayTitle()
            folderLabels[currentPath] != null -> folderLabels.getValue(currentPath)
            server.protocol == NetworkProtocol.NFS && server.share.isBlank() && '/' !in currentPath ->
                Uri.decode(currentPath)
            else -> currentPath.substringAfterLast('/')
        }
        updateFilterChip()
    }

    private fun updateToolbarListButtons(visibleCount: Int) {
        val browsing = activeServer != null
        val ready = browsing && !isLoading && lastError == null
        binding.pickerItemCount.isVisible = ready
        if (ready) {
            binding.pickerItemCount.text = getString(
                if (visibleCount == 1) R.string.shell_recent_count_one else R.string.shell_recent_count_other,
                visibleCount,
            )
        }
        val canJump = ready && visibleCount > 1
        binding.topDivider.isVisible = canJump && currentPath.isNotEmpty()
        binding.topBtn.isVisible = canJump
        binding.bottomBtn.isVisible = canJump
    }

    private fun updateFilterChip() {
        val labelRes = when {
            showAllFiles -> R.string.shell_filter_all
            pickerMode == NetworkFilePickerMode.AUDIO -> R.string.drawer_section_audio
            else -> R.string.drawer_section_subtitles
        }
        binding.filterToggleBtn.setText(labelRes)
        binding.filterToggleBtn.contentDescription = getString(labelRes)
    }

    private fun renderCurrentState(focusList: Boolean) {
        if (focusList) parkFocusInBody()
        renderChrome()
        binding.networkPickerLoading.isVisible = false
        val server = activeServer
        if (server == null) {
            renderServerRows(focusList)
            return
        }
        val err = lastError
        if (err != null) {
            adapter.submit(emptyList())
            updateToolbarListButtons(0)
            showStatusCard(
                title = getString(R.string.network_error_title),
                body = err,
                showRetry = true,
                focusRetry = focusList,
            )
            return
        }
        val filter = when {
            showAllFiles -> NetworkRepository.PickerFilter.ALL
            pickerMode == NetworkFilePickerMode.AUDIO -> NetworkRepository.PickerFilter.AUDIO
            else -> NetworkRepository.PickerFilter.SUBTITLES
        }
        val visible = NetworkRepository.filterPickerEntries(rawEntries, filter)
        updateToolbarListButtons(visible.size)
        if (visible.isEmpty()) {
            adapter.submit(emptyList())
            showStatusCard(
                title = getString(R.string.network_folder_empty_title),
                body = getString(R.string.network_folder_empty_body),
                showRetry = false,
                focusRetry = false,
            )
            if (focusList) focusFallbackControl() else releaseBodyFocus()
            return
        }
        val ctx = requireContext()
        val rows = visible.map { entry ->
            NetworkPickerRow.EntryRow(entry, adapter.formatEntryMeta(ctx, entry))
        }
        binding.networkPickerStatusCard.isVisible = false
        binding.networkPickerList.isVisible = true
        adapter.submit(rows)
        val anchorPath = folderAnchors.remove(currentPath)
        val targetPos = anchorPath?.let { adapter.indexOfEntryPath(it) }?.takeIf { it >= 0 } ?: 0
        if (focusList) focusListPosition(targetPos) else releaseBodyFocus()
    }

    private fun renderServerRows(focusList: Boolean) {
        if (savedServers.isEmpty()) {
            adapter.submit(emptyList())
            showStatusCard(
                title = getString(R.string.network_empty_title),
                body = getString(R.string.network_empty_body),
                showRetry = false,
                focusRetry = false,
            )
            releaseBodyFocus()
            if (focusList) binding.cancelBtn.post { _binding?.cancelBtn?.requestFocus() }
            return
        }
        binding.networkPickerStatusCard.isVisible = false
        binding.networkPickerList.isVisible = true
        adapter.submit(savedServers.map(NetworkPickerRow::ServerRow))
        val targetPos = lastServerAnchorId?.let { adapter.indexOfServerId(it) }?.takeIf { it >= 0 } ?: 0
        if (focusList) focusListPosition(targetPos) else releaseBodyFocus()
    }

    private fun showStatusCard(title: String, body: String, showRetry: Boolean, focusRetry: Boolean) {
        TvScrollbars.resetThumb(binding.networkPickerScrollbarThumb)
        binding.networkPickerList.isVisible = false
        binding.networkPickerStatusCard.isVisible = true
        binding.networkPickerStatusTitle.text = title
        binding.networkPickerStatusBody.text = body
        binding.networkPickerRetryBtn.isVisible = showRetry
        if (showRetry && focusRetry) {
            binding.networkPickerRetryBtn.post {
                releaseBodyFocus()
                _binding?.networkPickerRetryBtn?.requestFocus()
            }
        } else {
            releaseBodyFocus()
        }
    }

    private fun focusFallbackControl() {
        releaseBodyFocus()
        val target = when {
            binding.filterToggleBtn.isVisible -> binding.filterToggleBtn
            binding.upBtn.isVisible -> binding.upBtn
            binding.allServersBtn.isVisible -> binding.allServersBtn
            else -> binding.cancelBtn
        }
        target.post { if (_binding != null) target.requestFocus() }
    }

    private fun findRowFocusTarget(recycler: RecyclerView, position: Int): View? {
        val itemView = recycler.findViewHolderForAdapterPosition(position)?.itemView
            ?: if (position == 0) recycler.getChildAt(0) else null
        return itemView?.findViewById<View>(R.id.networkServerPrimary) ?: itemView
    }

    private fun focusListPosition(position: Int) {
        val recycler = binding.networkPickerList
        val count = adapter.itemCount
        if (count <= 0) {
            releaseBodyFocus()
            return
        }
        val clamped = position.coerceIn(0, count - 1)
        (recycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(clamped, 0)
        recycler.doOnPreDraw {
            val currentBinding = _binding ?: return@doOnPreDraw
            val liveCount = adapter.itemCount
            if (!isAdded || !currentBinding.networkPickerList.isVisible || liveCount == 0) {
                return@doOnPreDraw
            }
            releaseBodyFocus()
            val liveClamped = clamped.coerceIn(0, liveCount - 1)
            val focusTarget = findRowFocusTarget(currentBinding.networkPickerList, liveClamped)
            if (focusTarget != null) {
                focusTarget.requestFocus()
            } else {
                currentBinding.networkPickerList.scrollToPosition(liveClamped)
                currentBinding.networkPickerList.post {
                    val liveBinding = _binding ?: return@post
                    findRowFocusTarget(liveBinding.networkPickerList, liveClamped)?.requestFocus()
                }
            }
        }
        recycler.invalidate()
    }

    private fun handleNavigateBack(): Boolean {
        val server = activeServer ?: return false
        if (currentPath.isNotEmpty()) {
            navigateUp()
            return true
        }
        if (savedServers.size > 1 && server.protocol.supportsFileBrowsing()) {
            showServerList()
            return true
        }
        return false
    }

    private fun configureDialogWindow() {
        val activeDialog = dialog ?: return
        val context = requireContext()
        AppearanceTheme.applyDialogShellDepth(context, activeDialog)
        AppearanceTheme.applyDialogBackdropDim(context, activeDialog)
        val metrics = resources.displayMetrics
        val maxWidthPx = (DIALOG_MAX_WIDTH_DP * metrics.density).roundToInt()
        val maxHeightPx = (DIALOG_MAX_HEIGHT_DP * metrics.density).roundToInt()
        val width = minOf((metrics.widthPixels * DIALOG_WIDTH_FRACTION).roundToInt(), maxWidthPx)
        val height = minOf((metrics.heightPixels * DIALOG_HEIGHT_FRACTION).roundToInt(), maxHeightPx)
        activeDialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            decorView.setPadding(0, 0, 0, 0)
            setGravity(Gravity.CENTER)
            setLayout(width, height)
        }
    }

    private fun deliverSuccess(path: String, trackTitle: String) {
        if (resultDelivered) return
        resultDelivered = true
        val bundle = Bundle().apply {
            putBoolean(RESULT_OK, true)
            putString(RESULT_PATH, path)
            putString(RESULT_TRACK_TITLE, trackTitle)
        }
        parentFragmentManager.setFragmentResult(requestKey, bundle)
        dismissAllowingStateLoss()
    }

    private fun deliverCanceledIfNeeded() {
        if (resultDelivered) return
        resultDelivered = true
        val bundle = Bundle().apply { putBoolean(RESULT_OK, false) }
        parentFragmentManager.setFragmentResult(requestKey, bundle)
    }

    companion object {
        const val DEFAULT_REQUEST_KEY = "mpvnova.network_file_picker_result"
        const val RESULT_OK = "result_ok"
        const val RESULT_PATH = "path"
        const val RESULT_TRACK_TITLE = EXTRA_EXTERNAL_TRACK_TITLE

        private const val FRAGMENT_TAG = "mpvnova.network_file_picker_dialog"
        private const val ARG_TITLE = "title"
        private const val ARG_MODE = "mode"
        private const val ARG_INITIAL_SERVER_ID = "initial_server_id"
        private const val ARG_INITIAL_PATH = "initial_path"
        private const val ARG_REQUEST_KEY = "request_key"
        private const val STATE_HAS_LOADED = "state_has_loaded"
        private const val STATE_SERVER_ID = "state_server_id"
        private const val STATE_PATH = "state_path"
        private const val STATE_SHOW_ALL = "state_show_all"
        private const val LOADING_DELAY_MS = 200L
        private const val DIALOG_WIDTH_FRACTION = 0.82f
        private const val DIALOG_HEIGHT_FRACTION = 0.84f
        private const val DIALOG_MAX_WIDTH_DP = 860f
        private const val DIALOG_MAX_HEIGHT_DP = 660f

        internal fun show(
            fragmentManager: FragmentManager,
            title: String,
            mode: NetworkFilePickerMode,
            initialServerId: String? = null,
            initialPath: String? = null,
            requestKey: String = DEFAULT_REQUEST_KEY,
        ) {
            if (fragmentManager.isStateSaved) return
            (fragmentManager.findFragmentByTag(FRAGMENT_TAG) as? DialogFragment)?.dismissAllowingStateLoss()
            val fragment = NetworkFilePickerDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_TITLE, title)
                    putString(ARG_MODE, mode.name)
                    if (!initialServerId.isNullOrBlank()) putString(ARG_INITIAL_SERVER_ID, initialServerId)
                    if (!initialPath.isNullOrBlank()) putString(ARG_INITIAL_PATH, initialPath)
                    putString(ARG_REQUEST_KEY, requestKey)
                }
            }
            fragment.show(fragmentManager, FRAGMENT_TAG)
        }

        fun toActivityResult(bundle: Bundle): Pair<Int, Intent?> {
            val ok = bundle.getBoolean(RESULT_OK, false)
            val path = bundle.getString(RESULT_PATH)
            val trackTitle = bundle.getString(RESULT_TRACK_TITLE)
            val intent = Intent().apply {
                if (path != null) putExtra("path", path)
                if (!trackTitle.isNullOrBlank()) putExtra(EXTRA_EXTERNAL_TRACK_TITLE, trackTitle)
            }
            return (if (ok && path != null) Activity.RESULT_OK else Activity.RESULT_CANCELED) to intent
        }
    }
}
