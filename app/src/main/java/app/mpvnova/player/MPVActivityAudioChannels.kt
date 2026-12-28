package app.mpvnova.player

import java.util.Locale

internal fun MPVActivity.isDownmixOn() = audioFilters.isDownmixOn

internal fun MPVActivity.channelCountFromLayout(layout: String): Int {
    val normalized = layout.trim().lowercase(Locale.US)
    return when {
        normalized == "mono" -> MONO_CHANNEL_COUNT
        normalized == "stereo" || normalized == "2.0" -> STEREO_CHANNEL_COUNT
        normalized.contains("7.1") -> SURROUND_7_1_CHANNEL_COUNT
        normalized.contains("6.1") -> SURROUND_6_1_CHANNEL_COUNT
        normalized.contains("5.1") -> SURROUND_5_1_CHANNEL_COUNT
        normalized.contains("5.0") -> SURROUND_5_0_CHANNEL_COUNT
        normalized.contains("4.0") -> QUAD_CHANNEL_COUNT
        normalized.contains("3.1") -> QUAD_CHANNEL_COUNT
        normalized.contains("3.0") -> FRONT_3_0_CHANNEL_COUNT
        else -> STEREO_CHANNEL_COUNT
    }
}

private fun MPVActivity.cachedAudioTrackChannelCount(): Int? {
    val activeAid = psc.aid
    if (activeAid == -1) return null
    val snapshotTrack = player.trackSnapshot.firstOrNull { track ->
        track.type == "audio" && track.selected && track.id == activeAid
    } ?: return null
    return when {
        snapshotTrack.demuxChannelCount > 0 -> snapshotTrack.demuxChannelCount
        snapshotTrack.demuxChannels.isNotBlank() -> channelCountFromLayout(snapshotTrack.demuxChannels)
        else -> null
    }
}

internal fun MPVActivity.selectedAudioTrackChannelCount(): Int? =
    cachedAudioTrackChannelCount() ?: if (mpvGetPropertyInt("current-tracks/audio/id") != null) {
        audioTrackChannelCount("current-tracks/audio")
    } else {
        val trackCount = mpvGetPropertyInt("track-list/count") ?: 0
        (0 until trackCount)
            .firstOrNull { index ->
                mpvGetPropertyString("track-list/$index/type") == "audio" &&
                    mpvGetPropertyBoolean("track-list/$index/selected") == true
            }
            ?.let(::audioTrackChannelCount)
    }

internal fun MPVActivity.audioTrackChannelCount(index: Int): Int? =
    audioTrackChannelCount("track-list/$index")

private fun MPVActivity.audioTrackChannelCount(prefix: String): Int? {
    mpvGetPropertyInt("$prefix/demux-channel-count")?.let { count ->
        if (count > 0) return count
    }
    return mpvGetPropertyString("$prefix/demux-channels")?.let(::channelCountFromLayout)
        ?: mpvGetPropertyString("$prefix/audio-channels")?.let(::channelCountFromLayout)
}

internal fun MPVActivity.currentAudioChannelCount(): Int {
    return selectedAudioTrackChannelCount()?.takeIf { it > 0 }
        ?: mpvGetPropertyInt("audio-params/channel-count")?.takeIf { it > 0 }
        ?: mpvGetPropertyString("audio-params/channels")?.let(::channelCountFromLayout)
        ?: STEREO_CHANNEL_COUNT
}

internal fun MPVActivity.surroundDialogueDownmixFilter(preInit: Boolean = false): String? {
    if (audioFilters.alternativeAudioFilters) return alternativeSurroundDialogueDownmixFilter(preInit)
    if (preInit || currentAudioChannelCount() < MIN_SURROUND_CHANNELS) return null
    val filterBody = when (audioFilters.downmixLevel) {
        DOWNMIX_BALANCED_LEVEL -> "pan=stereo|" +
            "FL=0.88*FL+0.78*FC+0.24*BL+0.24*SL+0.08*BR+0.08*SR+0.18*LFE|" +
            "FR=0.88*FR+0.78*FC+0.24*BR+0.24*SR+0.08*BL+0.08*SL+0.18*LFE"
        DOWNMIX_DIALOGUE_LEVEL -> "pan=stereo|" +
            "FL=0.80*FL+0.94*FC+0.17*BL+0.17*SL+0.05*BR+0.05*SR+0.14*LFE|" +
            "FR=0.80*FR+0.94*FC+0.17*BR+0.17*SR+0.05*BL+0.05*SL+0.14*LFE"
        DOWNMIX_STRONG_CENTER_LEVEL -> "pan=stereo|" +
            "FL=0.72*FL+1.10*FC+0.12*BL+0.12*SL+0.03*BR+0.03*SR+0.10*LFE|" +
            "FR=0.72*FR+1.10*FC+0.12*BR+0.12*SR+0.03*BL+0.03*SL+0.10*LFE"
        DOWNMIX_MAX_CENTER_LEVEL -> maxCenterDownmixAresampleFilter()
        else -> return null
    }
    return "$downmixFilterLabel:lavfi=[$filterBody]"
}
