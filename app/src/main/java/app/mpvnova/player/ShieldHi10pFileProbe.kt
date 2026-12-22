package app.mpvnova.player

import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.preference.PreferenceManager
import app.mpvnova.player.network.NetworkStreamProxy
import org.json.JSONArray
import org.json.JSONException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale

internal fun MPVActivity.prepareDecoderForFileLoad(filepath: String) {
    val canHi10p = canPreloadHi10pFallback()
    val canInterlaced = canPreloadInterlacedFallback()
    if (!canHi10p && !canInterlaced) {
        restoreDecoderAfterAutomaticHi10pFallback()
        return
    }

    val match = preloadSoftwareFallbackMatch(filepath, checkHi10p = canHi10p, checkInterlaced = canInterlaced)
    if (match == null) {
        restoreDecoderAfterAutomaticHi10pFallback()
        return
    }

    if (match.isInterlaced) {
        Log.v(
            MPV_ACTIVITY_TAG,
            "shield fallback: preloading G-Next SW for ${match.source} interlaced video",
        )
        player.applyInterlacedFallback()
    } else {
        Log.v(MPV_ACTIVITY_TAG, "shield fallback: preloading software decode for ${match.source} H.264 Hi10P")
        player.applyHi10pFallback(decoderFallback.hi10pFallbackTuning)
    }
    decoderFallback.automaticHi10pFallbackPath = filepath
    updateDecoderButton()
}

private data class PreloadSoftwareFallbackMatch(
    val source: String,
    val isInterlaced: Boolean,
)

// Zero-I/O preload match from release-name hints ("Hi10"/"Hi10P" or "1080i"/"576i"/"480i").
// Authoritative local-file and proxied-stream header probing runs off the UI thread in
// handleMpvOnPreloadedHook() after demuxing confirms an H.264 track and before decoder init.
private fun MPVActivity.preloadSoftwareFallbackMatch(
    filepath: String,
    checkHi10p: Boolean,
    checkInterlaced: Boolean,
): PreloadSoftwareFallbackMatch? {
    val nameHints = listOfNotNull(filepath, pendingFileName, pendingItemTitle)
    return when {
        checkInterlaced && nameHints.any { it.indicatesInterlacedVideoByName() } ->
            PreloadSoftwareFallbackMatch(source = "name", isInterlaced = true)
        checkHi10p && nameHints.any { it.indicatesH264TenBitByName() } ->
            PreloadSoftwareFallbackMatch(source = "name", isInterlaced = false)
        else -> null
    }
}

internal fun MPVActivity.probeH264CharacteristicsOnPreload() {
    val canHi10p = canPreloadHi10pFallback()
    val canInterlaced = canPreloadInterlacedFallback()
    if (!canHi10p && !canInterlaced) return
    if (player.decoderState.interlacedSoftwareFallbackActive || player.isHi10pFallbackModeActive()) return
    val path = playbackSession.lastStartedMpvPath ?: currentMpvPath() ?: return
    if (!isDemuxedVideoH264()) return

    val localFile = path.toCanonicalLocalFile()?.takeIf { it.isFile && it.canRead() }
    if (localFile != null) {
        val info = probeLocalH264Characteristics(localFile)
        applyPreloadedH264Characteristics(path, "local", info, canHi10p, canInterlaced)
        return
    }
    if (probeProxiedH264Characteristics(path, canHi10p, canInterlaced)) return
    if (canInterlaced) {
        scheduleHttpH264InterlacedProbeIfNeeded(path, requireH264Codec = false)
    }
}

private fun probeLocalH264Characteristics(localFile: File): H264SpsCharacteristics {
    val prefix = readLocalPrefixBytes(localFile)
    val info = prefix?.let(::probeContainerBytesForH264Characteristics) ?: H264SpsCharacteristics()
    return if (info.isInterlaced || info.isTenBit) info else localFile.probeH264Characteristics()
}

private fun MPVActivity.probeProxiedH264Characteristics(
    path: String,
    canHi10p: Boolean,
    canInterlaced: Boolean,
): Boolean {
    if (!NetworkStreamProxy.isProxyUrl(path)) return false
    val prefix = NetworkStreamProxy.cachedHeaderPrefixForUrl(path) ?: return false
    val info = probeContainerBytesForH264Characteristics(prefix)
    val authoritative = info.isInterlaced || info.isTenBit ||
        prefix.size >= NetworkStreamProxy.HEADER_PREFIX_LIMIT_BYTES
    if (!authoritative) return false
    decoderFallback.lastProbedHttpInterlacedPath = path
    applyPreloadedH264Characteristics(path, "proxy", info, canHi10p, canInterlaced)
    return true
}

private fun MPVActivity.applyPreloadedH264Characteristics(
    path: String,
    source: String,
    info: H264SpsCharacteristics,
    canHi10p: Boolean,
    canInterlaced: Boolean,
) {
    when {
        canInterlaced && info.isInterlaced -> {
            Log.v(MPV_ACTIVITY_TAG, "shield fallback: preloading G-Next SW for $source interlaced H.264")
            player.decoderState.videoInterlaced = true
            player.applyInterlacedFallback()
            decoderFallback.automaticHi10pFallbackPath = path
            updateDecoderButton()
        }
        canHi10p && info.isTenBit -> {
            Log.v(MPV_ACTIVITY_TAG, "shield fallback: preloading software decode for $source H.264 Hi10P")
            player.applyHi10pFallback(decoderFallback.hi10pFallbackTuning)
            decoderFallback.automaticHi10pFallbackPath = path
            updateDecoderButton()
        }
    }
}

private fun isDemuxedVideoH264(): Boolean {
    val directCodec = (mpvGetPropertyString("current-tracks/video/codec")
        ?: mpvGetPropertyString("video-codec"))
        .orEmpty()
        .trim()
        .lowercase(Locale.US)
    if (directCodec.isNotEmpty()) return directCodec == "h264"
    val rawTrackList = mpvGetPropertyString("track-list") ?: return false
    val tracks = try {
        JSONArray(rawTrackList)
    } catch (_: JSONException) {
        return false
    }
    for (index in 0 until tracks.length()) {
        val entry = tracks.optJSONObject(index)
        if (entry?.opt("type") == "video") {
            val codec = (entry.opt("codec") as? String).orEmpty().trim().lowercase(Locale.US)
            if (codec == "h264") return true
        }
    }
    return false
}

private fun readLocalPrefixBytes(file: File): ByteArray? = try {
    FileInputStream(file).use { input ->
        val target = file.length().coerceIn(0L, LOCAL_HEADER_PROBE_BYTES.toLong()).toInt()
        if (target <= 0) return null
        val buffer = ByteArray(target)
        var offset = 0
        while (offset < target) {
            val read = input.read(buffer, offset, target - offset)
            if (read <= 0) break
            offset += read
        }
        if (offset == target) buffer else buffer.copyOf(offset)
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun String.indicatesInterlacedVideoByName(): Boolean =
    INTERLACED_RESOLUTION_REGEX.containsMatchIn(this)

private fun MPVActivity.canPreloadInterlacedFallback(): Boolean =
    decoderFallback.autoDecoderFallback &&
        decoderFallback.sessionDecoderMode == null &&
        decoderFallback.interlacedSoftwareFallbackEnabled

// "Hi10"/"Hi10P" is the anime-release shorthand for H.264 High-10 specifically. Generic
// "10-bit" markers are ambiguous (HEVC Main10 too, which Shield decodes in hardware), so
// only treat those as H.264 Hi10P when the name also calls out H.264/AVC and not HEVC.
internal fun String.indicatesH264TenBitByName(): Boolean {
    val name = lowercase(Locale.US)
    val tenBit = name.contains("10bit") || name.contains("10-bit") || name.contains("10 bit")
    val isH264 = name.contains("x264") || name.contains("h264") ||
        name.contains("h.264") || name.contains("avc")
    val isHevc = name.contains("x265") || name.contains("h265") ||
        name.contains("h.265") || name.contains("hevc")
    // "Hi10"/"Hi10P" is the anime shorthand for H.264 High-10 specifically; a generic
    // "10-bit" marker only counts when the name also names H.264/AVC and not HEVC.
    return name.contains("hi10") || (tenBit && isH264 && !isHevc)
}

private fun MPVActivity.canPreloadHi10pFallback(): Boolean =
    decoderFallback.autoDecoderFallback &&
        decoderFallback.sessionDecoderMode == null &&
        isHi10pFallbackDeviceEnabled()

internal fun MPVActivity.isHi10pFallbackDeviceEnabled(): Boolean =
    decoderFallback.hi10pFallbackEnabled

internal fun MPVActivity.restoreDecoderAfterAutomaticHi10pFallback() {
    if (decoderFallback.automaticHi10pFallbackPath == null)
        return
    decoderFallback.automaticHi10pFallbackPath = null
    player.decoderState.interlacedSoftwareFallbackActive = false

    val mode = decoderFallback.sessionDecoderMode ?: if (!decoderFallback.autoDecoderFallback) {
        normalizedPreferredDecoderMode(decoderFallback.preferredDecoderMode)
    } else {
        null
    }
    when {
        mode == null -> player.applyDefaultDecoderForFileLoad()
        mode == MPVView.DECODER_MODE_MPV_CONF -> player.applyMpvConfDecoderOptions()
        else -> player.applyDecoderMode(mode)
    }
    updateDecoderButton()
}

internal fun MPVView.applyDefaultDecoderForFileLoad() {
    decoderState.implicitHi10pDefaultSoftwareActive = false
    decoderState.interlacedSoftwareFallbackActive = false
    val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    val startupDecoderMode = startupPreferredDecoderMode(sharedPreferences)
    if (startupDecoderMode != null) {
        applyDecoderMode(startupDecoderMode)
        return
    }

    applyNativeDecoderFallbackPolicy(null)
    val vo = startupVo(sharedPreferences, startupDecoderMode)
    vo?.let { applyStandardDecoderTuning(sharedPreferences, it) }
    val hwdec = startupHwdec(sharedPreferences, startupDecoderMode)
    if (hwdec != null)
        setRuntimeOption("hwdec", hwdec)
}

private fun File.probeH264Characteristics(): H264SpsCharacteristics {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(absolutePath)
        (0 until extractor.trackCount)
            .asSequence()
            .map(extractor::getTrackFormat)
            .filter { it.getString(MediaFormat.KEY_MIME) == H264_MIME }
            .mapNotNull { it.csd0Bytes()?.let(::h264CsdCharacteristics) }
            .fold(H264SpsCharacteristics()) { acc, info ->
                H264SpsCharacteristics(
                    isTenBit = acc.isTenBit || info.isTenBit,
                    isInterlaced = acc.isInterlaced || info.isInterlaced,
                )
            }
    } catch (e: IOException) {
        Log.v(MPV_ACTIVITY_TAG, "shield fallback: could not inspect local video headers", e)
        H264SpsCharacteristics()
    } catch (e: IllegalArgumentException) {
        Log.v(MPV_ACTIVITY_TAG, "shield fallback: could not inspect local video headers", e)
        H264SpsCharacteristics()
    } catch (e: IllegalStateException) {
        Log.v(MPV_ACTIVITY_TAG, "shield fallback: could not inspect local video headers", e)
        H264SpsCharacteristics()
    } catch (e: SecurityException) {
        Log.v(MPV_ACTIVITY_TAG, "shield fallback: could not inspect local video headers", e)
        H264SpsCharacteristics()
    } finally {
        extractor.release()
    }
}

private fun MediaFormat.csd0Bytes(): ByteArray? =
    if (containsKey(CSD_0_KEY)) {
        runCatching { getByteBuffer(CSD_0_KEY) }
            .getOrNull()
            ?.toByteArrayFromStart()
    } else {
        null
    }

private fun ByteBuffer.toByteArrayFromStart(): ByteArray {
    val duplicate = duplicate()
    duplicate.position(0)
    val bytes = ByteArray(duplicate.remaining())
    duplicate.get(bytes)
    return bytes
}

private const val H264_MIME = "video/avc"
private const val CSD_0_KEY = "csd-0"
private const val LOCAL_HEADER_PROBE_BYTES = 262_144
private val INTERLACED_RESOLUTION_REGEX = Regex("(?i)(?:^|[^a-z0-9])(1080i|576i|480i)(?:[^a-z0-9]|$)")
