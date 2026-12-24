package app.mpvnova.player

internal fun MPVActivity.volumeBoostFilter(): String {
    if (audioFilters.alternativeAudioFilters) return alternativeVolumeBoostFilter()
    val boostDb = audioFilters.volumeBoostDb
    if (isNightModeOn()) {
        val limit = when {
            boostDb <= BOOST_LIMIT_LIGHT_DB -> "0.97"
            boostDb <= BOOST_LIMIT_MODERATE_DB -> "0.95"
            boostDb <= BOOST_LIMIT_STRONG_DB -> "0.93"
            boostDb <= BOOST_LIMIT_HIGH_DB -> "0.91"
            else -> "0.89"
        }
        return "$volumeBoostFilterLabel:lavfi=[" +
            "volume=${boostDb}dB," +
            "alimiter=limit=$limit:attack=2:release=20:level=false]"
    }

    val settings = when {
        boostDb <= BOOST_LIMIT_LIGHT_DB -> Triple("-19dB", "1.6", "0.95")
        boostDb <= BOOST_LIMIT_MODERATE_DB -> Triple("-20dB", "1.9", "0.93")
        boostDb <= BOOST_LIMIT_STRONG_DB -> Triple("-21dB", "2.2", "0.91")
        boostDb <= BOOST_LIMIT_HIGH_DB -> Triple("-22dB", "2.5", "0.89")
        else -> Triple("-23dB", "2.8", "0.87")
    }
    return "$volumeBoostFilterLabel:lavfi=[" +
        "acompressor=threshold=${settings.first}:ratio=${settings.second}:attack=6:" +
        "release=90:knee=3.0:link=average:detection=rms:makeup=1.02," +
        "volume=${boostDb}dB," +
        "alimiter=limit=${settings.third}:attack=2:release=20:level=false]"
}

internal fun MPVActivity.buildNightModeAudioStageFilter(preInit: Boolean = false): String {
    if (audioFilters.alternativeAudioFilters) return buildAlternativeNightModeAudioStageFilter(preInit)
    return when (audioFilters.nightModeLevel) {
        NIGHT_MODE_LEVELER_LEVEL -> "$drcAudioStageFilterLabel:lavfi=[$levelerFilterBody]"
        NIGHT_MODE_DRC_PLUS_LEVEL -> buildDrcPlusAudioStageFilter(preInit)
        NIGHT_MODE_DRC_VOICE_LEVEL -> buildDrcVoiceAudioStageFilter(preInit)
        else -> buildDrcAudioStageFilter(preInit)
    }
}

private fun MPVActivity.buildDrcAudioStageFilter(preInit: Boolean): String {
    val stageFilters = listOf(
        buildDrcAresampleFilter(preInit),
        drcFilterBody.trimEnd(','),
        "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT",
    )
    return "$drcAudioStageFilterLabel:lavfi=[${stageFilters.joinToString(",")}]"
}

private fun MPVActivity.buildDrcPlusAudioStageFilter(preInit: Boolean): String {
    val stageFilters = mutableListOf<String>()
    stageFilters += buildDrcAresampleFilter(preInit)
    if (preInit || !currentAudioCodecName().isEac3CodecName()) {
        stageFilters += drcPlusCompressorFilterBody
    }
    stageFilters += drcPlusLimiterFilterBody
    stageFilters += "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return "$drcAudioStageFilterLabel:lavfi=[${stageFilters.joinToString(",")}]"
}

private fun MPVActivity.buildDrcVoiceAudioStageFilter(preInit: Boolean): String {
    val stageFilters = mutableListOf(buildDrcAresampleFilter(preInit))
    if (!preInit && currentAudioChannelCount() == STEREO_CHANNEL_COUNT) {
        stageFilters += drcVoiceStereoPrefix
    }
    stageFilters += drcVoiceFilterBody
    stageFilters += "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return "$drcAudioStageFilterLabel:lavfi=[${stageFilters.joinToString(",")}]"
}

internal fun MPVActivity.getVoiceBoostLabel(): String {
    val labels = activeVoiceBoostPresetLabelIds(audioFilters.alternativeAudioFilters)
    return getString(labels[audioFilters.voiceBoostLevel.coerceIn(0, labels.lastIndex)])
}

internal fun MPVActivity.getDownmixBaseLabel(): String {
    val labels = activeDownmixPresetLabelIds(audioFilters.alternativeAudioFilters)
    return getString(labels[audioFilters.downmixLevel.coerceIn(0, labels.lastIndex)])
}

internal fun MPVActivity.getDownmixLabel(channels: Int?): String {
    if (channels == null) return getString(R.string.filter_value_off)
    return if (channels >= MIN_SURROUND_CHANNELS) {
        getString(R.string.format_downmix_active, getDownmixBaseLabel(), channels)
    } else if (channels <= STEREO_CHANNEL_COUNT) {
        getString(R.string.format_downmix_stereo, getDownmixBaseLabel())
    } else {
        getString(R.string.format_downmix_multichannel, getDownmixBaseLabel(), channels)
    }
}

internal fun MPVActivity.getVolumeBoostLabel(): String {
    return if (audioFilters.volumeBoostDb > 0) {
        getString(R.string.format_db, audioFilters.volumeBoostDb)
    } else {
        getString(R.string.filter_value_off)
    }
}
