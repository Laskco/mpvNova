package app.mpvnova.player

import android.content.SharedPreferences
import androidx.preference.PreferenceManager

// Shield MediaCodec can't decode 10-bit H.264. Both fallback flavors keep the
// G-NEXT renderer but skip MediaCodec so Hi10P starts on lavc software decode.
// DEFAULT keeps the standard G-NEXT tuning; COPY adds the light tuning below.
internal fun MPVView.applyHi10pFallback(fallback: String) {
    val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    applyHi10pFallback(sharedPreferences, fallback)
}

internal fun MPVView.applyHi10pFallback(sharedPreferences: SharedPreferences) {
    applyHi10pFallback(
        sharedPreferences,
        sharedPreferences.getString(
            "shield_decoder_fallback",
            MPVView.SHIELD_DECODER_FALLBACK_DEFAULT
        ).toHi10pFallbackTuning()
    )
}

private fun MPVView.applyHi10pFallback(sharedPreferences: SharedPreferences, fallback: String) {
    decoderState.implicitHi10pDefaultSoftwareActive = false
    applyNativeDecoderFallbackPolicy(MPVView.DECODER_MODE_SHIELD_H10P)
    when (fallback.toHi10pFallbackTuning()) {
        MPVView.SHIELD_DECODER_FALLBACK_COPY -> applyHi10pCopyFallback(sharedPreferences)
        else -> applyHi10pDefaultFallback(sharedPreferences)
    }
}

private fun MPVView.applyHi10pDefaultFallback(sharedPreferences: SharedPreferences) {
    setRuntimeOption("hwdec", MPV_VIEW_HWDEC_NONE)
    applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU_NEXT)
}

private fun MPVView.applyHi10pCopyFallback(sharedPreferences: SharedPreferences) {
    setRuntimeOption("hwdec", MPV_VIEW_HWDEC_NONE)
    applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU_NEXT)
    setRuntimeOption("vd-lavc-skiploopfilter", "nonref")
    setRuntimeOption("audio-buffer", "1.0")
    // Sharp upscale for gpu-next software decode.
    setRuntimeOption("scale", "ewa_lanczossharp")
}

internal fun MPVView.isAlreadyRunningHi10pDefaultSoftwareFallback(fallback: String): Boolean {
    if (fallback.toHi10pFallbackTuning() != MPVView.SHIELD_DECODER_FALLBACK_DEFAULT) {
        return false
    }
    if (!isHi10pH264Video() || !isUsingGpuNextVo()) {
        return false
    }
    return mpvGetPropertyString("hwdec-current")?.trim()?.lowercase() == MPV_VIEW_HWDEC_NONE
}

internal fun MPVView.applyInterlacedFallback(fallback: String): Boolean {
    applyHi10pFallback(fallback)
    decoderState.interlacedSoftwareFallbackActive = true
    return applyAutoDeinterlaceIfUnconfigured()
}

internal fun MPVView.applyAutoDeinterlaceIfUnconfigured(): Boolean {
    if (context.mpvConfOption("deinterlace") != null) return false
    setRuntimeOption("deinterlace", "auto")
    return true
}

internal fun MPVView.clearAutoDeinterlaceIfUnconfigured() {
    if (context.mpvConfOption("deinterlace") != null) return
    setRuntimeOption("deinterlace", "no")
}

// New builds request hwdec=no directly. Keep the legacy copy-tuning check so
// an already-running session from the old path still highlights G-NEXT SW.
internal fun MPVView.isHi10pFallbackModeActive(): Boolean {
    val eligibleVideo = isHi10pH264Video() || decoderState.interlacedSoftwareFallbackActive
    if (!eligibleVideo || !isUsingGpuNextVo()) {
        return false
    }
    val directSoftware = matchesDecoderOption("hwdec", MPV_VIEW_HWDEC_NONE)
    val legacyCopyTuning = matchesDecoderOption("hwdec", MPV_VIEW_HWDEC_MEDIACODEC_COPY) &&
        matchesDecoderOption("vd-lavc-skiploopfilter", "nonref") &&
        matchesDecoderOption("audio-buffer", "1.0", "1.000000", "1")
    return directSoftware || legacyCopyTuning || decoderState.implicitHi10pDefaultSoftwareActive
}

private fun MPVView.isUsingGpuNextVo(): Boolean {
    val activeVo = mpvGetPropertyString("current-vo")?.trim()?.lowercase().orEmpty()
    if (activeVo.isNotEmpty()) {
        return activeVo == MPV_VIEW_VO_GPU_NEXT
    }
    val primaryRequestedVo = requestedVideoOutput
        .trim()
        .lowercase()
        .substringBefore(",")
        .trim()
    return primaryRequestedVo == MPV_VIEW_VO_GPU_NEXT
}

private fun MPVView.matchesDecoderOption(name: String, vararg expected: String): Boolean {
    val value = getOptionString(name).trim().lowercase()
    return expected.any { value == it.lowercase() }
}

// Legacy "g_next_framedrop" maps to COPY now that standard tuning uses mpv's default framedrop=vo.
// Unknown values (including the removed legacy "g_next_sw") map to DEFAULT.
internal fun String?.toHi10pFallbackTuning(): String {
    return when (this) {
        MPVView.SHIELD_DECODER_FALLBACK_FRAMEDROP,
        MPVView.SHIELD_DECODER_FALLBACK_COPY -> MPVView.SHIELD_DECODER_FALLBACK_COPY
        else -> MPVView.SHIELD_DECODER_FALLBACK_DEFAULT
    }
}
