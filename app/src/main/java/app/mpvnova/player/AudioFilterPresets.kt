// MayBeConstant suppressed: promoting to const val would force UPPER_SNAKE
// names, breaking call sites. Kept camelCase for source compat.
@file:Suppress("MayBeConstant")

package app.mpvnova.player

// Audio-filter preset chains for the player UI. mpv filter slot labels
// (@-prefixed) let us add/replace/drop a single slot without rebuilding
// the whole chain.

internal val voiceBoostFilterLabel = "@voiceboost"
internal val volumeBoostFilterLabel = "@volumeboost"
internal val downmixFilterLabel = "@dialoguedownmix"
internal val drcAudioStageFilterLabel = "@drcaudio"

/** Smooth real-time leveler (pure dynamics, no baked-in EQ, safe ceiling). */
internal val levelerFilterBody =
    "dynaudnorm=framelen=420:gausssize=7:peak=0.93:maxgain=6.0:coupling=1," +
        "acompressor=threshold=-22dB:ratio=1.75:attack=18:release=320:knee=3.0:" +
        "link=average:detection=rms:makeup=1.08," +
        "alimiter=limit=0.96:attack=2:release=20:level=false"

/** Core DRC body. */
internal val drcFilterBody = "dynaudnorm=f=100:p=1/sqrt(2):m=100:s=12:g=11"
internal val drcPlusCompressorFilterBody =
    "acompressor=threshold=0.025:ratio=10:attack=3:release=130:makeup=2.3:knee=2:" +
        "detection=peak:link=maximum"
internal val drcPlusLimiterFilterBody = "alimiter=limit=0.95:attack=5:release=50:level=false"
internal val drcVoiceLimiterFilterBody = "alimiter=limit=0.90:attack=5:release=80:level=false"

// Keep normal DRC's quiet-passage lift; shape speech and compress peaks with makeup gain.
internal val drcVoiceFilterBody =
    "$drcFilterBody," +
        "bass=g=-9:f=180:t=q:w=0.7," +
        "equalizer=f=2400:t=q:w=0.8:g=2.5," +
        "acompressor=threshold=0.18:ratio=4:attack=5:release=220:makeup=2.4:knee=2.8:" +
        "detection=rms:link=maximum," +
        drcVoiceLimiterFilterBody

internal val drcDecoderScaleOff = "0"
internal val drcPlusEac3DecoderScale = "0.8"

internal const val NIGHT_MODE_OFF_LEVEL = 0
internal const val NIGHT_MODE_LEVELER_LEVEL = 1
internal const val NIGHT_MODE_DRC_LEVEL = 2
internal const val NIGHT_MODE_DRC_PLUS_LEVEL = 3
internal const val NIGHT_MODE_DRC_VOICE_LEVEL = 4

internal val volumeBoostStepsDb = VOLUME_BOOST_STEPS_DB

// Preset label string resource IDs — indexed by preset level (0 = off).
internal val voiceBoostPresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.voice_boost_preset_light,
    R.string.voice_boost_preset_clear,
    R.string.voice_boost_preset_strong,
)

internal val downmixPresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.dialogue_downmix_preset_balanced,
    R.string.dialogue_downmix_preset_dialogue,
    R.string.dialogue_downmix_preset_strong_center,
    R.string.dialogue_downmix_preset_max_center,
)

internal val nightModePresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.night_mode_preset_leveler,
    R.string.night_mode_preset_drc,
    R.string.night_mode_preset_drc_plus,
    R.string.night_mode_preset_drc_voice,
)

internal fun activeNightModePresetLabelIds(beta: Boolean): IntArray =
    if (beta) betaNightModePresetLabelIds else nightModePresetLabelIds

internal fun activeVoiceBoostPresets(beta: Boolean, useDrcVoiceEq: Boolean): List<String> = when {
    beta -> betaVoiceBoostPresets
    useDrcVoiceEq -> drcVoiceBoostPresets
    else -> voiceBoostPresets
}

internal val voiceBoostPresets: List<String> = listOf(
    "",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=76:p=2," +
        "equalizer=f=180:t=q:w=0.8:g=-0.8," +
        "equalizer=f=360:t=q:w=1.0:g=-0.9," +
        "equalizer=f=1300:t=q:w=1.1:g=1.2," +
        "equalizer=f=2400:t=q:w=0.9:g=1.8," +
        "equalizer=f=3500:t=q:w=0.9:g=1.4," +
        "equalizer=f=6600:t=q:w=1.0:g=-0.3]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=82:p=2," +
        "equalizer=f=172:t=q:w=0.8:g=-1.2," +
        "equalizer=f=360:t=q:w=1.0:g=-1.3," +
        "equalizer=f=1450:t=q:w=1.1:g=1.8," +
        "equalizer=f=2620:t=q:w=0.9:g=2.7," +
        "equalizer=f=3720:t=q:w=0.9:g=2.0," +
        "equalizer=f=6900:t=q:w=1.0:g=-0.4]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=88:p=2," +
        "equalizer=f=165:t=q:w=0.8:g=-1.8," +
        "equalizer=f=360:t=q:w=1.0:g=-1.9," +
        "equalizer=f=1600:t=q:w=1.1:g=2.4," +
        "equalizer=f=2900:t=q:w=0.9:g=3.6," +
        "equalizer=f=4000:t=q:w=0.9:g=2.6," +
        "equalizer=f=7200:t=q:w=1.0:g=-0.6]",
)

/**
 * Voice-boost variant tuned to sit on top of DRC/DRC+/DRC Voice so EQ does not
 * fight aggressive dynamics processing. Same length / level mapping as [voiceBoostPresets].
 */
internal val drcVoiceBoostPresets: List<String> = listOf(
    "",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=70:p=2," +
        "equalizer=f=220:t=q:w=0.9:g=-0.7," +
        "equalizer=f=520:t=q:w=1.0:g=-0.8," +
        "equalizer=f=1100:t=q:w=1.1:g=1.2," +
        "equalizer=f=1650:t=q:w=1.0:g=2.2," +
        "equalizer=f=2500:t=q:w=0.95:g=2.4," +
        "equalizer=f=3600:t=q:w=1.0:g=0.8," +
        "equalizer=f=6400:t=q:w=1.0:g=-1.0]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=73:p=2," +
        "equalizer=f=205:t=q:w=0.9:g=-1.1," +
        "equalizer=f=490:t=q:w=1.0:g=-1.2," +
        "equalizer=f=1175:t=q:w=1.1:g=1.8," +
        "equalizer=f=1800:t=q:w=1.0:g=3.1," +
        "equalizer=f=2675:t=q:w=0.95:g=3.3," +
        "equalizer=f=3675:t=q:w=1.0:g=1.0," +
        "equalizer=f=6700:t=q:w=1.0:g=-1.3]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=76:p=2," +
        "equalizer=f=190:t=q:w=0.9:g=-1.6," +
        "equalizer=f=460:t=q:w=1.0:g=-1.7," +
        "equalizer=f=1250:t=q:w=1.1:g=2.4," +
        "equalizer=f=1950:t=q:w=1.0:g=4.0," +
        "equalizer=f=2900:t=q:w=0.95:g=4.2," +
        "equalizer=f=3800:t=q:w=1.0:g=1.2," +
        "equalizer=f=7000:t=q:w=1.0:g=-1.6]",
)
