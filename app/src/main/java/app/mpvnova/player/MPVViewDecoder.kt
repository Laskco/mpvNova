package app.mpvnova.player

import android.content.SharedPreferences
import androidx.preference.PreferenceManager

internal val MPVView.currentDecoderMode: String
    get() {
        val requestedHwdec = getOptionString("hwdec").trim().lowercase()
        val requestedVo = requestedVideoOutput.primaryVideoOutput()
        val effectiveHwdec = when {
            requestedHwdec == MPV_VIEW_HWDECS -> hwdecActive.trim().lowercase()
            requestedHwdec.isNotBlank() -> requestedHwdec
            else -> hwdecActive.trim().lowercase()
        }
        return when {
            isHi10pFallbackModeActive() -> MPVView.DECODER_MODE_SHIELD_H10P
            requestedHwdec == MPV_VIEW_HWDEC_AUTO_SAFE -> MPVView.DECODER_MODE_AUTO_SAFE
            requestedVo.startsWith(MPV_VIEW_VO_GPU_NEXT) &&
                requestedHwdec == MPV_VIEW_HWDEC_MEDIACODEC -> MPVView.DECODER_MODE_GNEXT_DIRECT
            requestedVo.startsWith(MPV_VIEW_VO_GPU_NEXT) &&
                requestedHwdec == MPV_VIEW_HWDEC_MEDIACODEC_COPY -> MPVView.DECODER_MODE_GNEXT
            requestedVo.startsWith(MPV_VIEW_VO_GPU_NEXT) && requestedHwdec == MPV_VIEW_HWDECS ->
                if (effectiveHwdec == MPV_VIEW_HWDEC_MEDIACODEC) {
                    MPVView.DECODER_MODE_GNEXT_DIRECT
                } else {
                    MPVView.DECODER_MODE_GNEXT
                }
            requestedHwdec == MPV_VIEW_HWDEC_MEDIACODEC -> MPVView.DECODER_MODE_HW_PLUS
            requestedHwdec == MPV_VIEW_HWDEC_MEDIACODEC_COPY -> MPVView.DECODER_MODE_HW
            requestedHwdec == MPV_VIEW_HWDECS -> if (hwdecActive == MPV_VIEW_HWDEC_MEDIACODEC) {
                MPVView.DECODER_MODE_HW_PLUS
            } else {
                MPVView.DECODER_MODE_HW
            }
            requestedHwdec == MPV_VIEW_HWDEC_NONE &&
                requestedVo.startsWith(MPV_VIEW_VO_GPU_NEXT) -> MPVView.DECODER_MODE_GNEXT
            requestedHwdec == MPV_VIEW_HWDEC_NONE -> MPVView.DECODER_MODE_SW
            hwdecActive == MPV_VIEW_HWDEC_MEDIACODEC -> MPVView.DECODER_MODE_HW_PLUS
            hwdecActive == MPV_VIEW_HWDEC_MEDIACODEC_COPY -> MPVView.DECODER_MODE_HW
            requestedVo.isNotBlank() || requestedHwdec.isNotBlank() -> MPVView.DECODER_MODE_MPV_CONF
            else -> MPVView.DECODER_MODE_SW
        }
    }

internal fun MPVView.isHi10pH264VideoCached(): Boolean =
    decoderState.cachedHi10pH264Video == true

internal fun MPVView.isHi10pH264Video(): Boolean {
    decoderState.cachedHi10pH264Video?.let { return it }
    val codec = selectedVideoTrackString("codec").ifBlank {
        mpvGetPropertyString("video-codec") ?: ""
    }.trim().lowercase()
    val resolved: Boolean? = when {
        codec.isEmpty() -> null
        codec != "h264" -> false
        else -> resolveH264Hi10pState()
    }
    if (resolved != null) decoderState.cachedHi10pH264Video = resolved
    return resolved == true
}

private fun resolveH264Hi10pState(): Boolean? {
    val profile = selectedVideoTrackString("codec-profile").trim().lowercase()
    if (profile.contains("10") || profile.contains("hi10")) return true
    val pixelFormat = (mpvGetPropertyString("video-params/pixelformat") ?: "")
        .trim()
        .lowercase()
    if (pixelFormat.isEmpty()) return null
    return pixelFormat.contains("p10") ||
        pixelFormat.contains("10le")
}

internal fun MPVView.applyDecoderMode(mode: String) {
    invalidateHi10pH264Cache()
    decoderState.implicitHi10pDefaultSoftwareActive = false
    decoderState.interlacedSoftwareFallbackActive = false
    val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    if (mode == MPVView.DECODER_MODE_SW || mode == MPVView.DECODER_MODE_SHIELD_H10P)
        applyNativeDecoderFallbackPolicy(mode)
    when (mode) {
        MPVView.DECODER_MODE_AUTO_SAFE -> {
            applyStandardDecoderTuning(sharedPreferences, defaultVo(sharedPreferences))
            setRuntimeOption("hwdec", MPV_VIEW_HWDEC_AUTO_SAFE)
        }
        MPVView.DECODER_MODE_HW_PLUS -> {
            applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU)
            setRuntimeOption("hwdec", MPV_VIEW_HWDEC_MEDIACODEC)
        }
        MPVView.DECODER_MODE_HW -> {
            applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU)
            setRuntimeOption("hwdec", MPV_VIEW_HWDEC_MEDIACODEC_COPY)
        }
        MPVView.DECODER_MODE_SW -> {
            applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU)
            setRuntimeOption("hwdec", MPV_VIEW_HWDEC_NONE)
        }
        MPVView.DECODER_MODE_GNEXT -> {
            applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU_NEXT)
            setRuntimeOption("hwdec", MPV_VIEW_HWDEC_MEDIACODEC_COPY)
        }
        MPVView.DECODER_MODE_GNEXT_DIRECT -> {
            applyStandardDecoderTuning(sharedPreferences, MPV_VIEW_VO_GPU_NEXT)
            setRuntimeOption("hwdec", MPV_VIEW_HWDEC_MEDIACODEC)
        }
        MPVView.DECODER_MODE_SHIELD_H10P -> {
            applyHi10pFallback(sharedPreferences)
        }
        MPVView.DECODER_MODE_MPV_CONF -> {
            applyMpvConfDecoderOptions()
        }
    }
    applyNativeDecoderFallbackPolicy(mode)
}

internal fun MPVView.fallbackGpuNextToGpu() {
    if (!requestedVideoOutput.trim().lowercase().startsWith(MPV_VIEW_VO_GPU_NEXT))
        return
    invalidateHi10pH264Cache()
    decoderState.implicitHi10pDefaultSoftwareActive = false
    decoderState.interlacedSoftwareFallbackActive = false
    restoreHi10pCopyTuningIfNeeded(PreferenceManager.getDefaultSharedPreferences(context))
    setRuntimeVo(MPV_VIEW_VO_GPU)
}

internal fun MPVView.fallbackGpuNextToCopyHwdec() {
    if (!requestedVideoOutput.trim().lowercase().startsWith(MPV_VIEW_VO_GPU_NEXT))
        return
    invalidateHi10pH264Cache()
    decoderState.implicitHi10pDefaultSoftwareActive = false
    decoderState.interlacedSoftwareFallbackActive = false
    setRuntimeOption("hwdec", MPV_VIEW_HWDEC_MEDIACODEC_COPY)
}

internal fun MPVView.applyStandardDecoderTuning(sharedPreferences: SharedPreferences, vo: String) {
    setRuntimeVo(vo)
    restoreHi10pCopyTuningIfNeeded(sharedPreferences)
    setRuntimeOption("video-sync", defaultVideoSync(sharedPreferences))
    if (sharedPreferences.getBoolean("video_fastdecode", false)) {
        setRuntimeOption("vd-lavc-fast", "yes")
        setRuntimeOption("vd-lavc-skiploopfilter", "nonkey")
    } else {
        setRuntimeOption("vd-lavc-fast", "no")
        setRuntimeOption("vd-lavc-skiploopfilter", "default")
    }
    setRuntimeOption("vd-lavc-threads", "0")
    setRuntimeOption("framedrop", "vo")
    val currentGpuApi = (mpvGetPropertyString("options/gpu-api") ?: mpvGetPropertyString("gpu-api")).orEmpty().trim()
    if (currentGpuApi.isNotEmpty() && !currentGpuApi.equals("auto", ignoreCase = true)) {
        setRuntimeOption("gpu-api", "auto")
    }
    applyNetworkSettings()
}

internal fun MPVView.setRuntimeVo(vo: String) {
    invalidateHi10pH264Cache()
    setVo(vo)
    mpvSetPropertyString("vo", vo)
}

internal fun setRuntimeOption(name: String, value: String) {
    mpvSetOptionString(name, value)
    mpvSetPropertyString(name, value)
}

internal fun MPVView.applyMpvConfDecoderOptions() {
    invalidateHi10pH264Cache()
    decoderState.implicitHi10pDefaultSoftwareActive = false
    decoderState.interlacedSoftwareFallbackActive = false
    restoreHi10pCopyTuningIfNeeded(PreferenceManager.getDefaultSharedPreferences(context))
    applyNativeDecoderFallbackPolicy(MPVView.DECODER_MODE_MPV_CONF)
    setVo(null)
    context.mpvConfOption("vo")?.let(::setRuntimeVo)
    context.mpvConfOption("hwdec")?.let { setRuntimeOption("hwdec", it) }
}

private fun MPVView.restoreHi10pCopyTuningIfNeeded(sharedPreferences: SharedPreferences) {
    if (!decoderState.hi10pCopyTuningApplied) return
    decoderState.hi10pCopyTuningApplied = false
    setRuntimeOption("audio-buffer", decoderState.configuredAudioBuffer.ifBlank { "0.2" })
    val preferredScale = sharedPreferences.getString("video_scale", "").orEmpty()
    setRuntimeOption("scale", preferredScale.ifBlank { decoderState.configuredScale.ifBlank { "bilinear" } })
    val skipLoopFilter = if (sharedPreferences.getBoolean("video_fastdecode", false)) {
        "nonkey"
    } else {
        decoderState.configuredSkipLoopFilter.ifBlank { "default" }
    }
    setRuntimeOption("vd-lavc-skiploopfilter", skipLoopFilter)
}

private fun String.primaryVideoOutput(): String {
    return trim()
        .lowercase()
        .substringBefore(",")
        .trim()
}

private fun selectedVideoTrackString(name: String): String {
    mpvGetPropertyString("current-tracks/video/$name")?.takeIf { it.isNotBlank() }?.let { return it }
    if (mpvGetPropertyInt("current-tracks/video/id") != null) return ""
    val count = mpvGetPropertyInt("track-list/count") ?: 0
    val selectedTrack = (0 until count).firstOrNull { index ->
        mpvGetPropertyString("track-list/$index/type") == "video" &&
            mpvGetPropertyBoolean("track-list/$index/selected") == true
    }
    return selectedTrack?.let { mpvGetPropertyString("track-list/$it/$name") } ?: ""
}
