package app.mpvnova.player.autosync

import java.util.Locale
import kotlin.math.roundToLong

internal object SubtitleTextRetimer {
    fun retime(
        parsed: ParsedSubtitleFile,
        scale: Double,
        offsetMs: Long,
    ): String {
        val mapTime: (Long) -> Long = { ms -> ((ms * scale) + offsetMs).roundToLong().coerceAtLeast(0L) }
        return when (parsed.format) {
            SubtitleFormat.SRT -> retimeSrtOrVtt(parsed.rawText, commaSeparator = true, mapTime = mapTime)
            SubtitleFormat.WEBVTT -> retimeSrtOrVtt(parsed.rawText, commaSeparator = false, mapTime = mapTime)
            SubtitleFormat.ASS, SubtitleFormat.SSA -> retimeAss(parsed.rawText, mapTime)
        }
    }

    private fun retimeSrtOrVtt(
        rawText: String,
        commaSeparator: Boolean,
        mapTime: (Long) -> Long,
    ): String {
        return SRT_VTT_RETIME_REGEX.replace(rawText) { match ->
            val start = SubtitleCueParser.parseSrtVttTimestamp(match.groupValues[1]) ?: return@replace match.value
            val end = SubtitleCueParser.parseSrtVttTimestamp(match.groupValues[2]) ?: return@replace match.value
            val newStart = mapTime(start)
            val newEnd = maxOf(newStart + MIN_RETIMED_CUE_MS, mapTime(end))
            "${formatSrtVttTimestamp(newStart, commaSeparator)} --> ${formatSrtVttTimestamp(newEnd, commaSeparator)}"
        }
    }

    private fun retimeAss(rawText: String, mapTime: (Long) -> Long): String {
        val out = StringBuilder(rawText.length + EXTRA_BUFFER)
        var inEvents = false
        var startIdx = ASS_START_DEFAULT
        var endIdx = ASS_END_DEFAULT
        var fieldCount = ASS_FIELD_COUNT_DEFAULT
        rawText.split('\n').forEachIndexed { lineIndex, rawLine ->
            if (lineIndex > 0) out.append('\n')
            val hasCr = rawLine.endsWith('\r')
            val line = if (hasCr) rawLine.dropLast(1) else rawLine
            val trimmed = line.trim()
            if (trimmed.startsWith("[")) {
                inEvents = trimmed.equals("[Events]", ignoreCase = true)
            } else if (inEvents && trimmed.startsWith("Format:", ignoreCase = true)) {
                val cols = trimmed.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }
                fieldCount = cols.size
                startIdx = cols.indexOf("start").takeIf { it >= 0 } ?: startIdx
                endIdx = cols.indexOf("end").takeIf { it >= 0 } ?: endIdx
            }
            val rewritten = if (inEvents && trimmed.startsWith("Dialogue:", ignoreCase = true)) {
                retimeAssDialogueLine(line, startIdx, endIdx, fieldCount, mapTime)
            } else {
                line
            }
            out.append(rewritten)
            if (hasCr) out.append('\r')
        }
        return out.toString()
    }

    private fun retimeAssDialogueLine(
        line: String,
        startIdx: Int,
        endIdx: Int,
        fieldCount: Int,
        mapTime: (Long) -> Long,
    ): String {
        val colon = line.indexOf(':')
        if (colon < 0) return line
        val prefix = line.substring(0, colon + 1)
        val rest = line.substring(colon + 1)
        val leadingSpaces = rest.takeWhile { it == ' ' }
        val fields = rest.drop(leadingSpaces.length)
            .split(',', limit = maxOf(fieldCount, maxOf(startIdx, endIdx) + 1))
            .toMutableList()
        if (fields.size <= maxOf(startIdx, endIdx)) return line
        val start = SubtitleCueParser.parseAssTimestamp(fields[startIdx].trim()) ?: return line
        val end = SubtitleCueParser.parseAssTimestamp(fields[endIdx].trim()) ?: return line
        val newStart = mapTime(start)
        val newEnd = maxOf(newStart + MIN_RETIMED_CUE_MS, mapTime(end))
        fields[startIdx] = formatAssTimestamp(newStart)
        fields[endIdx] = formatAssTimestamp(newEnd)
        return prefix + leadingSpaces + fields.joinToString(",")
    }

    internal fun formatSrtVttTimestamp(ms: Long, commaSeparator: Boolean): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / MS_PER_HOUR
        val mins = (clamped % MS_PER_HOUR) / MS_PER_MINUTE
        val secs = (clamped % MS_PER_MINUTE) / MS_PER_SECOND
        val millis = clamped % MS_PER_SECOND
        val sep = if (commaSeparator) ',' else '.'
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", hours, mins, secs, sep, millis)
    }

    internal fun formatAssTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val totalCs = (clamped + HALF_CENTISECOND_MS) / MS_PER_CENTISECOND
        val hours = totalCs / CS_PER_HOUR
        val mins = (totalCs % CS_PER_HOUR) / CS_PER_MINUTE
        val secs = (totalCs % CS_PER_MINUTE) / CS_PER_SECOND
        val cs = totalCs % CS_PER_SECOND
        return String.format(Locale.US, "%d:%02d:%02d.%02d", hours, mins, secs, cs)
    }
}

private val SRT_VTT_RETIME_REGEX = Regex(
    """(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{2,3})\s*-->\s*(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{2,3})""",
)
private const val MIN_RETIMED_CUE_MS = 100L
private const val EXTRA_BUFFER = 64
private const val ASS_START_DEFAULT = 1
private const val ASS_END_DEFAULT = 2
private const val ASS_FIELD_COUNT_DEFAULT = 10
private const val MS_PER_SECOND = 1000L
private const val MS_PER_MINUTE = 60_000L
private const val MS_PER_HOUR = 3_600_000L
private const val MS_PER_CENTISECOND = 10L
private const val HALF_CENTISECOND_MS = 5L
private const val CS_PER_SECOND = 100L
private const val CS_PER_MINUTE = 6_000L
private const val CS_PER_HOUR = 360_000L
