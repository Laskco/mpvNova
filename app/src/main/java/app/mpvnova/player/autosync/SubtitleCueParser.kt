package app.mpvnova.player.autosync

import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.ByteBuffer
import java.util.Locale

internal object SubtitleCueParser {
    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.size >= UTF8_BOM_LEN &&
            bytes[0] == UTF8_BOM_0 && bytes[1] == UTF8_BOM_1 && bytes[2] == UTF8_BOM_2
        ) {
            return String(bytes, UTF8_BOM_LEN, bytes.size - UTF8_BOM_LEN, Charsets.UTF_8)
        }
        if (bytes.size >= UTF16_BOM_LEN) {
            val le = bytes[0] == UTF16_LE_0 && bytes[1] == UTF16_LE_1
            val be = bytes[0] == UTF16_BE_0 && bytes[1] == UTF16_BE_1
            if (le || be) {
                val charset = if (le) Charsets.UTF_16LE else Charsets.UTF_16BE
                return String(bytes, UTF16_BOM_LEN, bytes.size - UTF16_BOM_LEN, charset)
            }
        }
        val utf8 = decodeStrict(bytes, Charsets.UTF_8)
        return utf8 ?: String(bytes, WINDOWS_1252)
    }

    fun parse(rawText: String, fileNameHint: String? = null): ParsedSubtitleFile? {
        val format = detectFormat(rawText, fileNameHint) ?: return null
        val cues = when (format) {
            SubtitleFormat.SRT -> parseSrtOrVttCues(rawText)
            SubtitleFormat.WEBVTT -> parseSrtOrVttCues(rawText)
            SubtitleFormat.ASS, SubtitleFormat.SSA -> parseAssDialogueCues(rawText)
        }
        return ParsedSubtitleFile(format = format, rawText = rawText, dialogueCues = deduplicateCues(cues))
    }

    fun detectFormat(rawText: String, fileNameHint: String?): SubtitleFormat? {
        val cleanHint = fileNameHint?.substringBefore('?')?.substringBefore('#')
        val ext = cleanHint?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        val trimmed = rawText.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return when {
            trimmed.startsWith("WEBVTT", ignoreCase = true) -> SubtitleFormat.WEBVTT
            trimmed.contains("[Script Info]", ignoreCase = true) ||
                trimmed.contains("[Events]", ignoreCase = true) ->
                if (ext == "ssa") SubtitleFormat.SSA else SubtitleFormat.ASS
            ext == "vtt" -> SubtitleFormat.WEBVTT
            ext == "ass" -> SubtitleFormat.ASS
            ext == "ssa" -> SubtitleFormat.SSA
            SRT_VTT_TIME_LINE.containsMatchIn(trimmed) -> SubtitleFormat.SRT
            else -> null
        }
    }

    private fun parseSrtOrVttCues(rawText: String): List<SubtitleCue> {
        val lines = rawText.split('\n')
        val cues = mutableListOf<SubtitleCue>()
        var index = 0
        while (index < lines.size) {
            val line = lines[index].trimEnd('\r')
            val match = SRT_VTT_TIME_LINE.find(line)
            if (match == null) {
                index++
                continue
            }
            val startMs = parseSrtVttTimestamp(match.groupValues[1])
            val endMs = parseSrtVttTimestamp(match.groupValues[2])
            index++
            val body = StringBuilder()
            while (index < lines.size) {
                val nextLine = lines[index].trimEnd('\r')
                if (nextLine.isBlank()) break
                body.append(nextLine).append(' ')
                index++
            }
            if (startMs != null && endMs != null && endMs > startMs && isSpokenText(body.toString())) {
                cues += SubtitleCue(startMs, endMs)
            }
        }
        return cues
    }

    private fun parseAssDialogueCues(rawText: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var inEvents = false
        var startIdx = DEFAULT_ASS_START_IDX
        var endIdx = DEFAULT_ASS_END_IDX
        var styleIdx = DEFAULT_ASS_STYLE_IDX
        var textIdx = DEFAULT_ASS_TEXT_IDX
        var formatFieldCount = DEFAULT_ASS_FIELD_COUNT
        for (rawLine in rawText.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("[") -> inEvents = line.equals("[Events]", ignoreCase = true)
                !inEvents -> Unit
                line.startsWith("Format:", ignoreCase = true) -> {
                    val cols = line.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }
                    formatFieldCount = cols.size
                    startIdx = cols.indexOf("start").takeIf { it >= 0 } ?: startIdx
                    endIdx = cols.indexOf("end").takeIf { it >= 0 } ?: endIdx
                    styleIdx = cols.indexOf("style").takeIf { it >= 0 } ?: styleIdx
                    textIdx = cols.indexOf("text").takeIf { it >= 0 } ?: textIdx
                }
                line.startsWith("Dialogue:", ignoreCase = true) -> {
                    parseAssDialogueLine(line, startIdx, endIdx, styleIdx, textIdx, formatFieldCount)
                        ?.let { cues += it }
                }
            }
        }
        return cues
    }

    private fun parseAssDialogueLine(
        line: String,
        startIdx: Int,
        endIdx: Int,
        styleIdx: Int,
        textIdx: Int,
        fieldCount: Int,
    ): SubtitleCue? {
        val parts = line.substringAfter(':').trimStart().split(',', limit = fieldCount.coerceAtLeast(textIdx + 1))
        if (parts.size <= maxOf(startIdx, endIdx, textIdx)) return null
        val style = parts.getOrNull(styleIdx)?.trim().orEmpty()
        if (isNonDialogueAssStyle(style)) return null
        val text = parts[textIdx]
        if (ASS_DRAWING_TAG.containsMatchIn(text) || ASS_POS_SIGN_TAG.containsMatchIn(text)) return null
        val startMs = parseAssTimestamp(parts[startIdx].trim()) ?: return null
        val endMs = parseAssTimestamp(parts[endIdx].trim()) ?: return null
        if (endMs - startMs < MIN_DIALOGUE_DURATION_MS) return null
        val clean = ASS_OVERRIDE_TAGS.replace(text, " ").replace("\\N", " ").replace("\\n", " ")
        return if (isSpokenText(clean)) SubtitleCue(startMs, endMs) else null
    }

    internal fun isNonDialogueAssStyle(style: String): Boolean {
        if (style.isBlank()) return false
        val splitCamel = CAMEL_BOUNDARY_REGEX.replace(style, " ")
        val tokens = NON_ALNUM_STYLE_REGEX.split(splitCamel.lowercase(Locale.ROOT))
        return tokens.any { it in ASS_NON_DIALOGUE_WORDS }
    }

    private fun isSpokenText(text: String): Boolean {
        val stripped = HTML_TAGS.replace(text, " ").trim()
        if (stripped.isEmpty()) return false
        if (stripped.startsWith("♪") && stripped.endsWith("♪")) return false
        return stripped.any { it.isLetterOrDigit() }
    }

    internal fun deduplicateCues(cues: List<SubtitleCue>): List<SubtitleCue> {
        if (cues.size <= 1) return cues
        val sorted = cues.sortedBy { it.startMs }
        val result = ArrayList<SubtitleCue>(sorted.size)
        for (cue in sorted) {
            val prev = result.lastOrNull()
            if (prev != null && cue.startMs - prev.startMs < DEDUP_GAP_MS) {
                if (cue.endMs > prev.endMs) {
                    result[result.lastIndex] = SubtitleCue(prev.startMs, cue.endMs)
                }
            } else {
                result += cue
            }
        }
        return result
    }

    internal fun parseSrtVttTimestamp(token: String): Long? {
        val parts = token.trim().replace(',', '.').split(':')
        return when (parts.size) {
            SRT_HMS_PARTS -> parseHmsTimestamp(parts[0], parts[1], parts[2])
            2 -> parseHmsTimestamp("0", parts[0], parts[1])
            else -> null
        }
    }

    private fun parseHmsTimestamp(hoursStr: String, minsStr: String, secStr: String): Long? {
        val hours = hoursStr.toLongOrNull()
        val mins = minsStr.toLongOrNull()
        val secMs = parseSecondsMillis(secStr)
        return if (hours != null && mins != null && secMs != null) {
            ((hours * SECONDS_PER_HOUR) + (mins * SECONDS_PER_MINUTE)) * MS_PER_SECOND + secMs
        } else {
            null
        }
    }

    internal fun parseAssTimestamp(token: String): Long? {
        val parts = token.split(':')
        if (parts.size != ASS_TIME_PARTS) return null
        val hours = parts[0].toLongOrNull() ?: return null
        val mins = parts[1].toLongOrNull() ?: return null
        val secParts = parts[2].split('.')
        if (secParts.size != 2) return null
        val secs = secParts[0].toLongOrNull() ?: return null
        val frac = secParts[1].padEnd(3, '0').take(3).toLongOrNull() ?: return null
        return ((hours * SECONDS_PER_HOUR) + (mins * SECONDS_PER_MINUTE) + secs) * MS_PER_SECOND + frac
    }

    private fun parseSecondsMillis(token: String): Long? {
        val dot = token.indexOf('.')
        if (dot < 0) return token.toLongOrNull()?.times(MS_PER_SECOND)
        val secs = token.substring(0, dot).toLongOrNull() ?: return null
        val frac = token.substring(dot + 1).padEnd(3, '0').take(3).toLongOrNull() ?: return null
        return secs * MS_PER_SECOND + frac
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? {
        return try {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }
}

private val WINDOWS_1252: Charset = Charset.forName("windows-1252")
private val SRT_VTT_TIME_LINE = Regex(
    """(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{2,3})\s*-->\s*(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{2,3})""",
)
private val HTML_TAGS = Regex("""<[^>]+>""")
private val ASS_OVERRIDE_TAGS = Regex("""\{[^}]*\}""")
private val ASS_DRAWING_TAG = Regex("""\\p[1-9]""")
private val ASS_POS_SIGN_TAG = Regex("""\\(?:pos|move|org|clip|iclip)\(""")
private val CAMEL_BOUNDARY_REGEX = Regex("""(?<=[a-z])(?=[A-Z])""")
private val NON_ALNUM_STYLE_REGEX = Regex("""[^a-z0-9]+""")
private val ASS_NON_DIALOGUE_WORDS = setOf(
    "sign",
    "signs",
    "song",
    "songs",
    "op",
    "ed",
    "opening",
    "ending",
    "karaoke",
    "title",
    "titles",
    "credit",
    "credits",
    "note",
    "notes",
    "caption",
    "captions",
    "eyecatch",
)
private const val UTF8_BOM_LEN = 3
private const val UTF16_BOM_LEN = 2
private const val UTF8_BOM_0 = 0xEF.toByte()
private const val UTF8_BOM_1 = 0xBB.toByte()
private const val UTF8_BOM_2 = 0xBF.toByte()
private const val UTF16_LE_0 = 0xFF.toByte()
private const val UTF16_LE_1 = 0xFE.toByte()
private const val UTF16_BE_0 = 0xFE.toByte()
private const val UTF16_BE_1 = 0xFF.toByte()
private const val DEFAULT_ASS_START_IDX = 1
private const val DEFAULT_ASS_END_IDX = 2
private const val DEFAULT_ASS_STYLE_IDX = 3
private const val DEFAULT_ASS_TEXT_IDX = 9
private const val DEFAULT_ASS_FIELD_COUNT = 10
private const val MIN_DIALOGUE_DURATION_MS = 180L
private const val DEDUP_GAP_MS = 120L
private const val ASS_TIME_PARTS = 3
private const val SRT_HMS_PARTS = 3
private const val SECONDS_PER_HOUR = 3600L
private const val SECONDS_PER_MINUTE = 60L
private const val MS_PER_SECOND = 1000L
