@file:Suppress("MayBeConstant")

package app.mpvnova.player

// Research-backed Alternative audio filter presets (10 options per category):
// - ANSI S3.5 single-peak subtractive-first Voice Boost (10 progressive levels)
// - 10 fine-grained Volume Boost steps (+2 dB to +20 dB) with safe -1.0 dBFS ceiling
// - 10 Dynamics presets from gentle levelers to 3-band Linkwitz-Riley multiband DRC & Anime+
// - 10 standards-aligned Surround Downmix presets (LFE omitted, 5.1/7.1 aware, '<' headroom)

internal const val ALT_NIGHT_MODE_GENTLE_LEVEL = 1
internal const val ALT_NIGHT_MODE_LEVELER_LEVEL = 2
internal const val ALT_NIGHT_MODE_SOFT_DRC_LEVEL = 3
internal const val ALT_NIGHT_MODE_DRC_LEVEL = 4
internal const val ALT_NIGHT_MODE_DRC_PLUS_LEVEL = 5
internal const val ALT_NIGHT_MODE_LATE_NIGHT_LEVEL = 6
internal const val ALT_NIGHT_MODE_CINEMA_LEVEL = 7
internal const val ALT_NIGHT_MODE_DIALOGUE_LEVEL = 8
internal const val ALT_NIGHT_MODE_ANIME_LEVEL = 9
internal const val ALT_NIGHT_MODE_ANIME_PLUS_LEVEL = 10

internal val alternativeVoiceBoostPresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.alt_voice_boost_warm,
    R.string.alt_voice_boost_subtle,
    R.string.voice_boost_preset_light,
    R.string.alt_voice_boost_natural,
    R.string.voice_boost_preset_clear,
    R.string.alt_voice_boost_crisp,
    R.string.voice_boost_preset_strong,
    R.string.alt_voice_boost_focused,
    R.string.alt_voice_boost_broadcast,
    R.string.alt_voice_boost_max_speech,
)

@Suppress("MagicNumber")
internal val alternativeVolumeBoostStepsDb = intArrayOf(
    0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20,
)

internal val alternativeNightModePresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.alt_night_mode_gentle,
    R.string.night_mode_preset_leveler,
    R.string.alt_night_mode_soft_drc,
    R.string.night_mode_preset_drc,
    R.string.night_mode_preset_drc_plus,
    R.string.alt_night_mode_late_night,
    R.string.alt_night_mode_cinema,
    R.string.night_mode_preset_dialogue,
    R.string.night_mode_preset_anime,
    R.string.alt_night_mode_anime_plus,
)

internal val alternativeDownmixPresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.alt_downmix_itu,
    R.string.alt_downmix_cinema,
    R.string.dialogue_downmix_preset_balanced,
    R.string.alt_downmix_warm_tv,
    R.string.alt_downmix_clear,
    R.string.dialogue_downmix_preset_dialogue,
    R.string.alt_downmix_voice_focus,
    R.string.dialogue_downmix_preset_strong_center,
    R.string.alt_downmix_night_center,
    R.string.dialogue_downmix_preset_max_center,
)

internal val alternativeSafetyLimiterFilterBody =
    "alimiter=limit=0.89:attack=4:release=55:level=false"

private fun voiceEqPreset(
    highpassHz: Int,
    mudHz: Int,
    mudGainDb: String,
    presenceHz: Int,
    presenceGainDb: String,
    sibilanceHz: Int,
    sibilanceGainDb: String,
): String =
    "$voiceBoostFilterLabel:lavfi=[" +
        "highpass=f=$highpassHz:p=2," +
        "equalizer=f=$mudHz:t=q:w=1.0:g=$mudGainDb," +
        "equalizer=f=$presenceHz:t=q:w=0.75:g=$presenceGainDb," +
        "equalizer=f=$sibilanceHz:t=q:w=1.1:g=$sibilanceGainDb]"

@Suppress("MagicNumber")
internal val alternativeVoiceBoostPresets: List<String> = listOf(
    "",
    voiceEqPreset(65, 250, "-0.8", 2200, "0.9", 6800, "-0.5"),
    voiceEqPreset(70, 260, "-1.0", 2300, "1.2", 6800, "-0.7"),
    voiceEqPreset(70, 260, "-1.2", 2400, "1.5", 6800, "-0.8"),
    voiceEqPreset(72, 260, "-1.6", 2400, "1.8", 6800, "-1.0"),
    voiceEqPreset(75, 260, "-2.0", 2450, "2.2", 6800, "-1.2"),
    voiceEqPreset(78, 255, "-2.4", 2500, "2.6", 6700, "-1.4"),
    voiceEqPreset(80, 250, "-2.8", 2500, "3.0", 6600, "-1.6"),
    voiceEqPreset(85, 240, "-3.2", 2550, "3.4", 6500, "-1.8"),
    voiceEqPreset(90, 230, "-3.6", 2600, "3.8", 6400, "-2.0"),
    voiceEqPreset(95, 220, "-4.0", 2650, "4.2", 6200, "-2.2"),
)

private val alternativeGentleLevelerBody =
    "dynaudnorm=framelen=450:gausssize=9:peak=0.89:maxgain=3.5:coupling=1," +
        "acompressor=threshold=-20dB:ratio=1.5:attack=20:release=320:knee=4.0:" +
        "link=maximum:detection=rms:makeup=1.04," +
        alternativeSafetyLimiterFilterBody

private val alternativeLevelerFilterBody =
    "dynaudnorm=framelen=400:gausssize=9:peak=0.89:maxgain=4.5:coupling=1," +
        "acompressor=threshold=-22dB:ratio=1.7:attack=18:release=300:knee=4.0:" +
        "link=maximum:detection=rms:makeup=1.06," +
        alternativeSafetyLimiterFilterBody

private fun multibandGraph(
    lowComp: String,
    midComp: String,
    highComp: String,
    bandWeights: String,
    postChain: String,
): String =
    "acrossover=split=220 3800:order=4th[lo][mid][hi];" +
        "[lo]acompressor=$lowComp[clo];" +
        "[mid]acompressor=$midComp[cmid];" +
        "[hi]acompressor=$highComp[chi];" +
        "[clo][cmid][chi]amix=inputs=3:weights=$bandWeights:normalize=0,$postChain"

private val alternativeSoftDrcCore = multibandGraph(
    lowComp = "threshold=-22dB:ratio=3.2:attack=12:release=200:knee=4.5:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-24dB:ratio=2.0:attack=14:release=240:knee=4.5:detection=rms:link=maximum:makeup=1.18",
    highComp = "threshold=-21dB:ratio=2.8:attack=6:release=160:knee=4.5:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.95 1 0.96",
    postChain = "dynaudnorm=framelen=320:gausssize=7:peak=0.88:maxgain=4.5:coupling=1," +
        alternativeSafetyLimiterFilterBody,
)

private val alternativeDrcMultibandCore = multibandGraph(
    lowComp = "threshold=-24dB:ratio=4.5:attack=10:release=180:knee=4:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-26dB:ratio=2.6:attack=12:release=220:knee=4:detection=rms:link=maximum:makeup=1.30",
    highComp = "threshold=-22dB:ratio=3.5:attack=5:release=140:knee=4:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.92 1 0.95",
    postChain = "dynaudnorm=framelen=280:gausssize=7:peak=0.88:maxgain=6.0:coupling=1," +
        alternativeSafetyLimiterFilterBody,
)

private val alternativeDrcPlusMultibandCore = multibandGraph(
    lowComp = "threshold=-26dB:ratio=6.0:attack=6:release=160:knee=3.5:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-28dB:ratio=3.4:attack=10:release=200:knee=3.5:detection=rms:link=maximum:makeup=1.55",
    highComp = "threshold=-24dB:ratio=4.5:attack=4:release=130:knee=3.5:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.86 1 0.90",
    postChain = "dynaudnorm=framelen=220:gausssize=7:peak=0.88:maxgain=8.0:coupling=1," +
        alternativeSafetyLimiterFilterBody,
)

private val alternativeLateNightCore = multibandGraph(
    lowComp = "threshold=-28dB:ratio=7.5:attack=5:release=150:knee=3:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-30dB:ratio=3.8:attack=9:release=190:knee=3.5:detection=rms:link=maximum:makeup=1.65",
    highComp = "threshold=-25dB:ratio=5.5:attack=4:release=120:knee=3:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.76 1 0.85",
    postChain = "dynaudnorm=framelen=200:gausssize=7:peak=0.87:maxgain=9.0:coupling=1," +
        alternativeSafetyLimiterFilterBody,
)

private val alternativeCinemaCore = multibandGraph(
    lowComp = "threshold=-21dB:ratio=3.8:attack=14:release=220:knee=4.5:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-24dB:ratio=2.2:attack=14:release=240:knee=4.5:detection=rms:link=maximum:makeup=1.22",
    highComp = "threshold=-20dB:ratio=3.0:attack=6:release=160:knee=4.5:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.96 1 0.96",
    postChain = "dynaudnorm=framelen=360:gausssize=7:peak=0.89:maxgain=4.0:coupling=1," +
        alternativeSafetyLimiterFilterBody,
)

private val alternativeDialogueMultibandCore =
    "equalizer=f=240:t=q:w=1.0:g=-1.8," + multibandGraph(
        lowComp = "threshold=-24dB:ratio=4.8:attack=9:release=180:knee=4:detection=rms:link=maximum:makeup=1",
        midComp = "threshold=-27dB:ratio=2.7:attack=11:release=220:knee=4:detection=rms:link=maximum:makeup=1.40",
        highComp = "threshold=-22dB:ratio=3.8:attack=5:release=140:knee=4:detection=rms:link=maximum:makeup=1",
        bandWeights = "0.85 1 0.92",
        postChain = "dynaudnorm=framelen=280:gausssize=7:peak=0.88:maxgain=4.5:coupling=1," +
            alternativeSafetyLimiterFilterBody,
    )

private val alternativeAnimeMultibandCore = multibandGraph(
    lowComp = "threshold=-24dB:ratio=5.5:attack=8:release=180:knee=4:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-28dB:ratio=2.8:attack=10:release=220:knee=4:detection=rms:link=maximum:makeup=1.45",
    highComp = "threshold=-22dB:ratio=4.5:attack=4:release=140:knee=4:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.84 1 0.88",
    postChain = "dynaudnorm=framelen=300:gausssize=7:peak=0.88:maxgain=3.5:coupling=1," +
        "alimiter=limit=0.89:attack=5:release=60:level=false",
)

private val alternativeAnimePlusMultibandCore =
    "highpass=f=70:p=2," + multibandGraph(
        lowComp = "threshold=-26dB:ratio=6.5:attack=6:release=160:knee=3.5:detection=rms:link=maximum:makeup=1",
        midComp = "threshold=-29dB:ratio=3.2:attack=9:release=200:knee=3.5:detection=rms:link=maximum:makeup=1.55",
        highComp = "threshold=-23dB:ratio=5.0:attack=4:release=130:knee=3.5:detection=rms:link=maximum:makeup=1",
        bandWeights = "0.78 1 0.84",
        postChain = "dynaudnorm=framelen=260:gausssize=7:peak=0.88:maxgain=5.0:coupling=1," +
            "alimiter=limit=0.89:attack=5:release=60:level=false",
    )

private data class SeparatorProfile(
    val stereoMlev: String,
    val stereoSlev: String,
    val lr: String,
    val sur: String,
    val lfe: String,
)

private val dialogueSeparatorProfile = SeparatorProfile("1.12", "0.76", "0.76", "0.65", "0.75")
private val animeSeparatorProfile = SeparatorProfile("1.18", "0.64", "0.66", "0.52", "0.70")
private val animePlusSeparatorProfile = SeparatorProfile("1.22", "0.54", "0.58", "0.44", "0.65")

private fun alternativeDialogueSeparatorPrefix(
    preInit: Boolean,
    downmixActive: Boolean,
    channels: Int,
    profile: SeparatorProfile,
): String? {
    if (preInit || downmixActive) return null
    val lr = profile.lr
    val sur = profile.sur
    val lfe = profile.lfe
    return when (channels) {
        STEREO_CHANNEL_COUNT -> "stereotools=mlev=${profile.stereoMlev}:slev=${profile.stereoSlev}"
        SURROUND_5_0_CHANNEL_COUNT ->
            "pan=5.0(side)|c0=$lr*c0|c1=$lr*c1|c2=1.0*c2|c3=$sur*c3|c4=$sur*c4"
        SURROUND_5_1_CHANNEL_COUNT ->
            "pan=5.1(side)|c0=$lr*c0|c1=$lr*c1|c2=1.0*c2|c3=$lfe*c3|c4=$sur*c4|c5=$sur*c5"
        SURROUND_7_1_CHANNEL_COUNT ->
            "pan=7.1|c0=$lr*c0|c1=$lr*c1|c2=1.0*c2|c3=$lfe*c3|" +
                "c4=$sur*c4|c5=$sur*c5|c6=$sur*c6|c7=$sur*c7"
        else -> null
    }
}

@Suppress("MagicNumber")
internal fun MPVActivity.alternativeVolumeBoostFilter(): String {
    val boostDb = audioFilters.volumeBoostDb
    val limiter = "alimiter=limit=0.89:attack=3:release=40:level=false"
    if (isNightModeOn()) {
        return "$volumeBoostFilterLabel:lavfi=[volume=${boostDb}dB,$limiter]"
    }
    val (threshold, ratio) = when {
        boostDb <= 4 -> "-19dB" to "1.4"
        boostDb <= 8 -> "-20dB" to "1.7"
        boostDb <= 12 -> "-21dB" to "2.1"
        boostDb <= 16 -> "-22dB" to "2.5"
        else -> "-24dB" to "2.9"
    }
    return "$volumeBoostFilterLabel:lavfi=[" +
        "acompressor=threshold=$threshold:ratio=$ratio:attack=8:" +
        "release=110:knee=4.0:link=maximum:detection=rms:makeup=1.02," +
        "volume=${boostDb}dB,$limiter]"
}

internal fun MPVActivity.buildAlternativeNightModeAudioStageFilter(preInit: Boolean): String {
    val aresample = buildDrcAresampleFilter(preInit)
    val formatOut = "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return when (audioFilters.nightModeLevel) {
        ALT_NIGHT_MODE_GENTLE_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeGentleLevelerBody,$formatOut]"
        ALT_NIGHT_MODE_LEVELER_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeLevelerFilterBody,$formatOut]"
        ALT_NIGHT_MODE_SOFT_DRC_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeSoftDrcCore,$formatOut]"
        ALT_NIGHT_MODE_DRC_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeDrcMultibandCore,$formatOut]"
        ALT_NIGHT_MODE_DRC_PLUS_LEVEL -> {
            val core = if (preInit || !currentAudioCodecName().isEac3CodecName()) {
                alternativeDrcPlusMultibandCore
            } else {
                alternativeSafetyLimiterFilterBody
            }
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$core,$formatOut]"
        }
        ALT_NIGHT_MODE_LATE_NIGHT_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeLateNightCore,$formatOut]"
        ALT_NIGHT_MODE_CINEMA_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeCinemaCore,$formatOut]"
        ALT_NIGHT_MODE_DIALOGUE_LEVEL -> buildAlternativeSeparatedMultibandStage(
            aresample = aresample,
            preInit = preInit,
            profile = dialogueSeparatorProfile,
            core = alternativeDialogueMultibandCore,
            formatOut = formatOut,
        )
        ALT_NIGHT_MODE_ANIME_LEVEL -> buildAlternativeSeparatedMultibandStage(
            aresample = aresample,
            preInit = preInit,
            profile = animeSeparatorProfile,
            core = alternativeAnimeMultibandCore,
            formatOut = formatOut,
        )
        ALT_NIGHT_MODE_ANIME_PLUS_LEVEL -> buildAlternativeSeparatedMultibandStage(
            aresample = aresample,
            preInit = preInit,
            profile = animePlusSeparatorProfile,
            core = alternativeAnimePlusMultibandCore,
            formatOut = formatOut,
        )
        else -> "$drcAudioStageFilterLabel:lavfi=[$aresample,$alternativeDrcMultibandCore,$formatOut]"
    }
}

private fun MPVActivity.buildAlternativeSeparatedMultibandStage(
    aresample: String,
    preInit: Boolean,
    profile: SeparatorProfile,
    core: String,
    formatOut: String,
): String {
    val channels = if (preInit) STEREO_CHANNEL_COUNT else currentAudioChannelCount()
    val downmixActive = isDownmixOn() && channels >= MIN_SURROUND_CHANNELS
    val separator = alternativeDialogueSeparatorPrefix(
        preInit = preInit,
        downmixActive = downmixActive,
        channels = channels,
        profile = profile,
    )
    val prefix = if (separator != null) "$aresample,$separator" else aresample
    return "$drcAudioStageFilterLabel:lavfi=[$prefix,$core,$formatOut]"
}

private data class DownmixWeights(
    val lr: String,
    val center: String,
    val sur51: String,
    val sur71: String,
)

private val alternativeDownmixWeights = arrayOf(
    DownmixWeights("1.0", "0.71", "0.71", "0.50"),
    DownmixWeights("1.0", "0.78", "0.58", "0.42"),
    DownmixWeights("1.0", "0.85", "0.45", "0.32"),
    DownmixWeights("0.92", "0.92", "0.38", "0.27"),
    DownmixWeights("0.84", "0.99", "0.32", "0.23"),
    DownmixWeights("0.75", "1.06", "0.25", "0.18"),
    DownmixWeights("0.66", "1.08", "0.20", "0.14"),
    DownmixWeights("0.58", "1.10", "0.16", "0.11"),
    DownmixWeights("0.46", "1.15", "0.10", "0.07"),
)

internal fun MPVActivity.alternativeSurroundDialogueDownmixFilter(preInit: Boolean = false): String? {
    val channels = if (preInit) 0 else currentAudioChannelCount()
    if (channels < MIN_SURROUND_CHANNELS) return null
    val level = audioFilters.downmixLevel
    if (level <= 0) return null
    val filterBody = if (level == alternativeDownmixPresetLabelIds.lastIndex) {
        maxCenterDownmixAresampleFilter()
    } else {
        val weights = alternativeDownmixWeights.getOrNull(level - 1) ?: return null
        val sur = if (channels >= SURROUND_7_1_CHANNEL_COUNT) weights.sur71 else weights.sur51
        "pan=stereo|" +
            "FL<${weights.lr}*FL+${weights.center}*FC+$sur*BL+$sur*SL|" +
            "FR<${weights.lr}*FR+${weights.center}*FC+$sur*BR+$sur*SR"
    }
    return "$downmixFilterLabel:lavfi=[$filterBody]"
}
