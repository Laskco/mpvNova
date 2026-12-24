package app.mpvnova.player

import androidx.appcompat.app.AlertDialog
import android.os.Build
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.WindowManager
import kotlin.math.roundToInt

internal fun MPVActivity.cycleAudio() = trackSwitchNotification {
    recordPlaybackDiagnostic("audio-cycle-request")
    prepareAudioPassthroughForTrackSwitch()
    player.cycleAudio(); TrackData(player.aid, "audio")
}

internal fun MPVActivity.cycleSub() = trackSwitchNotification {
    player.cycleSub(); TrackData(player.sid, "sub")
}

internal fun MPVActivity.showWidePlayerDialog(
    dialog: AlertDialog,
    layout: PlayerDialogLayout = PlayerDialogLayout(),
    chrome: PlayerDialogChrome = PlayerDialogChrome.HIDE_ALL,
    animateChrome: Boolean = false,
) {
    showPlayerDialog(dialog, chrome, animateChrome, rehostToast = false)
    AppearanceTheme.applyDialogShellDepth(this, dialog)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        decorView.setPadding(0, 0, 0, 0)
        setGravity(layout.gravity)

        val screenWidth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.width()
        } else @Suppress("DEPRECATION") {
            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels
        }
        val maxWidthPx = Utils.convertDp(activityContext, layout.maxWidthDp)
        val desiredWidth = (screenWidth * layout.widthFraction).roundToInt()
        val desiredHeight = layout.heightFraction?.let {
            val screenHeight = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                windowManager.currentWindowMetrics.bounds.height()
            } else @Suppress("DEPRECATION") {
                val dm = DisplayMetrics()
                windowManager.defaultDisplay.getRealMetrics(dm)
                dm.heightPixels
            }
            val fractionalHeight = (screenHeight * it).roundToInt()
            val maxHeightPx = layout.maxHeightDp?.let { dp -> Utils.convertDp(activityContext, dp) }
                ?: Int.MAX_VALUE
            minOf(fractionalHeight, maxHeightPx)
        } ?: WindowManager.LayoutParams.WRAP_CONTENT
        setLayout(minOf(desiredWidth, maxWidthPx), desiredHeight)
        if (layout.verticalOffsetDp != 0f) {
            attributes = attributes.apply {
                y = Utils.convertDp(activityContext, layout.verticalOffsetDp)
            }
        }
    }
    rehostActivePlayerToast()
}

internal fun MPVActivity.showPlayerDialog(
    dialog: AlertDialog,
    chrome: PlayerDialogChrome = PlayerDialogChrome.HIDE_ALL,
    animateChrome: Boolean = false,
    rehostToast: Boolean = true,
) {
    overlayChrome.pruneDismissedDialogs()
    if (!overlayChrome.hasOpenDialog && overlayChrome.playerChromeSnapshot == null) {
        overlayChrome.playerChromeSnapshot = capturePlayerChrome()
    }
    overlayChrome.topPlayerDialog = dialog
    // Any key inside a panel counts as activity, so the idle timer only fires when the user
    // truly stops moving; navigating a menu keeps the screensaver away.
    dialog.setOnKeyListener { _, _, _ -> noteScreensaverActivity(); false }
    dialog.show()
    AppearanceTheme.applyDialogBackdropDim(this, dialog)
    if (dialog !in overlayChrome.playerDialogStack) {
        overlayChrome.playerDialogStack += dialog
    }
    StackedDialogManager.register(
        context = this,
        dialog = dialog,
        onClosed = { onPlayerDialogDetached(dialog) },
        onTopRestored = { repositionOverlayToast() },
    )
    applyPlayerDialogChrome(chrome, animateChrome)
    if (rehostToast) rehostActivePlayerToast()
}

private fun MPVActivity.canReopenTrackPicker(): Boolean =
    !isFinishing && !isDestroyed && !playbackSession.playbackEnded

internal fun MPVActivity.pickAudio(
    returnFocus: TrackPanelReturnFocus = TrackPanelReturnFocus.TRACK,
) {
    val restore = keepPlaybackForDialog()
    val tracks = player.tracks.getValue("audio")
    val selectedId = psc.aid
    val items = tracks.map {
        MediaPickerDialog.Item(it.name, it.mpvId, it.mpvId == selectedId)
    }
    val impl = dialogCache.audioPickerDialog ?: MediaPickerDialog().also {
        dialogCache.audioPickerDialog = it
    }
    lateinit var dialog: AlertDialog
    configureAudioPickerCallbacks(impl, tracks) { dialog.dismiss() }
    impl.onDelayClick = {
        overlayChrome.trackPanelChildTransition = true
        dialog.dismiss()
        showAudioDelayPicker(pauseForDialog()) {
            if (canReopenTrackPicker()) pickAudio(TrackPanelReturnFocus.DELAY)
            overlayChrome.trackPanelChildTransition = false
        }
    }

    @Suppress("DEPRECATION")
    dialog = with(AlertDialog.Builder(this)) {
        val inflater = LayoutInflater.from(context)
        setView(
            impl.buildView(
                inflater,
                audioPickerOptions(
                    items = items,
                    autoFocusInitialSelection = returnFocus == TrackPanelReturnFocus.TRACK,
                ),
            ),
        )
        setOnDismissListener {
            restore()
            if (!overlayChrome.trackPanelChildTransition) reopenDrawerIfPending()
        }
        create()
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.78f,
            maxWidthDp = 1080f,
        )
    )
    dialog.window?.decorView?.post {
        if (returnFocus == TrackPanelReturnFocus.DELAY) impl.focusDelayRow()
    }
}

internal fun MPVActivity.buildSubItems(): List<MediaPickerDialog.Item> {
    val rawTracks = player.tracks.getValue("sub")
    val primaryId = psc.sid
    val secondaryId = psc.secondarySid

    val (orderedTracks, hasSecondary) = orderSubtitlePickerTracks(rawTracks, primaryId, secondaryId)
    return orderedTracks.map { t ->
        val label: CharSequence = when {
            t.mpvId == -1 -> t.name
            t.mpvId == primaryId && hasSecondary -> "▾  BOTTOM  ·  ${t.name}"
            t.mpvId == secondaryId -> "▴  TOP  ·  ${t.name}"
            else -> t.name
        }
        val checked = t.mpvId == primaryId ||
                (t.mpvId != -1 && t.mpvId == secondaryId)
        MediaPickerDialog.Item(label, t.mpvId, checked)
    }
}

internal fun MPVActivity.pickSub(
    returnFocus: TrackPanelReturnFocus = TrackPanelReturnFocus.TRACK,
) {
    val restore = keepPlaybackForDialog()
    val impl = dialogCache.subtitlePickerDialog ?: MediaPickerDialog().also {
        dialogCache.subtitlePickerDialog = it
    }
    lateinit var dialog: AlertDialog
    configureSubPickerCallbacks(impl) { dialog.dismiss() }
    impl.onOnlineSubtitleSearch = {
        overlayChrome.trackPanelChildTransition = true
        dialog.dismiss()
        openOpenSubtitlesSearch {
            if (canReopenTrackPicker()) pickSub()
            overlayChrome.trackPanelChildTransition = false
        }
    }
    impl.onOnlineSubtitleDownloads = {
        val restoreDownloads = keepPlaybackForDialog()
        overlayChrome.trackPanelChildTransition = true
        dialog.dismiss()
        showOpenSubtitlesDownloads(restoreDownloads) {
            if (canReopenTrackPicker()) pickSub()
            overlayChrome.trackPanelChildTransition = false
        }
    }
    impl.onDelayClick = {
        overlayChrome.trackPanelChildTransition = true
        dialog.dismiss()
        openSubDelayDialog()
    }
    impl.onSubStyleClick = {
        overlayChrome.trackPanelChildTransition = true
        dialog.dismiss()
        openSubtitleStyleDialog {
            if (canReopenTrackPicker()) pickSub(TrackPanelReturnFocus.SUBTITLE_STYLE)
            overlayChrome.trackPanelChildTransition = false
        }
    }
    dialog = createSubPickerDialog(
        impl = impl,
        restore = restore,
        autoFocusInitialSelection = returnFocus == TrackPanelReturnFocus.TRACK,
    )
    showWidePlayerDialog(dialog, PlayerDialogLayout(widthFraction = 0.78f, maxWidthDp = 1080f))
    dialog.window?.decorView?.post {
        when (returnFocus) {
            TrackPanelReturnFocus.DELAY -> impl.focusDelayRow()
            TrackPanelReturnFocus.SUBTITLE_STYLE -> impl.focusSubtitleStyleRow()
            TrackPanelReturnFocus.TRACK -> if (openSubtitles.pendingFocus != null) {
                refreshSubPickerAfterTrackChange()
            }
        }
    }
}

internal fun MPVActivity.openSubDelayDialog() {
    val restore = keepPlaybackForDialog()
    showSubDelayPicker(restore) {
        if (canReopenTrackPicker()) pickSub(TrackPanelReturnFocus.DELAY)
        overlayChrome.trackPanelChildTransition = false
    }
}

internal fun MPVActivity.openPlaylistMenu(restore: StateRestoreCallback) {
    val impl = dialogCache.playlistDialog ?: PlaylistDialog(player).also {
        dialogCache.playlistDialog = it
    }
    lateinit var dialog: AlertDialog

    impl.listeners = object : PlaylistDialog.Listeners {
        private fun openFilePicker(skip: Int) {
            openFilePickerFor("", skip) { result, data ->
                if (result == RESULT_OK) {
                    val path = data?.getStringExtra("path") ?: return@openFilePickerFor
                    mpvCommand(arrayOf("loadfile", path, "append"))
                    impl.refresh()
                }
            }
        }
        override fun pickFile() = openFilePicker(FilePickerDialogFragment.MODE_FILE_PICKER)

        override fun openUrl() {
            val helper = Utils.OpenUrlDialog(activityContext)
            with (helper) {
                builder.setPositiveButton(R.string.dialog_ok) { _, _ ->
                    mpvCommand(arrayOf("loadfile", helper.text, "append"))
                    impl.refresh()
                }
                builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
                val urlDialog = create()
                showPlayerDialog(urlDialog)
                urlDialog.window?.decorView?.let { decor ->
                    UiFont.applyToViewTree(decor)
                    AppearanceTheme.applyTextPaletteToViewTree(decor)
                }
            }
        }

        override fun onItemPicked(item: MPVView.PlaylistItem) {
            mpvSetPropertyInt("playlist-pos", item.index)
            dialog.dismiss()
        }
    }
    impl.onCancelClick = { dialog.cancel() }

    dialog = with (AlertDialog.Builder(this)) {
        val inflater = LayoutInflater.from(context)
        setView(impl.buildView(inflater))
        setOnDismissListener { restore(); reopenDrawerIfPending() }
        create()
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.54f,
            maxWidthDp = 600f,
            heightFraction = 0.78f,
            maxHeightDp = 600f,
        )
    )
}
