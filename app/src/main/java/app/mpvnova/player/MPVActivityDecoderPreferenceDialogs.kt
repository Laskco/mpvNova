package app.mpvnova.player

import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager.getDefaultSharedPreferences
import app.mpvnova.player.databinding.DialogPlayerShieldFallbackBinding
import app.mpvnova.player.databinding.DialogShieldFallbackItemBinding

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

internal fun MPVActivity.pickHi10pFallbackTuning() {
    val restore = keepPlaybackForDialog()
    val inflater = LayoutInflater.from(this)
    val binding = DialogPlayerShieldFallbackBinding.inflate(inflater)
    lateinit var dialog: AlertDialog
    val selected = decoderFallback.hi10pFallbackTuning.toHi10pFallbackTuning()

    HI10P_FALLBACK_OPTIONS.forEach { option ->
        binding.fallbackOptions.addView(
            buildHi10pFallbackRow(inflater, binding, option, option.value == selected) {
                val wasShieldHi10pMode = currentDecoderUiMode() == MPVView.DECODER_MODE_SHIELD_H10P
                decoderFallback.hi10pFallbackTuning = option.value
                getDefaultSharedPreferences(applicationContext)
                    .edit()
                    .putString("shield_decoder_fallback", option.value)
                    .apply()
                if (wasShieldHi10pMode) {
                    player.applyHi10pFallback(option.value)
                    if (decoderFallback.sessionDecoderMode == null) {
                        decoderFallback.automaticHi10pFallbackPath = currentMpvPath() ?: ""
                    }
                    updateDecoderButton()
                }
                refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
                dialog.dismiss()
            }
        )
    }
    binding.cancelBtn.setOnClickListener { dialog.cancel() }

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
        )
    )
    val selectedIndex = HI10P_FALLBACK_OPTIONS.indexOfFirst { it.value == selected }.coerceAtLeast(0)
    binding.fallbackOptions.getChildAt(selectedIndex)?.requestFocus()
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
            player.applySoftwareFallbackCodecSettings(
                mpeg2Enabled = state.mpeg2,
                mpeg4Enabled = state.mpeg4,
            )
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

private fun buildHi10pFallbackRow(
    inflater: LayoutInflater,
    parent: DialogPlayerShieldFallbackBinding,
    option: Hi10pFallbackOption,
    isSelected: Boolean,
    onSelect: () -> Unit,
) = DialogShieldFallbackItemBinding.inflate(inflater, parent.fallbackOptions, false).apply {
    fallbackTitle.setText(option.titleRes)
    fallbackDesc.setText(option.descRes)
    fallbackCheck.visibility = if (isSelected) android.view.View.VISIBLE else android.view.View.INVISIBLE
    root.isActivated = isSelected
    root.setOnClickListener { onSelect() }
}.root
