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

/** Core DRC body: trim sub-speech rumble before dynaudnorm so bass hits do not duck dialogue. */
internal val drcFilterBody =
    "highpass=f=65:p=2,dynaudnorm=f=100:p=1/sqrt(2):m=25:s=12:g=11"
internal val drcPlusCompressorFilterBody =
    "acompressor=threshold=0.025:ratio=10:attack=3:release=130:makeup=2.3:knee=2:" +
        "detection=peak:link=maximum"
internal val drcPlusLimiterFilterBody = "alimiter=limit=0.95:attack=5:release=50:level=false"
internal val drcVoiceLimiterFilterBody = "alimiter=limit=0.90:attack=5:release=80:level=false"
internal val drcVoiceStereoPrefix = "stereotools=mlev=1.08:slev=0.80"

// Trim low-end mud before dynaudnorm so bass/music hits do not duck speech,
// then add gentle presence lift and smooth peak compression.
internal val drcVoiceFilterBody =
    "highpass=f=75:p=2," +
        "bass=g=-3.5:f=160:t=q:w=0.7," +
        "dynaudnorm=f=100:p=1/sqrt(2):m=25:s=12:g=11," +
        "equalizer=f=2400:t=q:w=0.8:g=2.0," +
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

internal fun activeVoiceBoostPresetLabelIds(alternative: Boolean): IntArray =
    if (alternative) alternativeVoiceBoostPresetLabelIds else voiceBoostPresetLabelIds

internal fun activeVolumeBoostStepsDb(alternative: Boolean): IntArray =
    if (alternative) alternativeVolumeBoostStepsDb else volumeBoostStepsDb

internal fun activeNightModePresetLabelIds(alternative: Boolean): IntArray =
    if (alternative) alternativeNightModePresetLabelIds else nightModePresetLabelIds

internal fun activeDownmixPresetLabelIds(alternative: Boolean): IntArray =
    if (alternative) alternativeDownmixPresetLabelIds else downmixPresetLabelIds

internal fun isDrcPlusNightModeLevel(level: Int, alternative: Boolean): Boolean =
    if (alternative) level == ALT_NIGHT_MODE_DRC_PLUS_LEVEL else level == NIGHT_MODE_DRC_PLUS_LEVEL

internal fun activeVoiceBoostPresets(alternative: Boolean, useDrcVoiceEq: Boolean): List<String> = when {
    alternative -> alternativeVoiceBoostPresets
    useDrcVoiceEq -> drcVoiceBoostPresets
    else -> voiceBoostPresets
}

internal val voiceBoostPresets: List<String> = listOf(
    "",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=70:p=2," +
        "equalizer=f=260:t=q:w=1.0:g=-1.2," +
        "equalizer=f=2400:t=q:w=0.75:g=1.6," +
        "equalizer=f=6800:t=q:w=1.1:g=-0.8]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=75:p=2," +
        "equalizer=f=260:t=q:w=1.0:g=-2.0," +
        "equalizer=f=2450:t=q:w=0.75:g=2.4," +
        "equalizer=f=6800:t=q:w=1.1:g=-1.2]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=80:p=2," +
        "equalizer=f=250:t=q:w=1.0:g=-2.8," +
        "equalizer=f=2500:t=q:w=0.75:g=3.2," +
        "equalizer=f=6600:t=q:w=1.1:g=-1.6]",
)

/**
 * Voice-boost variant tuned to sit on top of DRC/DRC+/DRC Voice with a slightly
 * gentler single-peak presence lift so EQ does not get harsh or strenuous.
 * Same length / level mapping as [voiceBoostPresets].
 */
internal val drcVoiceBoostPresets: List<String> = listOf(
    "",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=70:p=2," +
        "equalizer=f=260:t=q:w=1.0:g=-1.2," +
        "equalizer=f=2400:t=q:w=0.75:g=1.4," +
        "equalizer=f=6800:t=q:w=1.1:g=-0.8]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=75:p=2," +
        "equalizer=f=260:t=q:w=1.0:g=-2.0," +
        "equalizer=f=2450:t=q:w=0.75:g=2.2," +
        "equalizer=f=6800:t=q:w=1.1:g=-1.2]",
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=80:p=2," +
        "equalizer=f=250:t=q:w=1.0:g=-2.8," +
        "equalizer=f=2500:t=q:w=0.75:g=3.0," +
        "equalizer=f=6600:t=q:w=1.1:g=-1.6]",
)
