package app.mpvnova.player.autosync

import java.util.Locale

internal object Mp4SubtitleIndexReader {
    fun readTracks(source: ByteRangeSource): List<EmbeddedReferenceTrack> {
        val moov = readMoovBox(source) ?: return emptyList()
        val movieTimescale = findMovieTimescale(moov)
        val tracks = mutableListOf<EmbeddedReferenceTrack>()
        walkBoxes(moov, 0, moov.size) { box ->
            if (box.type == "trak") {
                parseTrak(moov, box.dataStart, box.end, movieTimescale)?.let { tracks += it }
            }
        }
        return tracks
    }

    private fun readMoovBox(source: ByteRangeSource): ByteArray? {
        var offset = 0L
        var hops = 0
        while (hops < MAX_TOP_LEVEL_BOXES && !source.isCancelled()) {
            val hdr = source.readRange(offset, BOX_HEADER_EXT_BYTES) ?: return null
            if (hdr.size < BOX_HEADER_BYTES) return null
            val box = parseBoxHeader(hdr, 0, hdr.size, offset, source.totalLength) ?: return null
            if (box.type == "moov") {
                val payloadLen = box.payloadSize
                if (payloadLen !in 1L..MAX_MOOV_BYTES.toLong()) return null
                return source.readRange(box.fileDataStart, payloadLen.toInt())
            }
            if (box.totalSize <= 0L) return null
            offset += box.totalSize
            if (source.totalLength != null && offset >= source.totalLength!!) return null
            hops++
        }
        return null
    }

    private fun findMovieTimescale(moov: ByteArray): Long {
        var timescale = DEFAULT_TIMESCALE
        walkBoxes(moov, 0, moov.size) { box ->
            if (box.type == "mvhd") {
                val pos = box.dataStart
                if (pos + MVHD_V0_TIMESCALE_END <= box.end) {
                    val version = moov[pos].toInt() and BYTE_MASK
                    val tsOffset = if (version == 1) pos + MVHD_V1_TIMESCALE_OFF else pos + MVHD_V0_TIMESCALE_OFF
                    if (tsOffset + INT_BYTES <= box.end) {
                        val parsed = readUInt32(moov, tsOffset)
                        if (parsed > 0L) timescale = parsed
                    }
                }
            }
        }
        return timescale
    }

    private fun parseTrak(
        moov: ByteArray,
        start: Int,
        end: Int,
        movieTimescale: Long,
    ): EmbeddedReferenceTrack? {
        var trackId = 0L
        var editOffsetMs = 0L
        var mdiaBox: LocalBox? = null
        walkBoxes(moov, start, end) { box ->
            when (box.type) {
                "tkhd" -> trackId = parseTkhdTrackId(moov, box.dataStart, box.end) ?: trackId
                "edts" -> editOffsetMs = parseEdtsOffsetMs(moov, box.dataStart, box.end, movieTimescale)
                "mdia" -> mdiaBox = box
            }
        }
        val mdia = mdiaBox ?: return null
        return parseMdia(moov, mdia.dataStart, mdia.end, trackId, editOffsetMs)
    }

    private fun parseMdia(
        moov: ByteArray,
        start: Int,
        end: Int,
        trackId: Long,
        editOffsetMs: Long,
    ): EmbeddedReferenceTrack? {
        var mediaTimescale = DEFAULT_TIMESCALE
        var language = ""
        var handlerType = ""
        var handlerName = ""
        var minfBox: LocalBox? = null
        walkBoxes(moov, start, end) { box ->
            when (box.type) {
                "mdhd" -> {
                    val info = parseMdhd(moov, box.dataStart, box.end)
                    if (info != null) {
                        mediaTimescale = info.timescale
                        language = info.language
                    }
                }
                "hdlr" -> {
                    val info = parseHdlr(moov, box.dataStart, box.end)
                    if (info != null) {
                        handlerType = info.handlerType
                        handlerName = info.name
                    }
                }
                "minf" -> minfBox = box
            }
        }
        val minf = minfBox
        val stbl = if (handlerType in TEXT_SUBTITLE_HANDLERS && minf != null) {
            findChildBox(moov, minf.dataStart, minf.end, "stbl")
        } else {
            null
        } ?: return null
        return parseStbl(
            moov = moov,
            stbl = stbl,
            meta = Mp4TrackMeta(trackId, language, handlerName, mediaTimescale, editOffsetMs),
        )
    }

    private fun parseStbl(
        moov: ByteArray,
        stbl: LocalBox,
        meta: Mp4TrackMeta,
    ): EmbeddedReferenceTrack? {
        var codec = ""
        var sttsBox: LocalBox? = null
        var stszBox: LocalBox? = null
        walkBoxes(moov, stbl.dataStart, stbl.end) { box ->
            when (box.type) {
                "stsd" -> codec = parseStsdCodec(moov, box.dataStart, box.end)
                "stts" -> sttsBox = box
                "stsz" -> stszBox = box
            }
        }
        val stts = if (codec.lowercase(Locale.ROOT) in BITMAP_MP4_CODECS) null else sttsBox
        if (stts == null) return null
        val sampleSizes = stszBox?.let { parseStszSizes(moov, it.dataStart, it.end) }
        val minNonEmptyBytes = if (codec.equals("wvtt", ignoreCase = true)) {
            EMPTY_WVTT_SAMPLE_BYTES
        } else {
            EMPTY_TX3G_SAMPLE_BYTES
        }
        val deduped = SubtitleCueParser.deduplicateCues(
            buildCuesFromStts(moov, stts, sampleSizes, minNonEmptyBytes, meta),
        )
        if (deduped.isEmpty()) return null
        val lowerName = meta.name.lowercase(Locale.ROOT)
        return EmbeddedReferenceTrack(
            trackNumber = meta.trackId,
            codecId = codec.ifBlank { "tx3g" },
            language = meta.language,
            name = meta.name,
            forced = lowerName.contains("forced"),
            commentary = lowerName.contains("commentary"),
            cues = deduped,
        )
    }

    private fun buildCuesFromStts(
        moov: ByteArray,
        stts: LocalBox,
        sampleSizes: IntArray?,
        minNonEmptyBytes: Int,
        meta: Mp4TrackMeta,
    ): List<SubtitleCue> {
        val timescale = meta.mediaTimescale
        val editOffsetMs = meta.editOffsetMs
        if (stts.dataStart + FULLBOX_COUNT_BYTES > stts.end || timescale <= 0L) return emptyList()
        val entryCount = readUInt32(moov, stts.dataStart + FULLBOX_HEADER_BYTES)
            .coerceAtMost(MAX_STTS_ENTRIES.toLong())
            .toInt()
        var pos = stts.dataStart + FULLBOX_COUNT_BYTES
        var sampleIdx = 0
        var tick = 0L
        val cues = mutableListOf<SubtitleCue>()
        for (i in 0 until entryCount) {
            if (pos + STTS_ENTRY_BYTES > stts.end) break
            val remaining = (MAX_SAMPLES_PER_TRACK - sampleIdx).toLong().coerceAtLeast(0L)
            val count = readUInt32(moov, pos).coerceAtMost(remaining).toInt()
            val delta = readUInt32(moov, pos + INT_BYTES)
            pos += STTS_ENTRY_BYTES
            for (s in 0 until count) {
                val startMs = ((tick * MS_PER_SECOND) / timescale) + editOffsetMs
                val endMs = (((tick + delta) * MS_PER_SECOND) / timescale) + editOffsetMs
                val size = sampleSizes?.getOrNull(sampleIdx)
                val isNonEmpty = size == null || size > minNonEmptyBytes
                if (isNonEmpty && startMs >= 0L && endMs - startMs >= MIN_MP4_CUE_MS) {
                    cues += SubtitleCue(startMs, endMs)
                }
                tick += delta
                sampleIdx++
                if (sampleIdx >= MAX_SAMPLES_PER_TRACK) return cues
            }
        }
        return cues
    }

    private fun parseStszSizes(moov: ByteArray, start: Int, end: Int): IntArray? {
        if (start + STSZ_HEADER_BYTES > end) return null
        val uniformSize = readUInt32(moov, start + FULLBOX_HEADER_BYTES).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val sampleCount = readUInt32(moov, start + FULLBOX_HEADER_BYTES + INT_BYTES)
            .coerceAtMost(MAX_SAMPLES_PER_TRACK.toLong())
            .toInt()
        if (sampleCount <= 0) return null
        if (uniformSize > 0) return IntArray(sampleCount) { uniformSize }
        val posStart = start + STSZ_HEADER_BYTES
        val available = ((end - posStart) / INT_BYTES).coerceAtMost(sampleCount)
        if (available <= 0) return null
        val sizes = IntArray(available)
        for (i in 0 until available) {
            sizes[i] = readUInt32(moov, posStart + (i * INT_BYTES)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        return sizes
    }

    private fun parseTkhdTrackId(moov: ByteArray, start: Int, end: Int): Long? {
        if (start + FULLBOX_HEADER_BYTES > end) return null
        val version = moov[start].toInt() and BYTE_MASK
        val off = if (version == 1) start + TKHD_V1_ID_OFF else start + TKHD_V0_ID_OFF
        return if (off + INT_BYTES <= end) readUInt32(moov, off) else null
    }

    private fun parseEdtsOffsetMs(moov: ByteArray, start: Int, end: Int, movieTimescale: Long): Long {
        val elst = findChildBox(moov, start, end, "elst") ?: return 0L
        if (elst.dataStart + FULLBOX_COUNT_BYTES > elst.end || movieTimescale <= 0L) return 0L
        val version = moov[elst.dataStart].toInt() and BYTE_MASK
        val entryCount = readUInt32(moov, elst.dataStart + FULLBOX_HEADER_BYTES)
        if (entryCount <= 0L) return 0L
        val pos = elst.dataStart + FULLBOX_COUNT_BYTES
        val entrySize = if (version == 1) ELST_V1_ENTRY_BYTES else ELST_V0_ENTRY_BYTES
        if (pos + entrySize > elst.end) return 0L
        val segDur = if (version == 1) readUInt64(moov, pos) else readUInt32(moov, pos)
        val mediaTime = if (version == 1) {
            readInt64(moov, pos + LONG_BYTES)
        } else {
            readInt32(moov, pos + INT_BYTES).toLong()
        }
        return if (mediaTime == -1L && segDur <= Long.MAX_VALUE / MS_PER_SECOND) {
            (segDur * MS_PER_SECOND) / movieTimescale
        } else {
            0L
        }
    }

    private fun parseMdhd(moov: ByteArray, start: Int, end: Int): MdhdInfo? {
        if (start + MDHD_V0_MIN_BYTES > end) return null
        val version = moov[start].toInt() and BYTE_MASK
        val tsOff = if (version == 1) start + MDHD_V1_TIMESCALE_OFF else start + MDHD_V0_TIMESCALE_OFF
        val langOff = if (version == 1) start + MDHD_V1_LANG_OFF else start + MDHD_V0_LANG_OFF
        if (langOff + SHORT_BYTES > end) return null
        val ts = readUInt32(moov, tsOff).takeIf { it > 0L } ?: DEFAULT_TIMESCALE
        val packed = readUInt16(moov, langOff)
        val c1 = ((packed shr LANG_SHIFT_1) and LANG_MASK) + LANG_ASCII_BASE
        val c2 = ((packed shr LANG_SHIFT_2) and LANG_MASK) + LANG_ASCII_BASE
        val c3 = (packed and LANG_MASK) + LANG_ASCII_BASE
        val lang = if (c1 in ASCII_A..ASCII_Z && c2 in ASCII_A..ASCII_Z && c3 in ASCII_A..ASCII_Z) {
            charArrayOf(c1.toChar(), c2.toChar(), c3.toChar()).concatToString()
        } else {
            ""
        }
        return MdhdInfo(ts, lang)
    }

    private fun parseHdlr(moov: ByteArray, start: Int, end: Int): HdlrInfo? {
        if (start + HDLR_TYPE_END > end) return null
        val type = String(moov, start + HDLR_TYPE_OFF, FOURCC_BYTES, Charsets.US_ASCII)
        val nameStart = start + HDLR_NAME_OFF
        val name = if (nameStart < end) {
            var nameEnd = end
            while (nameEnd > nameStart && moov[nameEnd - 1] == 0.toByte()) nameEnd--
            String(moov, nameStart, nameEnd - nameStart, Charsets.UTF_8)
        } else {
            ""
        }
        return HdlrInfo(type, name)
    }

    private fun parseStsdCodec(moov: ByteArray, start: Int, end: Int): String {
        val entryTypeOff = start + STSD_FIRST_ENTRY_TYPE_OFF
        if (entryTypeOff + FOURCC_BYTES > end) return ""
        return String(moov, entryTypeOff, FOURCC_BYTES, Charsets.US_ASCII)
    }

    private fun findChildBox(data: ByteArray, start: Int, end: Int, target: String): LocalBox? {
        var found: LocalBox? = null
        walkBoxes(data, start, end) { box ->
            if (found == null && box.type == target) found = box
        }
        return found
    }

    private fun walkBoxes(data: ByteArray, start: Int, end: Int, visitor: (LocalBox) -> Unit) {
        var pos = start
        while (pos + BOX_HEADER_BYTES <= end) {
            val box = readLocalBox(data, pos, end)
            if (box == null) {
                pos = end
            } else {
                visitor(box)
                pos = box.end
            }
        }
    }

    private fun readLocalBox(data: ByteArray, pos: Int, end: Int): LocalBox? {
        val size32 = readUInt32(data, pos)
        val type = String(data, pos + INT_BYTES, FOURCC_BYTES, Charsets.US_ASCII)
        val headerLen: Int
        val totalSize: Long
        when (size32) {
            1L -> {
                if (pos + BOX_HEADER_EXT_BYTES > end) return null
                headerLen = BOX_HEADER_EXT_BYTES
                totalSize = readUInt64(data, pos + BOX_HEADER_BYTES)
            }
            0L -> {
                headerLen = BOX_HEADER_BYTES
                totalSize = (end - pos).toLong()
            }
            else -> {
                headerLen = BOX_HEADER_BYTES
                totalSize = size32
            }
        }
        if (totalSize < headerLen.toLong()) return null
        val boxEnd = minOf(pos.toLong() + totalSize, end.toLong()).toInt()
        return if (boxEnd > pos) LocalBox(type = type, dataStart = pos + headerLen, end = boxEnd) else null
    }

    private fun parseBoxHeader(
        data: ByteArray,
        pos: Int,
        limit: Int,
        fileOffset: Long,
        totalLength: Long?,
    ): RemoteBox? {
        if (pos + BOX_HEADER_BYTES > limit) return null
        val size32 = readUInt32(data, pos)
        val type = String(data, pos + INT_BYTES, FOURCC_BYTES, Charsets.US_ASCII)
        val headerLen: Long
        val totalSize: Long
        when (size32) {
            1L -> {
                if (pos + BOX_HEADER_EXT_BYTES > limit) return null
                headerLen = BOX_HEADER_EXT_BYTES.toLong()
                totalSize = readUInt64(data, pos + BOX_HEADER_BYTES)
            }
            0L -> {
                headerLen = BOX_HEADER_BYTES.toLong()
                totalSize = if (totalLength != null) (totalLength - fileOffset).coerceAtLeast(0L) else 0L
            }
            else -> {
                headerLen = BOX_HEADER_BYTES.toLong()
                totalSize = size32
            }
        }
        if (totalSize < headerLen) return null
        return RemoteBox(
            type = type,
            fileDataStart = fileOffset + headerLen,
            payloadSize = totalSize - headerLen,
            totalSize = totalSize,
        )
    }

    private fun readUInt16(data: ByteArray, off: Int): Int {
        return ((data[off].toInt() and BYTE_MASK) shl BITS_PER_BYTE) or
            (data[off + 1].toInt() and BYTE_MASK)
    }

    private fun readInt32(data: ByteArray, off: Int): Int {
        return ((data[off].toInt() and BYTE_MASK) shl SHIFT_24) or
            ((data[off + 1].toInt() and BYTE_MASK) shl SHIFT_16) or
            ((data[off + 2].toInt() and BYTE_MASK) shl BITS_PER_BYTE) or
            (data[off + BYTE_OFFSET_3].toInt() and BYTE_MASK)
    }

    private fun readUInt32(data: ByteArray, off: Int): Long = readInt32(data, off).toLong() and UINT32_MASK

    private fun readInt64(data: ByteArray, off: Int): Long {
        return (readUInt32(data, off) shl SHIFT_32) or readUInt32(data, off + INT_BYTES)
    }

    private fun readUInt64(data: ByteArray, off: Int): Long = readInt64(data, off).coerceAtLeast(0L)

    private data class RemoteBox(
        val type: String,
        val fileDataStart: Long,
        val payloadSize: Long,
        val totalSize: Long,
    )
    private data class LocalBox(val type: String, val dataStart: Int, val end: Int)
    private data class MdhdInfo(val timescale: Long, val language: String)
    private data class HdlrInfo(val handlerType: String, val name: String)
    private data class Mp4TrackMeta(
        val trackId: Long,
        val language: String,
        val name: String,
        val mediaTimescale: Long,
        val editOffsetMs: Long,
    )
}

private val TEXT_SUBTITLE_HANDLERS = setOf("sbtl", "text", "subt", "clcp", "tx3g")
private val BITMAP_MP4_CODECS = setOf("mp4s", "c608", "c708")
private const val MAX_TOP_LEVEL_BOXES = 64
private const val MAX_MOOV_BYTES = 16 * 1024 * 1024
private const val MAX_STTS_ENTRIES = 200_000
private const val MAX_SAMPLES_PER_TRACK = 50_000
private const val BOX_HEADER_BYTES = 8
private const val BOX_HEADER_EXT_BYTES = 16
private const val FULLBOX_HEADER_BYTES = 4
private const val FULLBOX_COUNT_BYTES = 8
private const val STTS_ENTRY_BYTES = 8
private const val STSZ_HEADER_BYTES = 12
private const val EMPTY_TX3G_SAMPLE_BYTES = 2
private const val EMPTY_WVTT_SAMPLE_BYTES = 8
private const val MIN_MP4_CUE_MS = 180L
private const val DEFAULT_TIMESCALE = 1000L
private const val MS_PER_SECOND = 1000L
private const val MVHD_V0_TIMESCALE_OFF = 12
private const val MVHD_V1_TIMESCALE_OFF = 20
private const val MVHD_V0_TIMESCALE_END = 16
private const val TKHD_V0_ID_OFF = 12
private const val TKHD_V1_ID_OFF = 20
private const val ELST_V0_ENTRY_BYTES = 12
private const val ELST_V1_ENTRY_BYTES = 20
private const val MDHD_V0_MIN_BYTES = 24
private const val MDHD_V0_TIMESCALE_OFF = 12
private const val MDHD_V1_TIMESCALE_OFF = 20
private const val MDHD_V0_LANG_OFF = 20
private const val MDHD_V1_LANG_OFF = 32
private const val HDLR_TYPE_OFF = 8
private const val HDLR_TYPE_END = 12
private const val HDLR_NAME_OFF = 24
private const val STSD_FIRST_ENTRY_TYPE_OFF = 12
private const val FOURCC_BYTES = 4
private const val SHORT_BYTES = 2
private const val BYTE_OFFSET_3 = 3
private const val INT_BYTES = 4
private const val LONG_BYTES = 8
private const val BITS_PER_BYTE = 8
private const val SHIFT_16 = 16
private const val SHIFT_24 = 24
private const val SHIFT_32 = 32
private const val BYTE_MASK = 0xFF
private const val UINT32_MASK = 0xFFFFFFFFL
private const val LANG_SHIFT_1 = 10
private const val LANG_SHIFT_2 = 5
private const val LANG_MASK = 0x1F
private const val LANG_ASCII_BASE = 0x60
private const val ASCII_A = 'a'.code
private const val ASCII_Z = 'z'.code
