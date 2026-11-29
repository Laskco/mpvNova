package app.mpvnova.player

import java.util.Locale
import kotlin.math.roundToInt

internal fun MPVActivity.drcVolumeMultiplier(): String {
    // The native player stores integer gain percentages and its transcoder converts
    // them to a linear multiplier via percent/100.
    val percent = (Math.pow(DB_TO_LINEAR_BASE, audioFilters.volumeBoostDb / DB_POWER_DIVISOR) *
        PERCENT_SCALE_DOUBLE).roundToInt()
    val rounded = percent / PERCENT_SCALE_DOUBLE
    return if (rounded == rounded.toInt().toDouble()) {
        rounded.toInt().toString()
    } else {
        String.format(Locale.US, "%.3f", rounded)
            .trimEnd('0')
            .trimEnd('.')
    }
}

internal fun MPVActivity.volumeBoostFilter(): String {
    val boostDb = audioFilters.volumeBoostDb
    val dynamicsAlreadyManaged = isAudioNormOn() || isNightModeOn()
    if (dynamicsAlreadyManaged) {
        val limit = when {
            boostDb <= BOOST_LIMIT_LIGHT_DB -> "0.97"
            boostDb <= BOOST_LIMIT_MODERATE_DB -> "0.95"
            boostDb <= BOOST_LIMIT_STRONG_DB -> "0.93"
            boostDb <= BOOST_LIMIT_HIGH_DB -> "0.91"
            else -> "0.89"
        }
        return "$volumeBoostFilterLabel:lavfi=[" +
            "volume=${boostDb}dB," +
            "alimiter=limit=$limit:attack=2:release=20]"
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
        "alimiter=limit=${settings.third}:attack=2:release=20]"
}

internal fun MPVActivity.buildDrcAudioStageFilter(preInit: Boolean = false): String {
    val stageFilters = mutableListOf<String>()
    if (isVolumeBoostOn())
        stageFilters += "volume=${drcVolumeMultiplier()}"
    stageFilters += drcFilterBody.trimEnd(',')
    stageFilters += buildDrcAresampleFilter(preInit)
    return "$drcAudioStageFilterLabel:lavfi=[${stageFilters.joinToString(",")}]"
}

internal fun MPVActivity.buildDrcPlusAudioStageFilter(preInit: Boolean = false): String {
    val stageFilters = mutableListOf<String>()
    if (isVolumeBoostOn())
        stageFilters += "volume=${drcVolumeMultiplier()}"
    stageFilters += buildDrcAresampleFilter(preInit)
    if (preInit || !currentAudioCodecName().isEac3CodecName())
        stageFilters += drcPlusCompressorFilterBody
    stageFilters += drcPlusLimiterFilterBody
    stageFilters += "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return "$drcAudioStageFilterLabel:lavfi=[${stageFilters.joinToString(",")}]"
}

internal fun MPVActivity.buildNightModeAudioStageFilter(preInit: Boolean = false): String {
    return when (audioFilters.nightModeLevel) {
        NIGHT_MODE_DRC_PLUS_LEVEL -> buildDrcPlusAudioStageFilter(preInit)
        NIGHT_MODE_DRC_VOICE_LEVEL,
        NIGHT_MODE_DRC_VOICE_HIGH_LEVEL -> buildDrcVoiceAudioStageFilter(preInit)
        else -> buildDrcAudioStageFilter(preInit)
    }
}

internal fun MPVActivity.buildDrcVoiceAudioStageFilter(preInit: Boolean = false): String {
    val stageFilters = mutableListOf<String>()
    if (isVolumeBoostOn())
        stageFilters += "volume=${drcVolumeMultiplier()}"
    // Apply an explicitly selected center downmix before EQ and the final peak limiter.
    stageFilters += buildDrcAresampleFilter(preInit)
    stageFilters += if (audioFilters.nightModeLevel == NIGHT_MODE_DRC_VOICE_HIGH_LEVEL) {
        drcVoiceHighFilterBody
    } else {
        drcVoiceFilterBody
    }
    stageFilters += "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return "$drcAudioStageFilterLabel:lavfi=[${stageFilters.joinToString(",")}]"
}

internal fun MPVActivity.getVoiceBoostLabel(): String =
    getString(voiceBoostPresetLabelIds[audioFilters.voiceBoostLevel])

internal fun MPVActivity.getDownmixBaseLabel(): String =
    getString(downmixPresetLabelIds[audioFilters.downmixLevel])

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
