package app.mpvnova.player

internal class MPVViewDecoderState {
    var configuredHwdecCodecs: String = MPV_VIEW_HWDEC_CODECS
    var configuredSoftwareFallback: String = "3"
    var configuredHrSeek: String = "default"
    var configuredAudioBuffer: String = "0.2"
    var configuredScale: String = "bilinear"
    var configuredSkipLoopFilter: String = "default"
    @Volatile
    var hi10pCopyTuningApplied: Boolean = false
    @Volatile
    var cachedHi10pH264Video: Boolean? = null
    @Volatile
    var implicitHi10pDefaultSoftwareActive: Boolean = false
    @Volatile
    var videoInterlaced: Boolean = false
    @Volatile
    var interlacedSoftwareFallbackActive: Boolean = false

    fun invalidateHi10pH264Cache() {
        cachedHi10pH264Video = null
    }
}
