package app.mpvnova.player

internal fun MPVActivity.applyNightModeDecoderDrcScale(preInit: Boolean = false): Boolean {
    val isEac3 = !preInit && currentAudioCodecName().isEac3CodecName()
    val decoderScale = if (
        isEac3 && isDrcPlusNightModeLevel(audioFilters.nightModeLevel, audioFilters.alternativeAudioFilters)
    ) {
        drcPlusEac3DecoderScale
    } else {
        drcDecoderScaleOff
    }
    val previousScale = audioFilters.lastAppliedDecoderDrcScale
    if (decoderScale == previousScale) return false
    if (preInit) {
        mpvSetOptionString("ad-lavc-ac3drc", decoderScale)
    } else {
        setRuntimeOption("ad-lavc-ac3drc", decoderScale)
    }
    audioFilters.lastAppliedDecoderDrcScale = decoderScale
    return !preInit && isEac3 && previousScale != null
}

internal fun MPVActivity.reinitActiveAudioTrackForDecoderChange() {
    val activeAid = mpvGetPropertyInt("current-tracks/audio/id")
        ?: mpvGetPropertyInt("aid")
        ?: return
    if (activeAid <= 0) return
    audioFilters.drcDecoderReloadTargetAid = activeAid
    mpvSetPropertyString("aid", "no")
    mpvSetPropertyString("aid", activeAid.toString())
}

internal fun MPVActivity.reinitActiveAudioTrackForPassthroughChange() {
    val activeAid = mpvGetPropertyInt("current-tracks/audio/id")
        ?: mpvGetPropertyInt("aid")
        ?: return
    if (activeAid <= 0) return
    audioFilters.passthroughReloadTargetAid = activeAid
    mpvSetPropertyString("aid", "no")
    mpvSetPropertyString("aid", activeAid.toString())
}
