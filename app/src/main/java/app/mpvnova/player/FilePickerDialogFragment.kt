package app.mpvnova.player

import android.app.Activity
import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.DialogFilePickerBinding
import `is`.xyz.filepicker.AbstractFilePickerFragment
import `is`.xyz.filepicker.FilePickerFragment
import java.io.File
import java.io.FileFilter
import kotlin.math.roundToInt

@Suppress("TooManyFunctions")
class FilePickerDialogFragment :
    DialogFragment(),
    AbstractFilePickerFragment.OnFilePickedListener,
    MPVFilePickerFragment.OnLocationChangedListener,
    MPVFilePickerFragment.OnPermissionGrantedListener,
    FilePickerFragment.OnPermissionRequiredListener {

    private var _binding: DialogFilePickerBinding? = null
    private val binding: DialogFilePickerBinding
        get() = checkNotNull(_binding)

    private var pickerFragment: MPVFilePickerFragment? = null
    private var resultDelivered = false
    private var initializedContent = false

    private val pickerMode: Int
        get() = arguments?.getInt(ARG_MODE, MODE_FILE_PICKER) ?: MODE_FILE_PICKER

    private val requestKey: String
        get() = arguments?.getString(ARG_REQUEST_KEY).orEmpty().ifBlank { DEFAULT_REQUEST_KEY }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val inflater = LayoutInflater.from(requireContext())
        _binding = DialogFilePickerBinding.inflate(inflater)
        val dialog = AlertDialog.Builder(requireContext())
            .setView(binding.root)
            .create()
        dialog.setOnKeyListener { _, keyCode, event ->
            handleDialogKeyEvent(keyCode, event)
        }
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        return _binding?.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initializedContent = savedInstanceState?.getBoolean(STATE_INITIALIZED, false) ?: false
        val title = arguments?.getString(ARG_TITLE).orEmpty().ifBlank {
            getString(R.string.file_picker_title)
        }
        binding.pickerTitle.text = title
        binding.selectFolderBtn.isVisible = pickerMode == MODE_FOLDER_PICKER
        binding.filterToggleBtn.isVisible =
            pickerMode != MODE_FOLDER_PICKER && pickerMode != MODE_SHADER_FILE_PICKER

        bindActions()
        populateVolumeChips()
        ensurePickerFragment(restoreState = savedInstanceState != null)
        UiFont.applyToViewTree(binding.root)
        AppearanceTheme.applyTextPaletteToViewTree(binding.root)
    }

    override fun onStart() {
        super.onStart()
        configureDialogWindow()
        (activity as? MPVActivity)?.let { host ->
            dialog?.let { activeDialog ->
                StackedDialogManager.register(host, activeDialog)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (binding.permissionFallbackContainer.isVisible &&
            FilePickerFragment.hasPermission(requireContext(), File("/"))
        ) {
            onStoragePermissionGranted()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_INITIALIZED, initializedContent)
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
        _binding = null
        pickerFragment = null
        super.onDestroyView()
    }

    override fun onFilePicked(file: File) {
        deliverSuccess(
            path = file.absolutePath,
            localFile = file.canQueueFromSelectedDirectory(),
        )
    }

    override fun onDirPicked(dir: File) {
        deliverSuccess(path = dir.absolutePath, localFile = false)
    }

    override fun onDocumentPicked(uri: Uri, isDir: Boolean) = Unit

    override fun onCancelled() {
        if (!isAdded) return
        if (!FilePickerFragment.hasPermission(requireContext(), File("/"))) {
            showPermissionFallback()
        } else {
            deliverCanceledIfNeeded()
            dismissAllowingStateLoss()
        }
    }

    override fun onLocationChanged(location: String) {
        if (_binding != null) {
            binding.pickerLocation.text = location.ifEmpty { getString(R.string.file_picker_title) }
        }
    }

    override fun onStoragePermissionGranted() {
        if (!isAdded || _binding == null) return
        showPickerContent()
        configureInitialLocation(forceReset = !initializedContent)
    }

    override fun onStoragePermissionRequired(path: File) {
        if (!isAdded || _binding == null) return
        showPermissionFallback()
    }

    private fun bindActions() {
        binding.cancelBtn.setOnClickListener {
            deliverCanceledIfNeeded()
            dismissAllowingStateLoss()
        }
        binding.selectFolderBtn.setOnClickListener {
            pickerFragment?.currentDirectory()?.let(::onDirPicked)
        }
        binding.filterToggleBtn.setOnClickListener {
            toggleFileFilter()
        }
        binding.grantPermissionBtn.setOnClickListener {
            pickerFragment?.requestStoragePermission()
        }
    }

    private fun ensurePickerFragment(restoreState: Boolean) {
        val existing = childFragmentManager.findFragmentById(R.id.filePickerFragmentContainer)
            as? MPVFilePickerFragment
        val fragment = existing ?: MPVFilePickerFragment().also { created ->
            created.setAutoRequestPermission(false)
            childFragmentManager.beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.filePickerFragmentContainer, created, PICKER_CHILD_TAG)
                .commitNow()
        }
        fragment.setAutoRequestPermission(false)
        pickerFragment = fragment

        if (!FilePickerFragment.hasPermission(requireContext(), File("/"))) {
            showPermissionFallback()
            return
        }
        showPickerContent()
        if (!restoreState || !initializedContent) {
            configureInitialLocation(forceReset = true)
        } else {
            updateFilterToggleLabel()
        }
    }

    private fun configureInitialLocation(forceReset: Boolean) {
        val fragment = pickerFragment ?: return
        applyConfiguredFilter(fragment)
        updateFilterToggleLabel()
        if (!forceReset && fragment.currentDirectory() != null) {
            initializedContent = true
            return
        }
        val (initialDir, explicit) = resolveDefaultDirectory()
        val volumes = loadAvailableVolumes()
        val preferredVolume = volumes.find { initialDir.startsWith(it.path) }
        val targetVolume = preferredVolume ?: volumes.firstOrNull()
        val usableDefault = preferredVolume != null && initialDir.isDirectory && initialDir.canRead()
        if (targetVolume != null) {
            fragment.root = targetVolume.path
            fragment.setRootLabel(targetVolume.description)
            fragment.goToDir(if (usableDefault) initialDir else targetVolume.path)
        } else {
            openFallbackStorage(fragment, initialDir, explicit)
        }
        updateActiveVolumeChip()
        initializedContent = true
    }

    private fun openFallbackStorage(
        fragment: MPVFilePickerFragment,
        defaultPath: File,
        @Suppress("UNUSED_PARAMETER") explicit: Boolean,
    ) {
        val primary = Environment.getExternalStorageDirectory()
        val target = defaultPath.takeIf { it.canRead() } ?: primary.takeIf { it.canRead() }
        if (target == null) {
            Toast.makeText(requireContext(), R.string.storage_browser_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        fragment.root = if (target.startsWith(primary)) primary else target
        fragment.setRootLabel(getString(R.string.tv_tile_storage))
        fragment.goToDir(target)
    }

    private fun resolveDefaultDirectory(): Pair<File, Boolean> {
        val explicitArg = arguments?.getString(ARG_DEFAULT_PATH)?.takeIf { it.isNotBlank() }
        val primaryPath = Environment.getExternalStorageDirectory().path
        val pathStr = explicitArg ?: PreferenceManager.getDefaultSharedPreferences(requireContext())
            .getString(PREF_DEFAULT_FILE_MANAGER_PATH, primaryPath)
        val hasExplicit = !explicitArg.isNullOrBlank() || isCustomDefaultPath(pathStr, primaryPath)
        val configured = File(pathStr?.takeIf { it.isNotBlank() } ?: primaryPath)
        val canonical = runCatching { configured.canonicalFile }.getOrDefault(configured)
        return canonical to hasExplicit
    }

    private fun isCustomDefaultPath(pathStr: String?, primaryPath: String): Boolean {
        if (pathStr.isNullOrBlank()) return false
        return pathStr != "/sdcard" && pathStr != primaryPath
    }

    private fun populateVolumeChips() {
        val container = binding.volumeChipsContainer
        container.removeAllViews()
        val volumes = loadAvailableVolumes()
        binding.volumeChipsScroll.isVisible = volumes.isNotEmpty()
        val marginEnd = dp(CHIP_MARGIN_END_DP)
        volumes.forEachIndexed { index, volume ->
            val chip = OutlinedButton(requireContext()).apply {
                text = volume.description
                isAllCaps = false
                isSingleLine = true
                isFocusable = true
                isClickable = true
                textSize = CHIP_TEXT_SIZE_SP
                setTextColor(requireContext().getColor(R.color.tv_text))
                setBackgroundResource(R.drawable.bg_list_row)
                stateListAnimator = null
                setPadding(dp(CHIP_H_PADDING_DP), 0, dp(CHIP_H_PADDING_DP), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(CHIP_HEIGHT_DP),
                ).apply {
                    if (index < volumes.lastIndex) this.marginEnd = marginEnd
                }
                tag = volume.path.absolutePath
                setOnClickListener {
                    selectVolume(volume)
                }
            }
            container.addView(chip)
        }
        updateActiveVolumeChip()
        UiFont.applyToViewTree(container)
        AppearanceTheme.applyTextPaletteToViewTree(container)
    }

    private fun updateActiveVolumeChip() {
        val activeRoot = pickerFragment?.root?.absolutePath
        val container = binding.volumeChipsContainer
        for (index in 0 until container.childCount) {
            val chip = container.getChildAt(index)
            chip.isActivated = activeRoot != null && chip.tag == activeRoot
        }
    }

    private fun selectVolume(volume: Utils.StoragePath) {
        val fragment = pickerFragment ?: return
        if (!FilePickerFragment.hasPermission(requireContext(), volume.path)) {
            showPermissionFallback()
            fragment.requestStoragePermission()
            return
        }
        showPickerContent()
        fragment.root = volume.path
        fragment.setRootLabel(volume.description)
        fragment.goToDir(volume.path)
        updateActiveVolumeChip()
    }

    private fun loadAvailableVolumes(): List<Utils.StoragePath> {
        val context = requireContext()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { Utils.getStorageVolumes(context) }
                .onFailure { Log.w(TAG, "Failed to enumerate storage volumes", it) }
                .getOrDefault(emptyList())
        } else {
            val primary = Environment.getExternalStorageDirectory()
            if (primary.canRead()) {
                listOf(Utils.StoragePath(primary, getString(R.string.tv_tile_storage)))
            } else {
                emptyList()
            }
        }
    }

    private fun toggleFileFilter() {
        val fragment = pickerFragment ?: return
        val nextShowMedia = fragment.filterPredicate == null
        fragment.filterPredicate = if (nextShowMedia) MEDIA_FILE_FILTER else null
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putBoolean(PREF_FILTER_STATE, nextShowMedia)
            .apply()
        updateFilterToggleLabel()
        Toast.makeText(
            requireContext(),
            if (nextShowMedia) R.string.notice_show_media_files else R.string.notice_show_all_files,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun applyConfiguredFilter(fragment: MPVFilePickerFragment) {
        val shouldFilter = pickerMode == MODE_FILE_PICKER &&
            PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getBoolean(PREF_FILTER_STATE, false)
        fragment.filterPredicate = if (shouldFilter) MEDIA_FILE_FILTER else null
    }

    private fun updateFilterToggleLabel() {
        if (_binding == null) return
        val filteringMedia = pickerFragment?.filterPredicate != null
        binding.filterToggleBtn.isActivated = filteringMedia
    }

    private fun showPermissionFallback() {
        binding.filePickerFragmentContainer.isVisible = false
        binding.permissionFallbackContainer.isVisible = true
        binding.selectFolderBtn.isEnabled = false
        binding.grantPermissionBtn.post { binding.grantPermissionBtn.requestFocus() }
    }

    private fun showPickerContent() {
        binding.permissionFallbackContainer.isVisible = false
        binding.filePickerFragmentContainer.isVisible = true
        binding.selectFolderBtn.isEnabled = true
    }

    private fun handleDialogKeyEvent(keyCode: Int, event: KeyEvent): Boolean {
        (activity as? MPVActivity)?.noteScreensaverActivity()
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            val fragment = pickerFragment
            if (fragment != null && binding.filePickerFragmentContainer.isVisible && !fragment.isBackTop) {
                fragment.goUp()
                return true
            }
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

    private fun deliverSuccess(path: String, localFile: Boolean) {
        if (resultDelivered) return
        resultDelivered = true
        val bundle = Bundle().apply {
            putBoolean(RESULT_OK, true)
            putString(RESULT_PATH, path)
            putString(RESULT_LAST_PATH, pickerFragment?.currentDirectory()?.absolutePath)
            putBoolean(RESULT_LOCAL_FILE, localFile)
        }
        parentFragmentManager.setFragmentResult(requestKey, bundle)
        dismissAllowingStateLoss()
    }

    private fun deliverCanceledIfNeeded() {
        if (resultDelivered) return
        resultDelivered = true
        val bundle = Bundle().apply {
            putBoolean(RESULT_OK, false)
            putString(RESULT_LAST_PATH, pickerFragment?.currentDirectory()?.absolutePath)
        }
        parentFragmentManager.setFragmentResult(requestKey, bundle)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        const val MODE_URL_DIALOG = 0
        const val MODE_FILE_PICKER = 1
        const val MODE_FOLDER_PICKER = 3
        const val MODE_SHADER_FILE_PICKER = 4

        const val DEFAULT_REQUEST_KEY = "mpvnova.file_picker_result"
        const val RESULT_OK = "result_ok"
        const val RESULT_PATH = "path"
        const val RESULT_LAST_PATH = "last_path"
        const val RESULT_LOCAL_FILE = PICKER_RESULT_LOCAL_FILE

        private const val TAG = "mpv"
        private const val FRAGMENT_TAG = "mpvnova.file_picker_dialog"
        private const val PICKER_CHILD_TAG = "mpvnova.file_picker_child"
        private const val ARG_TITLE = "title"
        private const val ARG_MODE = "mode"
        private const val ARG_DEFAULT_PATH = "default_path"
        private const val ARG_REQUEST_KEY = "request_key"
        private const val STATE_INITIALIZED = "picker_initialized"
        private const val PREF_FILTER_STATE = "MainActivity_filter_state"
        private const val PREF_DEFAULT_FILE_MANAGER_PATH = "default_file_manager_path"
        private const val DIALOG_WIDTH_FRACTION = 0.82f
        private const val DIALOG_HEIGHT_FRACTION = 0.84f
        private const val DIALOG_MAX_WIDTH_DP = 860f
        private const val DIALOG_MAX_HEIGHT_DP = 660f
        private const val CHIP_HEIGHT_DP = 38
        private const val CHIP_H_PADDING_DP = 14
        private const val CHIP_MARGIN_END_DP = 8
        private const val CHIP_TEXT_SIZE_SP = 13f

        internal val MEDIA_FILE_FILTER = FileFilter { file ->
            file.isDirectory || Utils.MEDIA_EXTENSIONS.contains(file.extension.lowercase())
        }

        fun show(
            fragmentManager: FragmentManager,
            title: String,
            mode: Int,
            defaultPath: String? = null,
            requestKey: String = DEFAULT_REQUEST_KEY,
        ) {
            if (fragmentManager.isStateSaved) return
            (fragmentManager.findFragmentByTag(FRAGMENT_TAG) as? DialogFragment)?.dismissAllowingStateLoss()
            val fragment = FilePickerDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_TITLE, title)
                    putInt(ARG_MODE, mode)
                    if (!defaultPath.isNullOrBlank()) putString(ARG_DEFAULT_PATH, defaultPath)
                    putString(ARG_REQUEST_KEY, requestKey)
                }
            }
            fragment.show(fragmentManager, FRAGMENT_TAG)
        }

        fun toActivityResult(bundle: Bundle): Pair<Int, Intent?> {
            val ok = bundle.getBoolean(RESULT_OK, false)
            val path = bundle.getString(RESULT_PATH)
            val lastPath = bundle.getString(RESULT_LAST_PATH)
            val localFile = bundle.getBoolean(RESULT_LOCAL_FILE, false)
            val intent = Intent().apply {
                if (path != null) putExtra("path", path)
                if (lastPath != null) putExtra("last_path", lastPath)
                if (localFile) putExtra(PICKER_RESULT_LOCAL_FILE, true)
            }
            return (if (ok && path != null) Activity.RESULT_OK else Activity.RESULT_CANCELED) to intent
        }
    }
}
