package app.mpvnova.player

import android.content.SharedPreferences
import androidx.preference.PreferenceManager

// Shield MediaCodec can't decode 10-bit H.264. Keep the G-NEXT renderer
// but skip MediaCodec so Hi10P starts on lavc software decode.
internal fun MPVView.applyHi10pFallback() {
    applyHi10pFallback(PreferenceManager.getDefaultSharedPreferences(context))
}

internal fun MPVView.applyHi10pFallback(sharedPreferences: SharedPreferences) {
    decoderState.implicitHi10pDefaultSoftwareActive = false
    applyNativeDecoderFallbackPolicy(MPVView.DECODER_MODE_SHIELD_H10P)
    setRuntimeOption("hwdec", MPV_VIEW_HWDEC_NONE)
    applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU_NEXT)
}

internal fun MPVView.isAlreadyRunningHi10pDefaultSoftwareFallback(): Boolean {
    if (!isHi10pH264Video() || !isUsingGpuNextVo()) {
        return false
    }
    return mpvGetPropertyString("hwdec-current")?.trim()?.lowercase() == MPV_VIEW_HWDEC_NONE
}

internal fun MPVView.applyInterlacedFallback() {
    applyHi10pFallback()
    decoderState.interlacedSoftwareFallbackActive = true
}

internal fun MPVView.isHi10pFallbackModeActive(): Boolean {
    val eligibleVideo = isHi10pH264Video() || decoderState.interlacedSoftwareFallbackActive
    if (!eligibleVideo || !isUsingGpuNextVo()) {
        return false
    }
    val directSoftware = matchesDecoderOption("hwdec", MPV_VIEW_HWDEC_NONE)
    return directSoftware || decoderState.implicitHi10pDefaultSoftwareActive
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
