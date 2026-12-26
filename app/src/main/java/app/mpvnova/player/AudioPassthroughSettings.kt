package app.mpvnova.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager

internal const val PREF_AUDIO_PASSTHROUGH_MODE = "audio_passthrough_mode"
internal const val PREF_AUDIO_PASSTHROUGH_CODECS = "audio_passthrough_codecs"
internal const val AUDIO_PASSTHROUGH_OFF = "off"
internal const val AUDIO_PASSTHROUGH_AUTO = "auto"
internal const val AUDIO_PASSTHROUGH_MANUAL = "manual"
internal const val AUDIO_PASSTHROUGH_NORMAL_SPEED = 1.0
internal const val AUDIO_PASSTHROUGH_VIDEO_SYNC = "audio"

internal val AUDIO_PASSTHROUGH_CODEC_ORDER = listOf("ac3", "eac3", "truehd", "dts", "dts-hd")
internal val AUDIO_PASSTHROUGH_ALL_CODECS: Set<String> = AUDIO_PASSTHROUGH_CODEC_ORDER.toSet()

private const val AUDIO_PASSTHROUGH_TAG = "mpvNova"

private data class IecProbeConfig(val sampleRate: Int, val channelMask: Int)

private val IEC_PROBE_CONFIGS = mapOf(
    "ac3" to IecProbeConfig(48000, AudioFormat.CHANNEL_OUT_STEREO),
    "eac3" to IecProbeConfig(192000, AudioFormat.CHANNEL_OUT_STEREO),
    "truehd" to IecProbeConfig(192000, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND),
    "dts" to IecProbeConfig(48000, AudioFormat.CHANNEL_OUT_STEREO),
    "dts-hd" to IecProbeConfig(192000, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND),
)

@SuppressLint("InlinedApi")
private val CODEC_ANDROID_ENCODINGS = mapOf(
    "ac3" to intArrayOf(AudioFormat.ENCODING_AC3),
    "eac3" to intArrayOf(AudioFormat.ENCODING_E_AC3, AudioFormat.ENCODING_E_AC3_JOC),
    "truehd" to intArrayOf(AudioFormat.ENCODING_DOLBY_TRUEHD),
    "dts" to intArrayOf(AudioFormat.ENCODING_DTS),
    "dts-hd" to intArrayOf(AudioFormat.ENCODING_DTS_HD),
)

private val KNOWN_PASSTHROUGH_ENCODINGS: Set<Int> =
    CODEC_ANDROID_ENCODINGS.values.flatMapTo(linkedSetOf()) { it.asList() }

private val PASSTHROUGH_AUDIO_ATTRIBUTES: AudioAttributes by lazy {
    AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
}

internal fun audioPassthroughMode(preferences: SharedPreferences): String {
    val mode = preferences.getString(PREF_AUDIO_PASSTHROUGH_MODE, AUDIO_PASSTHROUGH_OFF)
    return if (mode == AUDIO_PASSTHROUGH_AUTO || mode == AUDIO_PASSTHROUGH_MANUAL)
        mode else AUDIO_PASSTHROUGH_OFF
}

internal fun audioPassthroughSelectedCodecs(preferences: SharedPreferences): Set<String> =
    preferences.getStringSet(PREF_AUDIO_PASSTHROUGH_CODECS, null)
        ?.filterTo(linkedSetOf()) { it in AUDIO_PASSTHROUGH_ALL_CODECS }
        ?: AUDIO_PASSTHROUGH_ALL_CODECS

internal fun Context.audioPassthroughConfigured(): Boolean {
    val preferences = PreferenceManager.getDefaultSharedPreferences(this)
    return audioPassthroughMode(preferences) != AUDIO_PASSTHROUGH_OFF
}

/** True once mpv has selected an ad_spdif wrapper for the current audio track. */
internal fun MPVView.isAudioPassthroughActive(): Boolean =
    isSpdifAudioFormat(observedAudioFormat)

internal fun MPVView.isAudioProcessingBypassed(): Boolean =
    audioPassthroughBypass?.active == true || isAudioPassthroughActive()

internal fun MPVView.currentAudioDecoderFormat(): String? =
    mpvGetPropertyString("audio-params/format")?.takeIf { it.isNotBlank() }.also {
        observedAudioFormat = it
    }

internal fun MPVActivity.isAudioPassthroughActive(): Boolean =
    player.isAudioPassthroughActive()

internal fun MPVActivity.currentAudioDecoderFormat(): String? =
    player.currentAudioDecoderFormat()

internal fun MPVActivity.isAudioProcessingBypassed(): Boolean =
    audioPassthroughBypass.active || isAudioPassthroughActive()

/** True when mpv currently has audio-spdif configured (app setting or mpv.conf). */
internal fun MPVActivity.audioPassthroughMayBeActive(): Boolean =
    hasConfiguredAudioSpdifOption(player.activeAudioSpdif)

internal fun MPVActivity.audioPassthroughNeedsRuntimeReconcile(): Boolean =
    audioPassthroughBypass.active || audioPassthroughMayBeActive() || isAudioPassthroughActive()

@SuppressLint("InlinedApi")
private val HDMI_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_HDMI,
    AudioDeviceInfo.TYPE_HDMI_ARC,
    AudioDeviceInfo.TYPE_HDMI_EARC,
)

@SuppressLint("InlinedApi")
private val NON_HDMI_PERSONAL_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
)

private fun AudioManager.eligibleHdmiOutputs(): List<AudioDeviceInfo> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val routed = runCatching { getAudioDevicesForAttributes(PASSTHROUGH_AUDIO_ATTRIBUTES) }
            .getOrDefault(emptyList())
        if (routed.isNotEmpty()) {
            val routedHdmi = routed.filter { it.type in HDMI_OUTPUT_TYPES }
            val hasBlocked = routed.any { it.type !in HDMI_OUTPUT_TYPES }
            return if (routedHdmi.isNotEmpty() && !hasBlocked) routedHdmi else emptyList()
        }
    }
    val outputs = getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val hdmiOutputs = outputs.filter { it.type in HDMI_OUTPUT_TYPES }
    val hasBlocked = outputs.any { it.type in NON_HDMI_PERSONAL_OUTPUT_TYPES }
    return if (hdmiOutputs.isNotEmpty() && !hasBlocked) hdmiOutputs else emptyList()
}

private fun AudioManager.advertisedHdmiEncodings(hdmiOutputs: List<AudioDeviceInfo>): Set<Int> {
    val encodings = linkedSetOf<Int>()
    hdmiOutputs.forEach { device ->
        device.encodings.forEach { encodings += it }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { getDirectProfilesForAttributes(PASSTHROUGH_AUDIO_ATTRIBUTES) }
            .getOrDefault(emptyList())
            .forEach { profile -> encodings += profile.format }
    }
    return encodings
}

/**
 * Whether Android's active audio outputs can plausibly carry HDMI bitstream audio.
 * Bluetooth, headset, and speaker outputs must never receive a passthrough request.
 */
internal fun Context.hasHdmiPassthroughRoute(): Boolean {
    val audioManager = getSystemService(AudioManager::class.java) ?: return false
    return audioManager.eligibleHdmiOutputs().isNotEmpty()
}

@Suppress("DEPRECATION")
private fun supportsIecPassthrough(config: IecProbeConfig): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val format = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_IEC61937)
        .setSampleRate(config.sampleRate)
        .setChannelMask(config.channelMask)
        .build()
    return runCatching { AudioTrack.isDirectPlaybackSupported(format, PASSTHROUGH_AUDIO_ATTRIBUTES) }
        .getOrDefault(false)
}

@Suppress("DEPRECATION")
private fun supportsDirectCodecPlayback(encoding: Int): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val masks = intArrayOf(AudioFormat.CHANNEL_OUT_5POINT1, AudioFormat.CHANNEL_OUT_STEREO)
    return masks.any { mask ->
        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(48000)
            .setChannelMask(mask)
            .build()
        runCatching { AudioTrack.isDirectPlaybackSupported(format, PASSTHROUGH_AUDIO_ATTRIBUTES) }
            .getOrDefault(false)
    }
}

internal fun isAutoPassthroughCodecSupported(
    codec: String,
    iecCarrierSupported: Boolean,
    advertisedHdmiEncodings: Set<Int>,
    directCodecProbe: (Int) -> Boolean,
): Boolean {
    if (!iecCarrierSupported) return false
    val codecEncodings = CODEC_ANDROID_ENCODINGS[codec] ?: return false
    val hasEdidCodecList = advertisedHdmiEncodings.any { it in KNOWN_PASSTHROUGH_ENCODINGS }
    if (hasEdidCodecList) {
        return codecEncodings.any { it in advertisedHdmiEncodings }
    }
    return codecEncodings.any(directCodecProbe)
}

internal fun resolveAudioPassthroughCodecs(
    mode: String,
    selectedCodecs: Set<String>,
    hasHdmiRoute: Boolean,
    probeAutoCodec: (String) -> Boolean,
): List<String> {
    if (mode != AUDIO_PASSTHROUGH_AUTO && mode != AUDIO_PASSTHROUGH_MANUAL) return emptyList()
    if (!hasHdmiRoute) return emptyList()
    return AUDIO_PASSTHROUGH_CODEC_ORDER.filter { codec ->
        if (mode == AUDIO_PASSTHROUGH_AUTO) probeAutoCodec(codec) else codec in selectedCodecs
    }
}

/**
 * Resolves the codec list handed to mpv's audio-spdif option. Empty means PCM.
 * Auto is gated on both IEC61937 carrier support and per-codec HDMI sink support;
 * Manual is the explicit per-codec override for devices whose Android audio policy
 * under-reports formats.
 */
internal fun Context.audioPassthroughMpvCodecs(
    preferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(this),
): List<String> {
    val mode = audioPassthroughMode(preferences)
    if (mode == AUDIO_PASSTHROUGH_OFF) return emptyList()
    val audioManager = getSystemService(AudioManager::class.java)
    val hdmiOutputs = audioManager?.eligibleHdmiOutputs().orEmpty()
    val hasHdmiRoute = hdmiOutputs.isNotEmpty()
    if (!hasHdmiRoute) {
        Log.i(AUDIO_PASSTHROUGH_TAG, "Audio passthrough: inactive (no eligible HDMI route)")
        return emptyList()
    }

    val advertisedEncodings = if (mode == AUDIO_PASSTHROUGH_AUTO && audioManager != null) {
        audioManager.advertisedHdmiEncodings(hdmiOutputs).also { encodings ->
            Log.i(AUDIO_PASSTHROUGH_TAG, "Audio passthrough HDMI encodings: $encodings")
        }
    } else {
        emptySet()
    }
    val selected = audioPassthroughSelectedCodecs(preferences)
    val iecProbeCache = HashMap<IecProbeConfig, Boolean>(IEC_PROBE_CONFIGS.size)
    val codecs = resolveAudioPassthroughCodecs(mode, selected, hasHdmiRoute) { codec ->
        val config = IEC_PROBE_CONFIGS.getValue(codec)
        val iecSupported = iecProbeCache.getOrPut(config) { supportsIecPassthrough(config) }
        isAutoPassthroughCodecSupported(
            codec = codec,
            iecCarrierSupported = iecSupported,
            advertisedHdmiEncodings = advertisedEncodings,
            directCodecProbe = ::supportsDirectCodecPlayback,
        ).also { supported ->
            Log.i(
                AUDIO_PASSTHROUGH_TAG,
                "Audio passthrough probe: $codec iec=$iecSupported (${config.sampleRate} Hz mask 0x${
                    Integer.toHexString(config.channelMask)
                }) -> $supported",
            )
        }
    }
    Log.i(AUDIO_PASSTHROUGH_TAG, "Audio passthrough: mode=$mode codecs=${codecs.joinToString(",")}")
    return codecs
}
