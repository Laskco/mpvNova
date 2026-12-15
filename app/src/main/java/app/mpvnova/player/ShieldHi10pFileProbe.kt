package app.mpvnova.player

import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.preference.PreferenceManager
import java.io.File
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
            "shield fallback: preloading G-Next SW + deinterlace for ${match.source} interlaced video",
        )
        decoderFallback.automaticDeinterlaceApplied =
            player.applyInterlacedFallback(decoderFallback.hi10pFallbackTuning)
    } else {
        Log.v(MPV_ACTIVITY_TAG, "shield fallback: preloading software decode for ${match.source} H.264 Hi10P")
        player.applyHi10pFallback(decoderFallback.hi10pFallbackTuning)
        if (decoderFallback.automaticDeinterlaceApplied) {
            player.clearAutoDeinterlaceIfUnconfigured()
            decoderFallback.automaticDeinterlaceApplied = false
        }
    }
    decoderFallback.automaticHi10pFallbackPath = filepath
    updateDecoderButton()
}

private data class PreloadSoftwareFallbackMatch(
    val source: String,
    val isInterlaced: Boolean,
)

// Returns a short source label when the file is H.264 Hi10P or interlaced H.264, else null.
// Local files are sniffed authoritatively from their H.264 SPS headers in a single pass.
// Streams can't be header-read without a second (often single-use) network open, so they
// fall back to release-name hints ("Hi10"/"Hi10P" or "1080i"/"576i"/"480i") and runtime
// observation (video-frame-info/interlaced) catches any unnamed interlaced stream.
private fun MPVActivity.preloadSoftwareFallbackMatch(
    filepath: String,
    checkHi10p: Boolean,
    checkInterlaced: Boolean,
): PreloadSoftwareFallbackMatch? {
    val localFile = filepath.toCanonicalLocalFile()?.takeIf { it.isFile && it.canRead() }
    if (localFile != null) {
        val characteristics = localFile.probeH264Characteristics()
        return when {
            checkInterlaced && characteristics.isInterlaced ->
                PreloadSoftwareFallbackMatch(source = "local", isInterlaced = true)
            checkHi10p && characteristics.isTenBit ->
                PreloadSoftwareFallbackMatch(source = "local", isInterlaced = false)
            else -> null
        }
    }
    val nameHints = listOfNotNull(filepath, pendingFileName, pendingItemTitle)
    return when {
        checkInterlaced && nameHints.any { it.indicatesInterlacedVideoByName() } ->
            PreloadSoftwareFallbackMatch(source = "stream-name", isInterlaced = true)
        checkHi10p && nameHints.any { it.indicatesH264TenBitByName() } ->
            PreloadSoftwareFallbackMatch(source = "stream-name", isInterlaced = false)
        else -> null
    }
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
    if (decoderFallback.automaticHi10pFallbackPath == null && !decoderFallback.automaticDeinterlaceApplied)
        return
    val hadDecoderFallback = decoderFallback.automaticHi10pFallbackPath != null
    decoderFallback.automaticHi10pFallbackPath = null
    player.decoderState.interlacedSoftwareFallbackActive = false
    if (decoderFallback.automaticDeinterlaceApplied) {
        decoderFallback.automaticDeinterlaceApplied = false
        player.clearAutoDeinterlaceIfUnconfigured()
    }
    if (!hadDecoderFallback) return

    val mode = decoderFallback.sessionDecoderMode
        ?: decoderFallback.preferredDecoderMode.takeIf { !decoderFallback.autoDecoderFallback && it.isNotBlank() }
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
private val INTERLACED_RESOLUTION_REGEX = Regex("(?i)(?:^|[^a-z0-9])(1080i|576i|480i)(?:[^a-z0-9]|$)")
