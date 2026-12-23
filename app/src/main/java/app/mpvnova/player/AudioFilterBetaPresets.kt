@file:Suppress("MayBeConstant")

package app.mpvnova.player

// Research-backed Beta audio filter presets:
// - ANSI S3.5 single-peak subtractive-first Voice Boost (no stacked 2-4 kHz harshness)
// - Zero-latency 3-band Linkwitz-Riley multiband DRC (acrossover + linked acompressor + amix)
// - Channel-aware Dialogue & Anime separation (M/S on 2.0, Center-priority 5.1/7.1 preserving surround)
// - Standards-aligned Channel Downmix (LFE omitted, 5.1 vs 7.1 aware, normalized headroom via '<')
// - Safe -1.0 dBFS (0.89) limiter ceilings (Lund / ITU-R BS.1770 / EBU R128 ISP margin)

internal const val NIGHT_MODE_ANIME_LEVEL = 5

internal val betaNightModePresetLabelIds = intArrayOf(
    R.string.filter_value_off,
    R.string.night_mode_preset_leveler,
    R.string.night_mode_preset_drc,
    R.string.night_mode_preset_drc_plus,
    R.string.night_mode_preset_dialogue,
    R.string.night_mode_preset_anime,
)

internal val betaSafetyLimiterFilterBody =
    "alimiter=limit=0.89:attack=4:release=55:level=false"

internal val betaVoiceBoostPresets: List<String> = listOf(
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

internal val betaLevelerFilterBody =
    "dynaudnorm=framelen=400:gausssize=9:peak=0.89:maxgain=4.5:coupling=1," +
        "acompressor=threshold=-22dB:ratio=1.7:attack=18:release=300:knee=4.0:" +
        "link=maximum:detection=rms:makeup=1.06," +
        betaSafetyLimiterFilterBody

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

internal val betaDrcMultibandCore = multibandGraph(
    lowComp = "threshold=-24dB:ratio=4.5:attack=10:release=180:knee=4:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-26dB:ratio=2.6:attack=12:release=220:knee=4:detection=rms:link=maximum:makeup=1.30",
    highComp = "threshold=-22dB:ratio=3.5:attack=5:release=140:knee=4:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.92 1 0.95",
    postChain = "dynaudnorm=framelen=280:gausssize=7:peak=0.88:maxgain=6.0:coupling=1," +
        betaSafetyLimiterFilterBody,
)

internal val betaDrcPlusMultibandCore = multibandGraph(
    lowComp = "threshold=-26dB:ratio=6.0:attack=6:release=160:knee=3.5:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-28dB:ratio=3.4:attack=10:release=200:knee=3.5:detection=rms:link=maximum:makeup=1.55",
    highComp = "threshold=-24dB:ratio=4.5:attack=4:release=130:knee=3.5:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.86 1 0.90",
    postChain = "dynaudnorm=framelen=220:gausssize=7:peak=0.88:maxgain=8.0:coupling=1," +
        betaSafetyLimiterFilterBody,
)

internal val betaDialogueMultibandCore =
    "equalizer=f=240:t=q:w=1.0:g=-1.8," + multibandGraph(
        lowComp = "threshold=-24dB:ratio=4.8:attack=9:release=180:knee=4:detection=rms:link=maximum:makeup=1",
        midComp = "threshold=-27dB:ratio=2.7:attack=11:release=220:knee=4:detection=rms:link=maximum:makeup=1.40",
        highComp = "threshold=-22dB:ratio=3.8:attack=5:release=140:knee=4:detection=rms:link=maximum:makeup=1",
        bandWeights = "0.85 1 0.92",
        postChain = "dynaudnorm=framelen=280:gausssize=7:peak=0.88:maxgain=4.5:coupling=1," +
            betaSafetyLimiterFilterBody,
    )

internal val betaAnimeMultibandCore = multibandGraph(
    lowComp = "threshold=-24dB:ratio=5.5:attack=8:release=180:knee=4:detection=rms:link=maximum:makeup=1",
    midComp = "threshold=-28dB:ratio=2.8:attack=10:release=220:knee=4:detection=rms:link=maximum:makeup=1.45",
    highComp = "threshold=-22dB:ratio=4.5:attack=4:release=140:knee=4:detection=rms:link=maximum:makeup=1",
    bandWeights = "0.84 1 0.88",
    postChain = "dynaudnorm=framelen=300:gausssize=7:peak=0.88:maxgain=3.5:coupling=1," +
        "alimiter=limit=0.89:attack=5:release=60:level=false",
)

internal fun betaDialogueSeparatorPrefix(
    preInit: Boolean,
    downmixActive: Boolean,
    channels: Int,
    animeMode: Boolean,
): String? {
    if (preInit || downmixActive) return null
    val lr = if (animeMode) "0.66" else "0.76"
    val sur = if (animeMode) "0.52" else "0.65"
    val lfe = if (animeMode) "0.70" else "0.75"
    return when (channels) {
        STEREO_CHANNEL_COUNT -> if (animeMode) {
            "stereotools=mlev=1.18:slev=0.64"
        } else {
            "stereotools=mlev=1.12:slev=0.76"
        }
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

internal fun MPVActivity.betaVolumeBoostFilter(): String {
    val boostDb = audioFilters.volumeBoostDb
    val limiter = "alimiter=limit=0.89:attack=3:release=40:level=false"
    if (isNightModeOn()) {
        return "$volumeBoostFilterLabel:lavfi=[volume=${boostDb}dB,$limiter]"
    }
    val (threshold, ratio) = when {
        boostDb <= BOOST_LIMIT_LIGHT_DB -> "-19dB" to "1.5"
        boostDb <= BOOST_LIMIT_MODERATE_DB -> "-20dB" to "1.8"
        boostDb <= BOOST_LIMIT_STRONG_DB -> "-21dB" to "2.1"
        boostDb <= BOOST_LIMIT_HIGH_DB -> "-22dB" to "2.4"
        else -> "-23dB" to "2.7"
    }
    return "$volumeBoostFilterLabel:lavfi=[" +
        "acompressor=threshold=$threshold:ratio=$ratio:attack=8:" +
        "release=110:knee=4.0:link=maximum:detection=rms:makeup=1.02," +
        "volume=${boostDb}dB,$limiter]"
}

internal fun MPVActivity.buildBetaNightModeAudioStageFilter(preInit: Boolean): String {
    val aresample = buildDrcAresampleFilter(preInit)
    val formatOut = "aformat=sample_fmts=$AUDIO_FILTER_OUTPUT_SAMPLE_FORMAT"
    return when (audioFilters.nightModeLevel) {
        NIGHT_MODE_LEVELER_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$betaLevelerFilterBody,$formatOut]"
        NIGHT_MODE_DRC_LEVEL ->
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$betaDrcMultibandCore,$formatOut]"
        NIGHT_MODE_DRC_PLUS_LEVEL -> {
            val core = if (preInit || !currentAudioCodecName().isEac3CodecName()) {
                betaDrcPlusMultibandCore
            } else {
                betaSafetyLimiterFilterBody
            }
            "$drcAudioStageFilterLabel:lavfi=[$aresample,$core,$formatOut]"
        }
        NIGHT_MODE_DRC_VOICE_LEVEL -> buildBetaSeparatedMultibandStage(
            aresample = aresample,
            preInit = preInit,
            animeMode = false,
            core = betaDialogueMultibandCore,
            formatOut = formatOut,
        )
        NIGHT_MODE_ANIME_LEVEL -> buildBetaSeparatedMultibandStage(
            aresample = aresample,
            preInit = preInit,
            animeMode = true,
            core = betaAnimeMultibandCore,
            formatOut = formatOut,
        )
        else -> "$drcAudioStageFilterLabel:lavfi=[$aresample,$betaDrcMultibandCore,$formatOut]"
    }
}

private fun MPVActivity.buildBetaSeparatedMultibandStage(
    aresample: String,
    preInit: Boolean,
    animeMode: Boolean,
    core: String,
    formatOut: String,
): String {
    val channels = if (preInit) STEREO_CHANNEL_COUNT else currentAudioChannelCount()
    val downmixActive = isDownmixOn() && channels >= MIN_SURROUND_CHANNELS
    val separator = betaDialogueSeparatorPrefix(
        preInit = preInit,
        downmixActive = downmixActive,
        channels = channels,
        animeMode = animeMode,
    )
    val prefix = if (separator != null) "$aresample,$separator" else aresample
    return "$drcAudioStageFilterLabel:lavfi=[$prefix,$core,$formatOut]"
}

internal fun MPVActivity.betaSurroundDialogueDownmixFilter(preInit: Boolean = false): String? {
    val channels = if (preInit) 0 else currentAudioChannelCount()
    if (channels < MIN_SURROUND_CHANNELS) return null
    val is71 = channels >= SURROUND_7_1_CHANNEL_COUNT
    val filterBody = when (audioFilters.downmixLevel) {
        DOWNMIX_BALANCED_LEVEL -> if (is71) {
            "pan=stereo|FL<1.0*c0+0.85*c2+0.32*c4+0.32*c6|FR<1.0*c1+0.85*c2+0.32*c5+0.32*c7"
        } else {
            "pan=stereo|FL<1.0*c0+0.85*c2+0.45*c4|FR<1.0*c1+0.85*c2+0.45*c5"
        }
        DOWNMIX_DIALOGUE_LEVEL -> if (is71) {
            "pan=stereo|FL<0.75*c0+1.06*c2+0.18*c4+0.18*c6|FR<0.75*c1+1.06*c2+0.18*c5+0.18*c7"
        } else {
            "pan=stereo|FL<0.75*c0+1.06*c2+0.25*c4|FR<0.75*c1+1.06*c2+0.25*c5"
        }
        DOWNMIX_STRONG_CENTER_LEVEL -> if (is71) {
            "pan=stereo|FL<0.58*c0+1.10*c2+0.11*c4+0.11*c6|FR<0.58*c1+1.10*c2+0.11*c5+0.11*c7"
        } else {
            "pan=stereo|FL<0.58*c0+1.10*c2+0.16*c4|FR<0.58*c1+1.10*c2+0.16*c5"
        }
        DOWNMIX_MAX_CENTER_LEVEL -> maxCenterDownmixAresampleFilter()
        else -> return null
    }
    return "$downmixFilterLabel:lavfi=[$filterBody]"
}
