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
    isSpdifAudioFormat(currentAudioDecoderFormat())

internal fun MPVView.currentAudioDecoderFormat(): String? =
    mpvGetPropertyString("audio-params/format")?.takeIf { it.isNotBlank() }

internal fun MPVActivity.isAudioPassthroughActive(): Boolean =
    player.isAudioPassthroughActive()

internal fun MPVActivity.currentAudioDecoderFormat(): String? =
    player.currentAudioDecoderFormat()

internal fun MPVActivity.isAudioProcessingBypassed(): Boolean =
    audioPassthroughBypass.active || isAudioPassthroughActive()

/** True when mpv currently has audio-spdif configured (app setting or mpv.conf). */
internal fun MPVActivity.audioPassthroughMayBeActive(): Boolean =
    hasConfiguredAudioSpdifOption(mpvGetPropertyString("options/audio-spdif"))

internal fun MPVActivity.audioPassthroughNeedsRuntimeReconcile(): Boolean =
    audioPassthroughBypass.active || audioPassthroughMayBeActive() || isAudioPassthroughActive()

internal fun MPVActivity.rejectAudioFilterWhilePassthrough(): Boolean {
    if (!isAudioProcessingBypassed()) return false
    showToast(
        getString(R.string.audio_passthrough_title),
        getString(R.string.audio_passthrough_filters_bypassed),
    )
    return true
}

/**
 * Temporarily disables filters and resampling while a bitstream is active or
 * pending, preserving the user's speed and video-sync/interpolation state.
 */
internal fun MPVActivity.enterAudioPassthroughBypass() {
    val entered = audioPassthroughBypass.enter(
        playbackSpeed = player.playbackSpeed ?: AUDIO_PASSTHROUGH_NORMAL_SPEED,
        playbackPitch = mpvGetPropertyDouble("pitch") ?: 1.0,
        videoSync = player.getOptionString("video-sync").ifBlank { AUDIO_PASSTHROUGH_VIDEO_SYNC },
        interpolation = player.getOptionString("interpolation").ifBlank { "no" },
    )
    if (player.playbackSpeed != AUDIO_PASSTHROUGH_NORMAL_SPEED) {
        mpvSetPropertyDouble("speed", AUDIO_PASSTHROUGH_NORMAL_SPEED)
    }
    if ((mpvGetPropertyDouble("pitch") ?: 1.0) != 1.0) {
        mpvSetPropertyDouble("pitch", 1.0)
    }
    if (player.getOptionString("video-sync") != AUDIO_PASSTHROUGH_VIDEO_SYNC) {
        setRuntimeOption("video-sync", AUDIO_PASSTHROUGH_VIDEO_SYNC)
    }
    if (player.getOptionString("interpolation") != "no") {
        setRuntimeOption("interpolation", "no")
    }
    if (entered) {
        recordPlaybackDiagnostic("audio-passthrough bypass=on")
    }
}

internal fun MPVActivity.restoreAudioPassthroughBypassIfNeeded() {
    val restore = audioPassthroughBypass.leave() ?: return
    mpvSetPropertyDouble("speed", restore.playbackSpeed)
    mpvSetPropertyDouble("pitch", restore.playbackPitch)
    setRuntimeOption("video-sync", restore.videoSync)
    setRuntimeOption("interpolation", restore.interpolation)
    recordPlaybackDiagnostic(
        "audio-passthrough bypass=off speed=${restore.playbackSpeed} " +
            "pitch=${restore.playbackPitch} video-sync=${restore.videoSync} " +
            "interpolation=${restore.interpolation}"
    )
}

/**
 * Whether Android's active audio outputs can plausibly carry HDMI bitstream audio.
 * Bluetooth and speaker outputs must never receive a passthrough request.
 */
@SuppressLint("InlinedApi")
internal fun Context.hasHdmiPassthroughRoute(): Boolean {
    val audioManager = getSystemService(AudioManager::class.java) ?: return false
    val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val hasHdmi = outputs.any {
        it.type == AudioDeviceInfo.TYPE_HDMI ||
            it.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
            it.type == AudioDeviceInfo.TYPE_HDMI_EARC
    }
    val hasBluetooth = outputs.any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
    }
    return hasHdmi && !hasBluetooth
}

@Suppress("DEPRECATION")
private fun supportsIecPassthrough(config: IecProbeConfig): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val format = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_IEC61937)
        .setSampleRate(config.sampleRate)
        .setChannelMask(config.channelMask)
        .build()
    val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
    return runCatching { AudioTrack.isDirectPlaybackSupported(format, attributes) }
        .getOrDefault(false)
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
 * Auto is capability-gated; Manual is the explicit per-codec override for devices
 * whose Android audio policy under-reports formats.
 */
internal fun Context.audioPassthroughMpvCodecs(
    preferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(this),
): List<String> {
    val mode = audioPassthroughMode(preferences)
    if (mode == AUDIO_PASSTHROUGH_OFF) return emptyList()
    val hasHdmiRoute = hasHdmiPassthroughRoute()
    if (!hasHdmiRoute) {
        Log.i(AUDIO_PASSTHROUGH_TAG, "Audio passthrough: inactive (no eligible HDMI route)")
        return emptyList()
    }

    val selected = audioPassthroughSelectedCodecs(preferences)
    val codecs = resolveAudioPassthroughCodecs(mode, selected, hasHdmiRoute) { codec ->
        val config = IEC_PROBE_CONFIGS.getValue(codec)
        supportsIecPassthrough(config).also { supported ->
            Log.i(
                AUDIO_PASSTHROUGH_TAG,
                "Audio passthrough probe: $codec ${config.sampleRate} Hz mask 0x${
                    Integer.toHexString(config.channelMask)
                } -> $supported",
            )
        }
    }
    Log.i(AUDIO_PASSTHROUGH_TAG, "Audio passthrough: mode=$mode codecs=${codecs.joinToString(",")}")
    return codecs
}
