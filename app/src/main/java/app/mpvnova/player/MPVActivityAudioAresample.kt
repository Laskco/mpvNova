package app.mpvnova.player

import android.util.Log

internal const val AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT = "flt"
private const val MAX_CENTER_MIX_LEVEL = "3.5"

internal fun stableAudioAresampleOptions(controlledDownmixActive: Boolean): String {
    val options = mutableListOf<String>()
    if (controlledDownmixActive) {
        options += "in_chlayout=stereo"
        options += "out_chlayout=stereo"
    }
    options += "out_sample_fmt=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return options.joinToString(":")
}

internal fun maxCenterDownmixAresampleFilter(): String =
    "aresample=out_chlayout=stereo:out_sample_fmt=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT:" +
        "center_mix_level=$MAX_CENTER_MIX_LEVEL:rematrix_maxval=1.0"

internal fun MPVActivity.buildDrcAresampleFilter(preInit: Boolean = false): String {
    val sourceChannels = if (preInit) STEREO_CHANNEL_COUNT else currentAudioChannelCount()
    val controlledDownmixActive = isDownmixOn() && sourceChannels >= MIN_SURROUND_CHANNELS
    val options = stableAudioAresampleOptions(controlledDownmixActive)
    Log.i(
        MPV_ACTIVITY_TAG,
        if (controlledDownmixActive) {
            "DRC using controlled Surround Downmix output: ${sourceChannels}ch -> stereo"
        } else {
            "DRC active without forced surround downmix: ${sourceChannels}ch source"
        },
    )
    return "aresample=$options"
}
