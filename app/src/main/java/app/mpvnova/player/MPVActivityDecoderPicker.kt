package app.mpvnova.player

import androidx.appcompat.app.AlertDialog
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.os.Build
import android.view.LayoutInflater
import java.util.Locale

internal fun MPVActivity.pickDecoder() {
    val restore = keepPlaybackForDialog()
    val currentMode = currentDecoderUiMode()
    val rawItems = decoderRawItems(currentMode)
    val items = rawItems.toDecoderPickerItems(currentMode)
    val impl = dialogCache.decoderPickerDialog ?: MediaPickerDialog().also {
        dialogCache.decoderPickerDialog = it
    }
    lateinit var dialog: AlertDialog
    var showedHi10pBlockedToast = false
    impl.onItemClick = { idx ->
        val selectedMode = rawItems[idx].second
        if (isHi10pFallbackOverridingDecoderMode(selectedMode)) {
            showedHi10pBlockedToast = true
            showHi10pFallbackDecoderSwitchToast()
        } else {
            if (showedHi10pBlockedToast) {
                showedHi10pBlockedToast = false
                clearActivePlayerToast()
            }
            decoderFallback.sessionDecoderMode = selectedMode
            decoderFallback.gpuNextFallbackState.reset()
            player.applyDecoderMode(selectedMode)
            updateDecoderButton()
            dialog.dismiss()
        }
    }

    @Suppress("DEPRECATION")
    dialog = with(AlertDialog.Builder(this)) {
        val inflater = LayoutInflater.from(context)
        setView(impl.buildView(
            inflater,
            MediaPickerDialog.Options(
                title = getString(R.string.dialog_title_decoder),
                items = items,
            )
        ))
        setOnDismissListener { restore(); reopenDrawerIfPending() }
        create()
    }
    dialog.setOnShowListener {
        dialog.window?.decorView?.post { impl.focusInitialSelection() }
    }
    showWidePlayerDialog(
        dialog,
        PlayerDialogLayout(
            widthFraction = 0.62f,
            maxWidthDp = 760f,
        )
    )
}

internal fun MPVActivity.cycleDecoderMode() {
    val modes = mutableListOf(
        MPVView.DECODER_MODE_AUTO_SAFE,
        MPVView.DECODER_MODE_HW,
        MPVView.DECODER_MODE_SW,
        MPVView.DECODER_MODE_GNEXT,
    )
    if (canSelectGpuNextDirect())
        modes.add(MPVView.DECODER_MODE_GNEXT_DIRECT)
    modes.add(MPVView.DECODER_MODE_MPV_CONF)
    modes.add(MPVView.DECODER_MODE_SHIELD_H10P)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        modes.add(1, MPVView.DECODER_MODE_HW_PLUS)
    val currentMode = currentDecoderUiMode()
    val currentIndex = modes.indexOf(currentMode).takeIf { it >= 0 } ?: 0
    val immediateNext = modes[(currentIndex + 1) % modes.size]
    val nextMode = (1..modes.size)
        .map { offset -> modes[(currentIndex + offset) % modes.size] }
        .firstOrNull { !isHi10pFallbackOverridingDecoderMode(it) }
    if (nextMode == null) {
        showHi10pFallbackDecoderSwitchToast()
        return
    }
    if (nextMode != immediateNext) {
        showHi10pFallbackDecoderSwitchToast()
    }
    decoderFallback.sessionDecoderMode = nextMode
    decoderFallback.gpuNextFallbackState.reset()
    player.applyDecoderMode(nextMode)
    updateDecoderButton()
}

private fun MPVActivity.showHi10pFallbackDecoderSwitchToast() {
    showToast(
        getString(R.string.hi10p_fallback_decoder_switch_title),
        getString(R.string.hi10p_fallback_decoder_switch_detail),
        cancel = true,
    )
}

internal fun MPVActivity.cycleSpeed() {
    player.cycleSpeed()
}

internal fun MPVActivity.currentDecoderUiMode(): String {
    if (decoderFallback.gpuNextFallbackState.recoveryApplied) {
        return if (decoderFallback.gpuNextFallbackState.rendererFallbackApplied &&
            player.hwdecActive.trim() == MPV_VIEW_HWDEC_NONE
        ) {
            MPVView.DECODER_MODE_SW
        } else {
            player.currentDecoderMode
        }
    }
    return decoderFallback.sessionDecoderMode
        ?: decoderFallback.preferredDecoderMode.takeIf {
            !decoderFallback.autoDecoderFallback && it == MPVView.DECODER_MODE_MPV_CONF
        }
        ?: MPVView.DECODER_MODE_SHIELD_H10P.takeIf {
            player.isHi10pFallbackModeActive()
        }
        ?: player.currentDecoderMode
}

internal fun MPVActivity.currentGpuNextPathLabel(useActivePath: Boolean): String {
    val requestedHwdec = normalizedHwdecOption()
    val activeHwdec = mpvGetPropertyString("hwdec-current").orEmpty().trim().lowercase(Locale.US)
    return currentGpuNextPathLabel(
        useActivePath,
        requestedHwdec,
        activeHwdec
    )
}

internal fun gpuNextDecoderBadge(
    activeHwdec: String?,
    hardwareRejected: Boolean,
    requestedHwdec: String? = null,
): String {
    return when (activeHwdec?.trim()?.lowercase(Locale.US)) {
        MPV_VIEW_HWDEC_MEDIACODEC_COPY -> "G+CPY"
        MPV_VIEW_HWDEC_MEDIACODEC -> "G+HW"
        MPV_VIEW_HWDEC_NONE -> "G+SW"
        else -> when {
            hardwareRejected -> "G+ERR"
            requestedHwdec?.trim()?.lowercase(Locale.US) == MPV_VIEW_HWDEC_NONE -> "G+SW"
            else -> "G-NXT"
        }
    }
}

internal fun hardwareDecoderBadge(badge: String, activeHwdec: String?, hardwareRejected: Boolean): String =
    if (hardwareRejected && activeHwdec.isNullOrBlank()) "HW-ERR" else badge

internal fun MPVActivity.highlightDecoderLabel(
    label: String,
    activeWord: String?,
    isCurrentMode: Boolean
): CharSequence {
    val word = activeWord.orEmpty()
    val start = label.indexOf(word, ignoreCase = true)
    return if (!isCurrentMode || word.isBlank() || start < 0) {
        label
    } else SpannableString(label).apply {
        val end = start + word.length
        setSpan(
            ForegroundColorSpan(activeFilterColor()),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }
}

internal fun MPVActivity.decoderMenuLabel(mode: String, isCurrentMode: Boolean): CharSequence {
    return when (mode) {
        MPVView.DECODER_MODE_AUTO_SAFE -> getString(R.string.decoder_mode_auto_safe)
        MPVView.DECODER_MODE_HW_PLUS ->
            highlightDecoderLabel(getString(R.string.decoder_mode_hw_plus), "direct", isCurrentMode)
        MPVView.DECODER_MODE_HW ->
            highlightDecoderLabel(getString(R.string.decoder_mode_hw), "copy", isCurrentMode)
        MPVView.DECODER_MODE_SW ->
            highlightDecoderLabel(getString(R.string.decoder_mode_sw), "software", isCurrentMode)
        MPVView.DECODER_MODE_GNEXT ->
            highlightDecoderLabel(
                getString(R.string.decoder_mode_gnext_paths),
                currentGpuNextPathLabel(useActivePath = true),
                isCurrentMode,
            )
        MPVView.DECODER_MODE_GNEXT_DIRECT ->
            highlightDecoderLabel(
                getString(R.string.decoder_mode_gnext_direct),
                "direct",
                isCurrentMode,
            )
        MPVView.DECODER_MODE_SHIELD_H10P ->
            highlightDecoderLabel(getString(R.string.decoder_mode_shield_h10p), "software", isCurrentMode)
        MPVView.DECODER_MODE_MPV_CONF ->
            highlightDecoderLabel(getString(R.string.decoder_mode_mpv_conf), "mpv.conf", isCurrentMode)
        else -> mode
    }
}
