package app.mpvnova.player.autosync

import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal data class AutoSyncRequest(
    val mediaPath: String,
    val externalSubtitlePath: String,
    val preferredLanguage: String?,
    val httpHeaders: Map<String, String>,
    val cacheDir: File,
)

internal object ExternalSubtitleAutoSync {
    fun run(
        request: AutoSyncRequest,
        cancelled: AtomicBoolean,
    ): AutoSyncResult {
        if (cancelled.get()) return AutoSyncResult.Failed(AutoSyncFailureReason.CANCELLED)
        val parsed = loadExternalSubtitle(request, cancelled)
            ?: return failureOrCancelled(cancelled, AutoSyncFailureReason.NO_EXTERNAL_CUES)
        if (parsed.dialogueCues.size < MIN_DIALOGUE_CUES) {
            return AutoSyncResult.Failed(AutoSyncFailureReason.NO_EXTERNAL_CUES)
        }
        val source = openContainerSource(request.mediaPath, request.httpHeaders, cancelled)
            ?: return failureOrCancelled(cancelled, AutoSyncFailureReason.UNSUPPORTED_SOURCE)
        return try {
            source.use { rangeSource -> alignAgainstContainer(rangeSource, parsed, request, cancelled) }
        } catch (_: IOException) {
            failureOrCancelled(cancelled, AutoSyncFailureReason.IO_ERROR)
        }
    }

    fun cleanupCacheDir(cacheDir: File) {
        val dir = File(cacheDir, AUTOSYNC_CACHE_SUBDIR)
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { file ->
            if (file.isFile) file.delete()
        }
    }

    private fun alignAgainstContainer(
        source: ByteRangeSource,
        parsed: ParsedSubtitleFile,
        request: AutoSyncRequest,
        cancelled: AtomicBoolean,
    ): AutoSyncResult {
        val tracks = readEmbeddedTracks(source)
        if (cancelled.get()) return AutoSyncResult.Failed(AutoSyncFailureReason.CANCELLED)
        if (tracks.isEmpty()) return AutoSyncResult.Failed(AutoSyncFailureReason.NO_EMBEDDED_REFERENCE)

        val candidates = rankReferenceTracks(tracks, request.preferredLanguage, parsed.dialogueCues.size)
            .take(MAX_REFERENCE_CANDIDATES)
        var matchedResult: AutoSyncResult? = null
        var index = 0
        while (index < candidates.size && matchedResult == null) {
            matchedResult = if (cancelled.get()) {
                AutoSyncResult.Failed(AutoSyncFailureReason.CANCELLED)
            } else {
                evaluateTrackAlignment(candidates[index], parsed, request.cacheDir)
            }
            index++
        }
        return matchedResult ?: AutoSyncResult.Failed(AutoSyncFailureReason.NO_RELIABLE_FIT)
    }

    private fun evaluateTrackAlignment(
        track: EmbeddedReferenceTrack,
        parsed: ParsedSubtitleFile,
        cacheDir: File,
    ): AutoSyncResult? = when (val outcome = SubtitleTimelineAligner.align(track.cues, parsed.dialogueCues)) {
        is AlignmentOutcome.ConstantOffset -> {
            val alreadySynced = abs(outcome.offsetMs) <= ALREADY_SYNCED_THRESHOLD_MS
            AutoSyncResult.ApplyDelay(
                offsetMs = if (alreadySynced) 0L else outcome.offsetMs,
                alreadySynced = alreadySynced,
            )
        }
        is AlignmentOutcome.LinearRetime -> {
            val file = writeRetimedFile(parsed, outcome.scale, outcome.offsetMs, cacheDir)
            if (file == null) {
                AutoSyncResult.Failed(AutoSyncFailureReason.IO_ERROR)
            } else {
                AutoSyncResult.LoadRetimedFile(
                    filePath = file.absolutePath,
                    scale = outcome.scale,
                    offsetMs = outcome.offsetMs,
                )
            }
        }
        is AlignmentOutcome.NoFit -> null
    }

    private fun readEmbeddedTracks(source: ByteRangeSource): List<EmbeddedReferenceTrack> {
        val magic = source.readRange(0L, MAGIC_PROBE_BYTES) ?: return emptyList()
        if (magic.size < MAGIC_MIN_BYTES) return emptyList()
        val isEbml = magic[0] == EBML_0 && magic[1] == EBML_1 && magic[2] == EBML_2 && magic[3] == EBML_3
        if (isEbml) return MatroskaCueIndexReader.readTracks(source)
        val isMp4 = magic.size >= MP4_FTYP_END &&
            magic[4] == 'f'.code.toByte() &&
            magic[5] == 't'.code.toByte() &&
            magic[6] == 'y'.code.toByte() &&
            magic[7] == 'p'.code.toByte()
        return if (isMp4) Mp4SubtitleIndexReader.readTracks(source) else emptyList()
    }

    private fun rankReferenceTracks(
        tracks: List<EmbeddedReferenceTrack>,
        preferredLanguage: String?,
        externalCueCount: Int,
    ): List<EmbeddedReferenceTrack> {
        val prefNorm = normalizeLang(preferredLanguage)
        return tracks.sortedByDescending { track ->
            var score = 0
            if (!track.forced) score += SCORE_NOT_FORCED
            if (!track.commentary) score += SCORE_NOT_COMMENTARY
            if (!looksLikeSignsOnly(track.name)) score += SCORE_NOT_SIGNS
            if (prefNorm.isNotEmpty() && normalizeLang(track.language) == prefNorm) {
                score += SCORE_LANG_MATCH
            }
            val cueRatio = if (externalCueCount > 0) {
                minOf(track.cues.size, externalCueCount).toDouble() /
                    maxOf(track.cues.size, externalCueCount).toDouble()
            } else {
                0.0
            }
            score + (cueRatio * SCORE_CUE_RATIO_WEIGHT).toInt() + minOf(track.cues.size, MAX_CUE_COUNT_BONUS)
        }
    }

    private fun looksLikeSignsOnly(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.contains("signs") || lower.contains("songs") || lower.contains("forced")
    }

    private fun normalizeLang(lang: String?): String {
        val clean = lang?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_').orEmpty()
        return LANG_ALIASES[clean] ?: clean
    }

    private fun loadExternalSubtitle(
        request: AutoSyncRequest,
        cancelled: AtomicBoolean,
    ): ParsedSubtitleFile? {
        val path = request.externalSubtitlePath.trim()
        val bytes = when {
            isHttpUrl(path) -> downloadSmallRemoteSubtitle(path, request.httpHeaders, cancelled)
            else -> readLocalSubtitleBytes(path)
        } ?: return null
        val text = SubtitleCueParser.decodeBytes(bytes)
        return SubtitleCueParser.parse(text, path)
    }

    private fun readLocalSubtitleBytes(path: String): ByteArray? {
        val file = resolveLocalFile(path) ?: return null
        if (!file.isFile || !file.canRead() || file.length() > MAX_LOCAL_SUB_BYTES) return null
        return try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }
    }

    private fun openContainerSource(
        mediaPath: String,
        httpHeaders: Map<String, String>,
        cancelled: AtomicBoolean,
    ): ByteRangeSource? {
        val trimmed = mediaPath.trim()
        if (isHttpUrl(trimmed)) {
            return HttpRangeSource(trimmed, httpHeaders, cancelled)
        }
        val file = resolveLocalFile(trimmed) ?: return null
        if (!file.isFile || !file.canRead()) return null
        return try {
            LocalFileRangeSource(file, cancelled)
        } catch (_: IOException) {
            null
        }
    }

    private fun resolveLocalFile(rawPath: String): File? {
        if (rawPath.startsWith("file://", ignoreCase = true)) {
            val uriPath = Uri.parse(rawPath).path ?: return null
            return File(uriPath)
        }
        if (rawPath.contains("://")) return null
        return File(rawPath)
    }

    private fun isHttpUrl(path: String): Boolean {
        return path.startsWith("http://", ignoreCase = true) ||
            path.startsWith("https://", ignoreCase = true)
    }

    private fun writeRetimedFile(
        parsed: ParsedSubtitleFile,
        scale: Double,
        offsetMs: Long,
        cacheDir: File,
    ): File? {
        return try {
            val dir = File(cacheDir, AUTOSYNC_CACHE_SUBDIR)
            if (!dir.exists() && !dir.mkdirs()) return null
            val outFile = File(dir, "autosync_${UUID.randomUUID()}.${parsed.format.extension}")
            val retimedText = SubtitleTextRetimer.retime(parsed, scale, offsetMs)
            outFile.writeText(retimedText, Charsets.UTF_8)
            outFile
        } catch (_: IOException) {
            null
        }
    }

    private fun failureOrCancelled(
        cancelled: AtomicBoolean,
        fallback: AutoSyncFailureReason,
    ): AutoSyncResult.Failed {
        return AutoSyncResult.Failed(if (cancelled.get()) AutoSyncFailureReason.CANCELLED else fallback)
    }
}

private const val AUTOSYNC_CACHE_SUBDIR = "autosync"
private const val MIN_DIALOGUE_CUES = 8
private const val MAX_REFERENCE_CANDIDATES = 2
private const val ALREADY_SYNCED_THRESHOLD_MS = 120L
private const val MAX_LOCAL_SUB_BYTES = 16L * 1024L * 1024L
private const val MAGIC_PROBE_BYTES = 12
private const val MAGIC_MIN_BYTES = 4
private const val MP4_FTYP_END = 8
private const val EBML_0 = 0x1A.toByte()
private const val EBML_1 = 0x45.toByte()
private const val EBML_2 = 0xDF.toByte()
private const val EBML_3 = 0xA3.toByte()
private const val SCORE_NOT_FORCED = 400
private const val SCORE_NOT_COMMENTARY = 300
private const val SCORE_NOT_SIGNS = 250
private const val SCORE_LANG_MATCH = 200
private const val SCORE_CUE_RATIO_WEIGHT = 150.0
private const val MAX_CUE_COUNT_BONUS = 100
private val LANG_ALIASES = mapOf(
    "en" to "eng",
    "es" to "spa",
    "fr" to "fre",
    "fra" to "fre",
    "de" to "ger",
    "deu" to "ger",
    "ja" to "jpn",
    "pt" to "por",
    "it" to "ita",
    "ru" to "rus",
    "zh" to "chi",
    "zho" to "chi",
    "ko" to "kor",
    "ar" to "ara",
    "nl" to "dut",
    "nld" to "dut",
    "pl" to "pol",
    "tr" to "tur",
)
