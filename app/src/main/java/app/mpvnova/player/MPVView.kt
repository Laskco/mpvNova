package app.mpvnova.player

import android.content.Context
import android.os.Environment
import android.system.Os
import android.util.AttributeSet
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.MpvFormat.MPV_FORMAT_DOUBLE
import app.mpvnova.player.MpvFormat.MPV_FORMAT_FLAG
import app.mpvnova.player.MpvFormat.MPV_FORMAT_INT64
import app.mpvnova.player.MpvFormat.MPV_FORMAT_NONE
import app.mpvnova.player.MpvFormat.MPV_FORMAT_STRING
import kotlin.math.roundToInt
import kotlin.reflect.KProperty

private data class PreferredOption(val preferenceName: String, val mpvOption: String, val default: String = "")

internal const val MPV_VIEW_LOG_TAG = "mpv"
internal const val MPV_VIEW_HWDECS = "mediacodec,mediacodec-copy"
internal const val MPV_VIEW_HWDEC_MEDIACODEC = "mediacodec"
internal const val MPV_VIEW_HWDEC_MEDIACODEC_COPY = "mediacodec-copy"
internal const val MPV_VIEW_HWDEC_AUTO_SAFE = "auto-safe"
internal const val MPV_VIEW_HWDEC_NONE = "no"
internal const val MPV_VIEW_HWDEC_CODECS = "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1"
internal const val MPV_VIEW_VO_GPU = "gpu"
internal const val MPV_VIEW_VO_GPU_NEXT = "gpu-next"
internal const val MPV_VIEW_MIN_VALID_ASPECT = 0.001
internal const val MPV_VIEW_HALF_ROTATION_DEGREES = 180
internal const val MPV_VIEW_RIGHT_ANGLE_DEGREES = 90
internal const val MPV_VIEW_MODERN_DEMUXER_CACHE_MIB = 64
internal const val MPV_VIEW_LEGACY_DEMUXER_CACHE_MIB = 32
internal const val MPV_VIEW_BYTES_PER_MIB = 1024 * 1024
private const val PLAYBACK_SPEED_HALF = 0.5
private const val PLAYBACK_SPEED_THREE_QUARTERS = 0.75
private const val PLAYBACK_SPEED_NORMAL = 1.0
private const val PLAYBACK_SPEED_ONE_AND_QUARTER = 1.25
private const val PLAYBACK_SPEED_ONE_AND_HALF = 1.5
private const val PLAYBACK_SPEED_ONE_AND_THREE_QUARTERS = 1.75
private const val PLAYBACK_SPEED_DOUBLE = 2.0
internal val MPV_VIEW_PLAYBACK_SPEED_STEPS = doubleArrayOf(
    PLAYBACK_SPEED_HALF,
    PLAYBACK_SPEED_THREE_QUARTERS,
    PLAYBACK_SPEED_NORMAL,
    PLAYBACK_SPEED_ONE_AND_QUARTER,
    PLAYBACK_SPEED_ONE_AND_HALF,
    PLAYBACK_SPEED_ONE_AND_THREE_QUARTERS,
    PLAYBACK_SPEED_DOUBLE
)

internal class MPVView(context: Context, attrs: AttributeSet) : BaseMPVView(context, attrs) {
    internal val decoderState = MPVViewDecoderState()
    internal var audioPassthroughBypass: AudioPassthroughBypassState? = null
    internal var configuredAudioSpdif: String = ""
    internal var configuredAudioOutput: String = "audiotrack,opensles"
    @Volatile
    internal var activeAudioSpdif: String = ""
    @Volatile
    internal var observedAudioFormat: String? = null
    private val appliedManagedShaderPaths = linkedSetOf<String>()
    internal val heldMpvKeys = MpvHeldKeyTracker()
    internal val networkOptionSession = NetworkOptionSession()

    internal fun invalidateHi10pH264Cache() {
        decoderState.invalidateHi10pH264Cache()
    }

    override fun initOptions() {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val assRenderingMode = sharedPreferences.assRenderingMode()
        runCatching {
            Os.setenv("LIBASS_EXPERIMENTAL_EDGES", assRenderingMode, true)
        }.onFailure { error ->
            Log.w(MPV_VIEW_LOG_TAG, "Could not configure ASS rendering mode", error)
        }
        val startupDecoderMode = startupPreferredDecoderMode(sharedPreferences)

        mpvSetOptionString("profile", "fast")
        val vo = startupVo(sharedPreferences, startupDecoderMode)
        vo?.let(::setVo)
        val hwdec = startupHwdec(sharedPreferences, startupDecoderMode)
        applyDisplayRefreshRate()
        applyPreferredOptions(sharedPreferences)
        applyVideoPreferenceOptions(sharedPreferences)
        applyCorePlaybackOptions(hwdec)
        applyScreenshotOptions()
    }

    private fun applyDisplayRefreshRate() {
        val disp = ContextCompat.getDisplayOrDefault(context)
        val refreshRate = disp.mode.refreshRate

        Log.v(MPV_VIEW_LOG_TAG, "Display ${disp.displayId} reports FPS of $refreshRate")
        mpvSetOptionString("display-fps-override", refreshRate.toString())
    }

    private fun applyPreferredOptions(sharedPreferences: android.content.SharedPreferences) {
        val opts = arrayOf(
                PreferredOption("default_audio_language", "alang", "eng"),
                PreferredOption("default_subtitle_language", "slang", "eng"),

                PreferredOption("video_scale", "scale"),
                PreferredOption("video_scale_param1", "scale-param1"),
                PreferredOption("video_scale_param2", "scale-param2"),

                PreferredOption("video_downscale", "dscale"),
                PreferredOption("video_downscale_param1", "dscale-param1"),
                PreferredOption("video_downscale_param2", "dscale-param2"),

                PreferredOption("video_tscale", "tscale"),
                PreferredOption("video_tscale_param1", "tscale-param1"),
                PreferredOption("video_tscale_param2", "tscale-param2")
        )

        for ((preferenceName, mpvOption, default) in opts) {
            val preference = sharedPreferences.getString(preferenceName, default)
            if (!preference.isNullOrBlank())
                mpvSetOptionString(mpvOption, preference)
        }
    }

    private fun applyVideoPreferenceOptions(sharedPreferences: android.content.SharedPreferences) {
        val debandMode = sharedPreferences.getString("video_debanding", "")
        mpvSetOptionString("deband", if (debandMode == "gpu") "yes" else "no")
        val startupFilters = mutableListOf<String>()
        if (debandMode == "gradfun") {
            // lower the default radius (16) to improve performance
            startupFilters += "@mpvnova-deband:gradfun=radius=12"
        }

        val hasExplicitDeinterlace = sharedPreferences.contains(PREF_VIDEO_DEINTERLACE)
        if (hasExplicitDeinterlace || context.mpvConfOption("deinterlace") == null) {
            when (sharedPreferences.videoDeinterlaceMode()) {
                VideoDeinterlaceMode.AUTO -> mpvSetOptionString("deinterlace", "auto")
                VideoDeinterlaceMode.BWDIF -> mpvSetOptionString("deinterlace", "yes")
                VideoDeinterlaceMode.YADIF_BOB -> {
                    mpvSetOptionString("deinterlace", "no")
                    startupFilters += MPVNOVA_DEINT_YADIF_BOB_FILTER
                }
                VideoDeinterlaceMode.YADIF -> {
                    mpvSetOptionString("deinterlace", "no")
                    startupFilters += MPVNOVA_DEINT_YADIF_FRAME_FILTER
                }
                VideoDeinterlaceMode.OFF -> mpvSetOptionString("deinterlace", "no")
            }
        }
        if (startupFilters.isNotEmpty()) {
            mpvSetOptionString("vf", startupFilters.joinToString(","))
        }

        mpvSetOptionString("video-sync", defaultVideoSync(sharedPreferences))
        mpvSetOptionString(
            "interpolation",
            if (sharedPreferences.getBoolean("video_interpolation", false)) "yes" else "no",
        )

        if (sharedPreferences.getBoolean("gpudebug", false))
            mpvSetOptionString("gpu-debug", "yes")

        if (sharedPreferences.getBoolean(PREF_DOVI_FEL_DECODING, false))
            mpvSetOptionString("vd-lavc-dovi-fel", "yes")

        if (sharedPreferences.getBoolean("video_fastdecode", false)) {
            mpvSetOptionString("vd-lavc-fast", "yes")
            mpvSetOptionString("vd-lavc-skiploopfilter", "nonkey")
        }
    }

    private fun applySeekPreferenceOptions(sharedPreferences: android.content.SharedPreferences) {
        // Only override mpv's hr-seek when the user opts into fast seeking; otherwise mpv.conf wins.
        if (sharedPreferences.getBoolean("fast_seek_enabled", false))
            mpvSetOptionString("hr-seek", "no")
    }

    private fun applyAudioPassthroughOptions(sharedPreferences: android.content.SharedPreferences) {
        val passthroughMode = audioPassthroughMode(sharedPreferences)
        if (passthroughMode == AUDIO_PASSTHROUGH_OFF) {
            activeAudioSpdif = configuredAudioSpdif
            return
        }
        // Auto/Manual explicitly own audio-spdif after mpv.conf loads; Off leaves mpv.conf alone.
        val passthroughCodecs = context.audioPassthroughMpvCodecs(sharedPreferences)
        val spdifValue = passthroughCodecs.joinToString(",")
        activeAudioSpdif = spdifValue
        mpvSetOptionString("audio-spdif", spdifValue)
        if (passthroughCodecs.isNotEmpty()) {
            // Passthrough only exists on AudioTrack; letting mpv fall back to
            // OpenSL ES would silently drop to PCM or leave playback stalled.
            mpvSetOptionString("ao", "audiotrack")
        }
    }

    private fun applyCorePlaybackOptions(hwdec: String?) {
        mpvSetOptionString("gpu-context", "android")
        mpvSetOptionString("opengl-es", "yes")
        if (hwdec != null)
            mpvSetOptionString("hwdec", hwdec)
        mpvSetOptionString("hwdec-codecs", MPV_VIEW_HWDEC_CODECS)
        mpvSetOptionString("ao", "audiotrack,opensles")
        mpvSetOptionString("audio-set-media-role", "yes")
        mpvSetOptionString("tls-verify", "yes")
        mpvSetOptionString("tls-ca-file", "${this.context.filesDir.path}/cacert.pem")
        mpvSetOptionString("input-default-bindings", "yes")
        // Never let libmpv draw its legacy seek/progress OSD. The app provides
        // its own timeline UI and routes supported seek inputs through it.
        mpvSetOptionString("osd-on-seek", "no")
        mpvSetOptionString("osd-bar", "no")
        // Match upstream mpv-android's demuxer cache bounds.
        val cacheBytes = defaultDemuxerCacheBytes()
        mpvSetOptionString("demuxer-max-bytes", cacheBytes.toString())
        mpvSetOptionString("demuxer-max-back-bytes", cacheBytes.toString())
        // Preroll active MKV subtitle cues on seek so long ASS signs and dialogue lines appear right away.
        mpvSetOptionString("demuxer-mkv-subtitle-preroll", "yes")
    }

    private fun applyScreenshotOptions() {
        val screenshotDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        mpvSetOptionString("screenshot-directory", screenshotDir.path)
    }

    override fun postInitOptions() {
        networkOptionSession.initialize(::getOptionString)
        applyNetworkSettings()
        decoderState.configuredHwdecCodecs = getOptionString("hwdec-codecs").ifBlank { MPV_VIEW_HWDEC_CODECS }
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        decoderState.configuredSoftwareFallback = getOptionString("hwdec-software-fallback").ifBlank { "3" }
        decoderState.configuredHrSeek = getOptionString("hr-seek").ifBlank { "default" }
        decoderState.configuredVideoAdjustments = VIDEO_FILTER_ADJUSTMENTS.associate { spec ->
            spec.property to (
                getOptionString(spec.property)
                    .toDoubleOrNull()
                    ?.roundToInt()
                    ?.coerceIn(VIDEO_ADJUSTMENT_MIN_INT, VIDEO_ADJUSTMENT_MAX_INT)
                    ?: VIDEO_ADJUSTMENT_DEFAULT_INT
                )
        }
        applySeekPreferenceOptions(preferences)
        applyHdrToneMappingStartupOptions(preferences)
        configuredAudioSpdif = getOptionString("audio-spdif").trim()
        configuredAudioOutput = getOptionString("ao").trim().ifBlank { "audiotrack,opensles" }
        applyAudioPassthroughOptions(preferences)
        val startupMode = startupPreferredDecoderMode(preferences)
        if (startupMode != null && startupMode != DECODER_MODE_MPV_CONF) {
            startupVo(preferences, startupMode)?.let(::setVo)
            startupHwdec(preferences, startupMode)?.let { mpvSetOptionString("hwdec", it) }
        } else {
            syncVoInUse(getOptionString("vo"))
        }
        applyNativeDecoderFallbackPolicy(startupMode)
        val autoFallbackEnabled = preferences.getBoolean("decoder_auto_fallback", true)
        applySoftwareFallbackCodecSettings(
            mpeg2Enabled = autoFallbackEnabled && preferences.mpeg2SoftwareFallbackEnabled(),
            mpeg4Enabled = autoFallbackEnabled && preferences.mpeg4SoftwareFallbackEnabled(),
        )
        mpvSetOptionString("save-position-on-quit", "no")
        reconcileManagedShaders()
    }

    internal fun reconcileManagedShaders() {
        val requestedPaths = UserShaderManager.enabledPaths(context)
        if (requestedPaths == appliedManagedShaderPaths.toList()) return

        appliedManagedShaderPaths.forEach { path ->
            mpvCommand(arrayOf("change-list", "glsl-shaders", "remove", path))
        }
        appliedManagedShaderPaths.clear()
        requestedPaths.forEach { path ->
            mpvCommand(arrayOf("change-list", "glsl-shaders", "append", path))
            appliedManagedShaderPaths += path
        }
    }

    override fun observeProperties() {
        data class Property(val name: String, val format: Int = MPV_FORMAT_NONE)
        val p = arrayOf(
            Property("time-pos/full", MPV_FORMAT_DOUBLE),
            Property("duration/full", MPV_FORMAT_DOUBLE),
            Property("demuxer-cache-time", MPV_FORMAT_DOUBLE),
            Property("pause", MPV_FORMAT_FLAG),
            Property("paused-for-cache", MPV_FORMAT_FLAG),
            Property("speed", MPV_FORMAT_STRING),
            Property("track-list"),
            // A chapter-list replacement can keep the same count.
            Property(CHAPTER_LIST_PROPERTY),
            Property(CHAPTER_LIST_COUNT_PROPERTY, MPV_FORMAT_INT64),
            Property(VIDEO_ZOOM_PROPERTY, MPV_FORMAT_DOUBLE),
            Property(AB_LOOP_A_PROPERTY, MPV_FORMAT_DOUBLE),
            Property(AB_LOOP_B_PROPERTY, MPV_FORMAT_DOUBLE),
            Property("sid", MPV_FORMAT_STRING),
            Property("secondary-sid", MPV_FORMAT_STRING),
            Property("aid", MPV_FORMAT_STRING),
            Property("vid", MPV_FORMAT_STRING),
            Property("sub-delay", MPV_FORMAT_DOUBLE),
            Property("secondary-sub-delay", MPV_FORMAT_DOUBLE),
            Property("audio-delay", MPV_FORMAT_DOUBLE),
            Property("sub-margin-y", MPV_FORMAT_INT64),
            Property("sub-font-size", MPV_FORMAT_DOUBLE),
            Property("sub-border-size", MPV_FORMAT_DOUBLE),
            Property("keep-open", MPV_FORMAT_STRING),
            Property("eof-reached", MPV_FORMAT_FLAG),
            Property("video-params/aspect", MPV_FORMAT_DOUBLE),
            Property("video-params/rotate", MPV_FORMAT_DOUBLE),
            Property("video-params/gamma", MPV_FORMAT_STRING),
            Property("video-frame-info/interlaced", MPV_FORMAT_FLAG),
            Property("video-dec-params/w", MPV_FORMAT_INT64),
            Property("video-dec-params/h", MPV_FORMAT_INT64),
            Property("playlist-pos", MPV_FORMAT_INT64),
            Property("playlist-count", MPV_FORMAT_INT64),
            Property("current-tracks/video/image", MPV_FORMAT_STRING),
            Property("media-title", MPV_FORMAT_STRING),
            Property("metadata"),
            Property("hwdec-current", MPV_FORMAT_STRING),
            Property("current-vo", MPV_FORMAT_STRING),
            Property("mute", MPV_FORMAT_FLAG),
            Property("current-tracks/audio/selected"),
            Property("audio-params/format", MPV_FORMAT_STRING)
        )

        for ((name, format) in p)
            mpvObserveProperty(name, format)
    }

    data class Track(val mpvId: Int, val name: String)
    data class TrackSnapshotEntry(
        val type: String,
        val id: Int,
        val title: String,
        val lang: String,
        val forced: Boolean,
        val codec: String,
        val external: Boolean,
        val externalFilename: String?,
        val selected: Boolean,
        val demuxChannelCount: Int = 0,
        val demuxChannels: String = "",
    )
    var tracks = mapOf<String, MutableList<Track>>(
            "audio" to arrayListOf(),
            "video" to arrayListOf(),
            "sub" to arrayListOf())
    @Volatile
    var trackSnapshot: List<TrackSnapshotEntry> = emptyList()

    data class PlaylistItem(val index: Int, val filename: String, val title: String?)

    data class Chapter(val index: Int, val title: String?, val time: Double)

    class TrackDelegate(private val name: String) {
        operator fun getValue(thisRef: Any?, property: KProperty<*>): Int {
            val v = mpvGetPropertyString(name)
            // we can get null here for "no" or other invalid value
            return v?.toIntOrNull() ?: -1
        }
        operator fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
            if (value == -1)
                mpvSetPropertyString(name, "no")
            else
                mpvSetPropertyInt(name, value)
        }
    }

    var vid: Int by TrackDelegate("vid")
    var sid: Int by TrackDelegate("sid")
    var secondarySid: Int by TrackDelegate("secondary-sid")
    var aid: Int by TrackDelegate("aid")

    companion object {
        const val DECODER_MODE_AUTO_SAFE = "auto_safe"
        const val DECODER_MODE_HW_PLUS = "hw_plus"
        const val DECODER_MODE_HW = "hw"
        const val DECODER_MODE_SW = "sw"
        const val DECODER_MODE_GNEXT = "g_next"
        const val DECODER_MODE_GNEXT_DIRECT = "g_next_direct"
        const val DECODER_MODE_SHIELD_H10P = "shield_h10p"
        const val DECODER_MODE_MPV_CONF = "mpv_conf"
        const val PREF_DOVI_FEL_DECODING = "dovi_fel_decoding"
    }
}
