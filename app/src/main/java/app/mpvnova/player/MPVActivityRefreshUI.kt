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
import java.io.File

internal fun MPVActivity.openFilePickerFor(
    title: String,
    skip: Int?,
    useCurrentMediaPath: Boolean = true,
    callback: ActivityResultCallback,
) {
    if (skip == null) {
        openFileSourceDialog(title, callback)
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
    with(helper) {
        builder.setPositiveButton(R.string.dialog_ok) { _, _ ->
            delivered = true
            restore()
            callback(Activity.RESULT_OK, Intent().putExtra("path", helper.text))
        }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        builder.setOnDismissListener {
            if (!delivered) {
                restore()
                callback(Activity.RESULT_CANCELED, null)
            }
        }
        val dialog = create()
        showPlayerDialog(dialog)
        dialog.window?.decorView?.let { decor ->
            UiFont.applyToViewTree(decor)
            AppearanceTheme.applyTextPaletteToViewTree(decor)
        }
    }
}

internal fun MPVActivity.openFilePickerFor(@StringRes titleRes: Int, callback: ActivityResultCallback) {
    openFilePickerFor(getString(titleRes), null, callback = callback)
}

private fun MPVActivity.openFileSourceDialog(title: String, callback: ActivityResultCallback) {
    lateinit var dialog: AlertDialog
    var launchedPicker = false
    val view = LayoutInflater.from(this).inflate(R.layout.dialog_file_source, null)
    view.findViewById<TextView>(R.id.sourceTitle).text = title
    view.findViewById<Button>(R.id.fileBtn).setOnClickListener {
        launchedPicker = true
        dialog.dismiss()
        openFilePickerFor(title, FilePickerDialogFragment.MODE_ALL_FILES_PICKER, callback = callback)
    }
    view.findViewById<Button>(R.id.urlBtn).setOnClickListener {
        launchedPicker = true
        dialog.dismiss()
        openUrlDialogForResult(callback)
    }
    view.findViewById<Button>(R.id.docBtn).setOnClickListener {
        launchedPicker = true
        dialog.dismiss()
        pendingActivityResultCallback = callback
        try {
            documentResultLauncher.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            pendingActivityResultCallback = null
            Toast.makeText(this, R.string.storage_browser_unavailable, Toast.LENGTH_LONG).show()
            callback(Activity.RESULT_CANCELED, null)
        }
    }
    dialog = with(AlertDialog.Builder(this)) {
        setView(view)
        setOnDismissListener {
            if (!launchedPicker)
                callback(Activity.RESULT_CANCELED, null)
        }
        create()
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.56f,
            maxWidthDp = 620f,
        )
    )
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
