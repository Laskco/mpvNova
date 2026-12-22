package app.mpvnova.player

import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager.getDefaultSharedPreferences

internal fun MPVActivity.pickPreferredDecoderMode() {
    val restore = keepPlaybackForDialog()
    val options = preferredDecoderModeOptions()
    val currentMode = normalizedPreferredDecoderMode(decoderFallback.preferredDecoderMode)
    val items = options.map { option ->
        MediaPickerDialog.Item(
            label = getString(option.titleRes),
            tag = option.value,
            selected = option.value == currentMode,
            enabled = option.enabled,
        )
    }
    val impl = dialogCache.preferredDecoderPickerDialog ?: MediaPickerDialog().also {
        dialogCache.preferredDecoderPickerDialog = it
    }
    lateinit var dialog: AlertDialog
    impl.onItemClick = { idx ->
        if (options[idx].enabled) {
            val mode = options[idx].value
            decoderFallback.preferredDecoderMode = mode
            getDefaultSharedPreferences(applicationContext)
                .edit()
                .putString("preferred_decoder_mode", mode)
                .apply()
            if (!decoderFallback.autoDecoderFallback) {
                decoderFallback.sessionDecoderMode = mode
                decoderFallback.gpuNextFallbackState.reset()
                player.applyDecoderMode(mode)
                syncSoftwareFallbackCodecSettings()
                updateDecoderButton()
            }
            refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
            dialog.dismiss()
        }
    }

    dialog = with(AlertDialog.Builder(this)) {
        val inflater = LayoutInflater.from(context)
        setView(
            impl.buildView(
                inflater,
                MediaPickerDialog.Options(
                    title = getString(R.string.pref_preferred_decoder_mode_title),
                    items = items,
                ),
            )
        )
        setOnDismissListener { restore(); reopenDrawerIfPending() }
        create()
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.62f,
            maxWidthDp = 760f,
        )
    )
}

internal fun MPVActivity.pickSoftwareDecodeFallbacks() {
    val restore = keepPlaybackForDialog()
    lateinit var dialog: AlertDialog
    val binding = inflateSoftwareFallbacksPanel(
        context = this,
        onDone = { dialog.dismiss() },
        onStateChanged = { state ->
            val interlacedChanged = decoderFallback.interlacedSoftwareFallbackEnabled != state.interlaced
            decoderFallback.mpeg2SoftwareFallbackEnabled = state.mpeg2
            decoderFallback.mpeg4SoftwareFallbackEnabled = state.mpeg4
            decoderFallback.interlacedSoftwareFallbackEnabled = state.interlaced
            syncSoftwareFallbackCodecSettings()
            if (interlacedChanged) {
                if (state.interlaced && decoderFallback.sessionDecoderMode == null) {
                    maybeApplyInterlacedFallback()
                } else if (!state.interlaced && player.decoderState.interlacedSoftwareFallbackActive) {
                    restoreDecoderAfterAutomaticHi10pFallback()
                }
            }
            refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
        },
    )

    dialog = with(AlertDialog.Builder(this)) {
        setView(binding.root)
        setOnDismissListener { restore(); reopenDrawerIfPending() }
        create()
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.56f,
            maxWidthDp = 720f,
        ),
    )
    binding.fallbackOptions.getChildAt(0)?.requestFocus()
}
