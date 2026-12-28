package app.mpvnova.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkProtocol
import app.mpvnova.player.network.NetworkServerStore
import app.mpvnova.player.network.NetworkStreamProxy
import app.mpvnova.player.network.NetworkTargetRef
import app.mpvnova.player.preferences.styleAsTvPanel
import java.io.File

internal fun MPVActivity.openFilePickerFor(
    title: String,
    skip: Int?,
    useCurrentMediaPath: Boolean = true,
    networkPickerMode: NetworkFilePickerMode? = null,
    callback: ActivityResultCallback,
) {
    if (skip == null) {
        openFileSourceDialog(title, networkPickerMode, callback)
        return
    }
    if (skip == FilePickerDialogFragment.MODE_URL_DIALOG) {
        openUrlDialogForResult(callback)
        return
    }
    val defaultPath = if (useCurrentMediaPath) {
        val path = mpvGetPropertyString("path").orEmpty()
        if (path.startsWith('/')) File(path).parent else null
    } else {
        null
    }
    if (supportFragmentManager.isStateSaved) {
        callback(Activity.RESULT_CANCELED, null)
        return
    }
    val restore = keepPlaybackForDialog()
    val requestKey = FilePickerDialogFragment.DEFAULT_REQUEST_KEY
    supportFragmentManager.setFragmentResultListener(requestKey, this) { _, bundle ->
        supportFragmentManager.clearFragmentResultListener(requestKey)
        restore()
        val (resultCode, data) = FilePickerDialogFragment.toActivityResult(bundle)
        callback(resultCode, data)
    }
    FilePickerDialogFragment.show(
        fragmentManager = supportFragmentManager,
        title = title,
        mode = skip,
        defaultPath = defaultPath,
        requestKey = requestKey,
    )
}

internal fun MPVActivity.openUrlDialogForResult(callback: ActivityResultCallback) {
    val restore = keepPlaybackForDialog()
    var delivered = false
    val helper = Utils.OpenUrlDialog(this)
    helper.setOnConfirmListener { url ->
        delivered = true
        restore()
        callback(Activity.RESULT_OK, Intent().putExtra("path", url))
    }
    helper.setOnDismissListener {
        if (!delivered) {
            restore()
            callback(Activity.RESULT_CANCELED, null)
        }
    }
    val dialog = helper.create()
    showPlayerDialog(dialog)
    dialog.styleAsTvPanel(applyDepth = true, registerAsStackedChild = false)
}

internal fun MPVActivity.openFilePickerFor(
    @StringRes titleRes: Int,
    networkPickerMode: NetworkFilePickerMode? = null,
    callback: ActivityResultCallback,
) {
    openFilePickerFor(
        title = getString(titleRes),
        skip = null,
        networkPickerMode = networkPickerMode,
        callback = callback,
    )
}

private fun MPVActivity.currentNetworkMediaRef(): NetworkTargetRef? {
    val activePath = currentMpvPath() ?: mpvGetPropertyString("path")
    val meta = NetworkStreamProxy.lookupMetadataForProxyUrl(activePath) ?: return null
    return NetworkModels.parseNetworkRef(meta.networkRef)
}

private fun MPVActivity.openNetworkFilePickerFor(
    title: String,
    mode: NetworkFilePickerMode,
    initialRef: NetworkTargetRef?,
    callback: ActivityResultCallback,
) {
    if (supportFragmentManager.isStateSaved) {
        callback(Activity.RESULT_CANCELED, null)
        return
    }
    val restore = keepPlaybackForDialog()
    val requestKey = NetworkFilePickerDialogFragment.DEFAULT_REQUEST_KEY
    supportFragmentManager.setFragmentResultListener(requestKey, this) { _, bundle ->
        supportFragmentManager.clearFragmentResultListener(requestKey)
        restore()
        val (resultCode, data) = NetworkFilePickerDialogFragment.toActivityResult(bundle)
        callback(resultCode, data)
    }
    NetworkFilePickerDialogFragment.show(
        fragmentManager = supportFragmentManager,
        title = title,
        mode = mode,
        initialServerId = initialRef?.serverId,
        initialPath = initialRef?.let { NetworkModels.parentRelativePath(it.path) },
        requestKey = requestKey,
    )
}

private fun MPVActivity.isBrowsableNetworkRef(ref: NetworkTargetRef): Boolean {
    val encoded = NetworkModels.encodeNetworkRef(ref.serverId, ref.path)
    return !NetworkStreamProxy.isProtocolForRef(encoded, NetworkProtocol.DLNA) &&
        !NetworkStreamProxy.isProtocolForRef(encoded, NetworkProtocol.JELLYFIN)
}

private fun MPVActivity.bindNetworkSourceButton(
    fileBtn: Button,
    networkBtn: Button,
    title: String,
    mode: NetworkFilePickerMode,
    dialogProvider: () -> AlertDialog,
    onLaunched: () -> Unit,
    callback: ActivityResultCallback,
) {
    val activeNetworkRef = currentNetworkMediaRef()
    networkBtn.setOnClickListener {
        onLaunched()
        dialogProvider().dismiss()
        openNetworkFilePickerFor(title, mode, activeNetworkRef, callback)
    }
    if (activeNetworkRef != null && isBrowsableNetworkRef(activeNetworkRef)) {
        networkBtn.isVisible = true
    }
    NetworkServerStore.loadAllAsync(this) { servers ->
        val dialog = dialogProvider()
        if (isFinishing || isDestroyed || !dialog.isShowing) return@loadAllAsync
        val hasBrowsable = servers.any { it.protocol.supportsFileBrowsing() }
        val wasFocused = networkBtn.hasFocus()
        networkBtn.isVisible = hasBrowsable
        if (!hasBrowsable && wasFocused) fileBtn.requestFocus()
    }
}

private fun MPVActivity.openFileSourceDialog(
    title: String,
    networkPickerMode: NetworkFilePickerMode?,
    callback: ActivityResultCallback,
) {
    lateinit var dialog: AlertDialog
    var launchedPicker = false
    val view = LayoutInflater.from(this).inflate(R.layout.dialog_file_source, null)
    view.findViewById<TextView>(R.id.sourceTitle).text = title
    val fileBtn = view.findViewById<Button>(R.id.fileBtn)
    fileBtn.setOnClickListener {
        launchedPicker = true
        dialog.dismiss()
        openFilePickerFor(title, FilePickerDialogFragment.MODE_ALL_FILES_PICKER, callback = callback)
    }
    val networkBtn = view.findViewById<Button>(R.id.networkBtn)
    if (networkPickerMode != null) {
        bindNetworkSourceButton(
            fileBtn = fileBtn,
            networkBtn = networkBtn,
            title = title,
            mode = networkPickerMode,
            dialogProvider = { dialog },
            onLaunched = { launchedPicker = true },
            callback = callback,
        )
    }
    view.findViewById<Button>(R.id.urlBtn).setOnClickListener {
        launchedPicker = true
        dialog.dismiss()
        openUrlDialogForResult(callback)
    }
    view.findViewById<Button>(R.id.docBtn).setOnClickListener {
        launchedPicker = true
        dialog.dismiss()
        launchDocumentPicker(callback)
    }
    dialog = with(AlertDialog.Builder(this)) {
        setView(view)
        setOnDismissListener {
            if (!launchedPicker) callback(Activity.RESULT_CANCELED, null)
        }
        create()
    }
    showWidePlayerDialog(dialog, PlayerDialogLayout(widthFraction = 0.56f, maxWidthDp = 620f))
    if (networkBtn.isVisible) {
        networkBtn.post { if (dialog.isShowing && networkBtn.isVisible) networkBtn.requestFocus() }
    }
}

private fun MPVActivity.launchDocumentPicker(callback: ActivityResultCallback) {
    pendingActivityResultCallback = callback
    try {
        documentResultLauncher.launch(arrayOf("*/*"))
    } catch (_: ActivityNotFoundException) {
        pendingActivityResultCallback = null
        Toast.makeText(this, R.string.storage_browser_unavailable, Toast.LENGTH_LONG).show()
        callback(Activity.RESULT_CANCELED, null)
    }
}

internal fun MPVActivity.refreshUi() {
    // Force-refresh the whole UI — used on activity resume.
    updatePlaybackStatus(psc.pause)
    updatePlaybackTimeline(psc.position, forceTextUpdate = true)
    updatePlaybackDuration(psc.duration)
    updateAudioUI()
    refreshAllFilterTints()
    updateMetadataDisplay()
    updateDecoderButton()
    updateSpeedButton()
    updatePlaylistButtons()
    player.loadTracks()
    updateChapterMarkers()
    applyPlayerUiCustomization()
    refreshLoadingOverlay()
}

// Hoisted to avoid re-allocating on every updateAudioUI() call. Prev/next
// live in the button group permanently (TV redesign).
private val AUDIO_UI_BUTTONS = intArrayOf(
    R.id.prevBtn, R.id.cycleAudioBtn, R.id.playBtn,
    R.id.nextChapterBtn, R.id.playlistBtn, R.id.cycleSpeedBtn, R.id.nextBtn,
)
private val VIDEO_UI_BUTTONS = intArrayOf(
    R.id.playBtn, R.id.nextChapterBtn, R.id.prevBtn, R.id.nextBtn,
    R.id.cycleSubsBtn, R.id.cycleAudioBtn,
    R.id.cycleSpeedBtn, R.id.cycleDecoderBtn, R.id.videoFiltersBtn, R.id.statsToggleBtn,
    R.id.verticalScaleBtn, R.id.subAdjustBtn, R.id.shadersBtn,
    R.id.aspectRatioBtn, R.id.subDelayBtn, R.id.audioDelayBtn, R.id.screenshotBtn,
    R.id.playlistBtn, R.id.debandingBtn, R.id.subStyleBtn, R.id.searchSubtitlesBtn,
    R.id.screensaverBtn,
    R.id.refreshRateBtn, R.id.hdrToneMappingBtn, R.id.sleepTimerBtn,
    R.id.videoZoomBtn, R.id.abLoopBtn, R.id.frameStepBackBtn, R.id.frameStepForwardBtn,
    R.id.voiceBoostBtn, R.id.volumeBoostBtn, R.id.nightModeBtn,
)
private val AUDIO_UI_TITLE_GROUP = intArrayOf(R.id.titleTextView, R.id.minorTitleTextView)

internal fun MPVActivity.updateAudioUI() {
    val shouldUseAudioUI = isPlayingAudioOnly()
    if (shouldUseAudioUI == useAudioUI) {
        applyPlayerControlOrderAndVisibility()
        return
    }
    useAudioUI = shouldUseAudioUI
    Log.v(MPV_ACTIVITY_TAG, "Audio UI: $useAudioUI")

    val buttonGroup = binding.controlsButtonGroup

    if (useAudioUI) {
        Utils.viewGroupReorder(buttonGroup, AUDIO_UI_BUTTONS)
        binding.controlsTitleGroup.visibility = View.VISIBLE
        Utils.viewGroupReorder(binding.controlsTitleGroup, AUDIO_UI_TITLE_GROUP)
        updateMetadataDisplay()
        showControls()
    } else {
        Utils.viewGroupReorder(buttonGroup, VIDEO_UI_BUTTONS)
        binding.controlsTitleGroup.visibility = View.GONE
        updateMetadataDisplay()
        hideControls()
    }

    updatePlaylistButtons()
    applyPlayerControlOrderAndVisibility()
}

internal fun MPVActivity.updateMetadataDisplay() {
    if (useAudioUI) {
        updatePlayerTitleOverlay()
        binding.titleTextView.setTextIfChanged(psc.meta.formatTitle())
        binding.minorTitleTextView.setTextIfChanged(psc.meta.formatArtistAlbum())
    } else if (showMediaTitle) {
        currentVideoTitle = resolveVideoTitle()
        updatePlayerTitleOverlay()
    } else {
        updatePlayerTitleOverlay()
    }
}
