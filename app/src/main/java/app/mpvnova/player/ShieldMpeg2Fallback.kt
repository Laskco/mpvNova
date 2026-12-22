package app.mpvnova.player

private const val SHIELD_MPEG2_FALLBACK_PROPERTY = "user-data/mpvnova/shield-mpeg2-fallback"
private const val SHIELD_MPEG4_FALLBACK_PROPERTY = "user-data/mpvnova/shield-mpeg4-fallback"

internal fun MPVActivity.syncSoftwareFallbackCodecSettings() {
    val allowAutomaticCodecs =
        decoderFallback.autoDecoderFallback && decoderFallback.sessionDecoderMode == null
    player.applySoftwareFallbackCodecSettings(
        mpeg2Enabled = allowAutomaticCodecs && decoderFallback.mpeg2SoftwareFallbackEnabled,
        mpeg4Enabled = allowAutomaticCodecs && decoderFallback.mpeg4SoftwareFallbackEnabled,
    )
}

internal fun MPVView.applySoftwareFallbackCodecSettings(
    mpeg2Enabled: Boolean,
    mpeg4Enabled: Boolean,
) {
    val codecs = softwareFallbackHwdecCodecs(
        mpeg2Enabled = mpeg2Enabled,
        mpeg4Enabled = mpeg4Enabled,
        configuredCodecs = decoderState.configuredHwdecCodecs,
    )
    setRuntimeOption("hwdec-codecs", codecs)
    mpvSetPropertyString(SHIELD_MPEG2_FALLBACK_PROPERTY, if (mpeg2Enabled) "yes" else "no")
    mpvSetPropertyString(SHIELD_MPEG4_FALLBACK_PROPERTY, if (mpeg4Enabled) "yes" else "no")
}

internal fun softwareFallbackHwdecCodecs(
    mpeg2Enabled: Boolean,
    mpeg4Enabled: Boolean,
    configuredCodecs: String,
): String {
    if (!mpeg2Enabled && !mpeg4Enabled) {
        return configuredCodecs
    }
    val configured = configuredCodecs.split(',').map(String::trim).filter(String::isNotEmpty)
    val base = if (configured.any { it.equals("all", ignoreCase = true) }) {
        MPV_VIEW_HWDEC_CODECS.split(',')
    } else {
        configured
    }
    return base
        .filterNot { codec ->
            (mpeg2Enabled && codec.equals("mpeg2video", ignoreCase = true)) ||
                (mpeg4Enabled && codec.equals("mpeg4", ignoreCase = true))
        }
        .joinToString(",")
        .ifEmpty { "none" }
}
