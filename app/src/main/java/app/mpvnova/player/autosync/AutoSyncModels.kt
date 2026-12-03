package app.mpvnova.player.autosync

internal data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
)

internal enum class SubtitleFormat(val extension: String) {
    SRT("srt"),
    WEBVTT("vtt"),
    ASS("ass"),
    SSA("ssa"),
}

internal data class ParsedSubtitleFile(
    val format: SubtitleFormat,
    val rawText: String,
    val dialogueCues: List<SubtitleCue>,
)

internal data class EmbeddedReferenceTrack(
    val trackNumber: Long,
    val codecId: String,
    val language: String,
    val name: String,
    val forced: Boolean,
    val commentary: Boolean,
    val cues: List<SubtitleCue>,
)

internal sealed class AlignmentOutcome {
    data class ConstantOffset(
        val offsetMs: Long,
        val confidence: Double,
        val matchedCount: Int,
    ) : AlignmentOutcome()

    data class LinearRetime(
        val scale: Double,
        val offsetMs: Long,
        val confidence: Double,
        val matchedCount: Int,
    ) : AlignmentOutcome()

    data class NoFit(val reason: String) : AlignmentOutcome()
}

internal sealed class AutoSyncResult {
    data class ApplyDelay(val offsetMs: Long, val alreadySynced: Boolean) : AutoSyncResult()
    data class LoadRetimedFile(
        val filePath: String,
        val scale: Double,
        val offsetMs: Long,
    ) : AutoSyncResult()

    data class Failed(val reason: AutoSyncFailureReason) : AutoSyncResult()
}

internal enum class AutoSyncFailureReason {
    UNSUPPORTED_SOURCE,
    NO_EMBEDDED_REFERENCE,
    NO_EXTERNAL_CUES,
    NO_RELIABLE_FIT,
    CANCELLED,
    IO_ERROR,
}
