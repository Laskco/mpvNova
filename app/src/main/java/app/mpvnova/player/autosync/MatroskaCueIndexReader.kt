package app.mpvnova.player.autosync

import java.util.Locale

internal object MatroskaCueIndexReader {
    fun readTracks(source: ByteRangeSource): List<EmbeddedReferenceTrack> {
        val headerChunk = source.readRange(0L, INITIAL_HEADER_BYTES) ?: return emptyList()
        val segment = findSegment(headerChunk) ?: return emptyList()
        val meta = parseHeaderMetadata(source, headerChunk, segment)
        if (meta.subtitleTracks.isEmpty()) return emptyList()
        val cuesByTrack = mutableMapOf<Long, MutableList<SubtitleCue>>()
        val clusterOffsets = mutableListOf<Long>()
        if (meta.cuesOffset != null) {
            parseCuesElement(source, segment, meta, cuesByTrack, clusterOffsets)
        }
        val preferLocalAssBlockScan = source is LocalFileRangeSource &&
            source.totalLength <= FULL_SCAN_LOCAL_MAX_BYTES &&
            meta.subtitleTracks.any {
                it.codecId.contains("ASS", ignoreCase = true) || it.codecId.contains("SSA", ignoreCase = true)
            }
        val hasEnoughFromCues = !preferLocalAssBlockScan && meta.subtitleTracks.any {
            (cuesByTrack[it.trackNumber]?.size ?: 0) >= MIN_CUE_POINTS
        }
        if (!hasEnoughFromCues) {
            if (preferLocalAssBlockScan) cuesByTrack.clear()
            sampleClustersForSubtitles(source, segment, meta, clusterOffsets, cuesByTrack)
        }
        return meta.subtitleTracks.mapNotNull { track ->
            val deduped = SubtitleCueParser.deduplicateCues(cuesByTrack[track.trackNumber].orEmpty())
            if (deduped.isEmpty()) {
                null
            } else {
                EmbeddedReferenceTrack(
                    trackNumber = track.trackNumber,
                    codecId = track.codecId,
                    language = track.language,
                    name = track.name,
                    forced = track.forced,
                    commentary = track.commentary,
                    cues = deduped,
                )
            }
        }
    }

    private fun findSegment(data: ByteArray): SegmentRange? {
        val ebml = EbmlReader.readElementHeader(data, 0, data.size)
        if (ebml == null || ebml.id != ID_EBML || ebml.size < 0L) return null
        var pos = EbmlReader.computeChildEnd(ebml, data.size)
        var found: SegmentRange? = null
        while (pos in 0 until data.size && found == null) {
            val elem = EbmlReader.readElementHeader(data, pos, data.size)
            val next = if (elem != null && elem.size >= 0L) EbmlReader.computeChildEnd(elem, data.size) else -1
            if (elem != null && elem.id == ID_SEGMENT) {
                found = SegmentRange(dataStart = elem.dataStart.toLong(), dataSize = elem.size)
            } else if (elem == null || next <= pos || next > data.size) {
                pos = data.size
            } else {
                pos = next
            }
        }
        return found
    }

    private fun parseHeaderMetadata(
        source: ByteRangeSource,
        headerChunk: ByteArray,
        segment: SegmentRange,
    ): MatroskaMetadata {
        val state = HeaderScanState()
        var pos = segment.dataStart.toInt()
        while (pos < headerChunk.size && state.firstClusterOffset == null) {
            val elem = EbmlReader.readElementHeader(headerChunk, pos, headerChunk.size)
            val elemEnd = if (elem != null) EbmlReader.computeChildEnd(elem, headerChunk.size) else -1
            if (elem == null) {
                pos = headerChunk.size
            } else {
                handleTopLevelElement(headerChunk, pos, elem, elemEnd, segment.dataStart, state)
                pos = if (elem.size < 0L || elemEnd <= pos || elemEnd > headerChunk.size) headerChunk.size else elemEnd
            }
        }
        val finalScale = if (state.infoParsed) {
            state.timestampScale
        } else {
            loadMissingInfoScale(source, state.seekOffsets, state.timestampScale)
        }
        if (state.tracks.isEmpty()) {
            loadMissingTracks(source, state.seekOffsets, state.tracks)
        }
        return MatroskaMetadata(
            timestampScaleNs = finalScale,
            subtitleTracks = state.tracks,
            cuesOffset = state.seekOffsets[ID_CUES],
            firstClusterOffset = state.firstClusterOffset ?: state.seekOffsets[ID_CLUSTER],
        )
    }

    private fun handleTopLevelElement(
        data: ByteArray,
        pos: Int,
        elem: EbmlElement,
        elemEnd: Int,
        segmentDataStart: Long,
        state: HeaderScanState,
    ) {
        when (elem.id) {
            ID_SEEK_HEAD -> if (elemEnd <= data.size) {
                parseSeekHead(data, elem.dataStart, elemEnd, segmentDataStart, state.seekOffsets)
            }
            ID_INFO -> if (elemEnd <= data.size) {
                state.infoParsed = true
                state.timestampScale = parseTimestampScale(data, elem.dataStart, elemEnd) ?: state.timestampScale
            }
            ID_TRACKS -> if (elemEnd <= data.size) {
                parseTracks(data, elem.dataStart, elemEnd, state.tracks)
            }
            ID_CUES -> if (ID_CUES !in state.seekOffsets) state.seekOffsets[ID_CUES] = pos.toLong()
            ID_CLUSTER -> state.firstClusterOffset = pos.toLong()
        }
    }

    private fun loadMissingInfoScale(
        source: ByteRangeSource,
        seekOffsets: Map<Long, Long>,
        currentScale: Long,
    ): Long {
        if (currentScale != DEFAULT_TIMESTAMP_SCALE_NS) return currentScale
        val infoOff = seekOffsets[ID_INFO] ?: return currentScale
        val chunk = source.readRange(infoOff, SMALL_ELEMENT_BYTES) ?: return currentScale
        val elem = EbmlReader.readElementHeader(chunk, 0, chunk.size) ?: return currentScale
        if (elem.id != ID_INFO) return currentScale
        val end = EbmlReader.computeChildEnd(elem, chunk.size).coerceAtMost(chunk.size)
        return parseTimestampScale(chunk, elem.dataStart, end) ?: currentScale
    }

    private fun loadMissingTracks(
        source: ByteRangeSource,
        seekOffsets: Map<Long, Long>,
        tracks: MutableList<MkvSubTrackInfo>,
    ) {
        val tracksOff = seekOffsets[ID_TRACKS] ?: return
        val chunk = source.readRange(tracksOff, TRACKS_READ_BYTES) ?: return
        val elem = EbmlReader.readElementHeader(chunk, 0, chunk.size) ?: return
        if (elem.id != ID_TRACKS) return
        val end = EbmlReader.computeChildEnd(elem, chunk.size).coerceAtMost(chunk.size)
        parseTracks(chunk, elem.dataStart, end, tracks)
    }

    private fun parseSeekHead(
        data: ByteArray,
        start: Int,
        end: Int,
        segmentDataStart: Long,
        out: MutableMap<Long, Long>,
    ) {
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            if (id == ID_SEEK) parseSeekEntry(data, childStart, childEnd, segmentDataStart, out)
        }
    }

    private fun parseSeekEntry(
        data: ByteArray,
        start: Int,
        end: Int,
        segmentDataStart: Long,
        out: MutableMap<Long, Long>,
    ) {
        var seekId: Long? = null
        var seekPos: Long? = null
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            when (id) {
                ID_SEEK_ID -> seekId = EbmlReader.readUnsignedInt(data, childStart, childEnd)
                ID_SEEK_POSITION -> seekPos = EbmlReader.readUnsignedInt(data, childStart, childEnd)
            }
        }
        val id = seekId
        val pos = seekPos
        if (id != null && pos != null && id !in out) {
            out[id] = segmentDataStart + pos
        }
    }

    private fun parseTimestampScale(data: ByteArray, start: Int, end: Int): Long? {
        var scale: Long? = null
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            if (id == ID_TIMESTAMP_SCALE && scale == null) {
                scale = EbmlReader.readUnsignedInt(data, childStart, childEnd)
            }
        }
        return scale
    }

    private fun parseTracks(
        data: ByteArray,
        start: Int,
        end: Int,
        out: MutableList<MkvSubTrackInfo>,
    ) {
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            if (id == ID_TRACK_ENTRY) parseTrackEntry(data, childStart, childEnd)?.let { out += it }
        }
    }

    private fun parseTrackEntry(data: ByteArray, start: Int, end: Int): MkvSubTrackInfo? {
        val state = TrackEntryAccumulator()
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            applyTrackField(id, data, childStart, childEnd, state)
        }
        val trackNum = state.trackNumber ?: return null
        if (state.trackType != TRACK_TYPE_SUBTITLE || !isTextSubtitleCodec(state.codecId)) return null
        val lowerName = state.name.lowercase(Locale.ROOT)
        return MkvSubTrackInfo(
            trackNumber = trackNum,
            codecId = state.codecId,
            language = state.languageIetf.ifBlank { state.language },
            name = state.name,
            forced = state.flagForced || lowerName.contains("forced"),
            commentary = state.flagCommentary || lowerName.contains("commentary"),
        )
    }

    private fun applyTrackField(
        id: Long,
        data: ByteArray,
        start: Int,
        end: Int,
        state: TrackEntryAccumulator,
    ) {
        when (id) {
            ID_TRACK_NUMBER -> state.trackNumber = EbmlReader.readUnsignedInt(data, start, end)
            ID_TRACK_TYPE -> state.trackType = EbmlReader.readUnsignedInt(data, start, end)
            ID_CODEC_ID -> state.codecId = EbmlReader.readUtf8String(data, start, end)
            ID_LANGUAGE -> state.language = EbmlReader.readUtf8String(data, start, end)
            ID_LANGUAGE_IETF -> state.languageIetf = EbmlReader.readUtf8String(data, start, end)
            ID_TRACK_NAME -> state.name = EbmlReader.readUtf8String(data, start, end)
            ID_FLAG_FORCED -> state.flagForced = (EbmlReader.readUnsignedInt(data, start, end) ?: 0L) != 0L
            ID_FLAG_COMMENTARY -> state.flagCommentary = (EbmlReader.readUnsignedInt(data, start, end) ?: 0L) != 0L
        }
    }

    private fun parseCuesElement(
        source: ByteRangeSource,
        segment: SegmentRange,
        meta: MatroskaMetadata,
        cuesByTrack: MutableMap<Long, MutableList<SubtitleCue>>,
        clusterOffsets: MutableList<Long>,
    ) {
        val cuesOffset = meta.cuesOffset ?: return
        val probe = source.readRange(cuesOffset, SMALL_ELEMENT_BYTES) ?: return
        val hdr = EbmlReader.readElementHeader(probe, 0, probe.size) ?: return
        if (hdr.id != ID_CUES) return
        val totalLen = if (hdr.size > 0L) {
            minOf(hdr.dataStart.toLong() + hdr.size, MAX_CUES_READ_BYTES.toLong()).toInt()
        } else {
            probe.size
        }
        val bytes = if (totalLen <= probe.size) probe else (source.readRange(cuesOffset, totalLen) ?: probe)
        val end = minOf(EbmlReader.computeChildEnd(hdr, bytes.size), bytes.size)
        val cueCtx = CueReadContext(
            segmentDataStart = segment.dataStart,
            timestampScaleNs = meta.timestampScaleNs,
            subTrackSet = meta.subtitleTracks.map { it.trackNumber }.toSet(),
            cuesByTrack = cuesByTrack,
            clusterOffsets = clusterOffsets,
        )
        EbmlReader.forEachChild(bytes, hdr.dataStart, end) { id, childStart, childEnd ->
            if (id == ID_CUE_POINT) parseCuePoint(bytes, childStart, childEnd, cueCtx)
        }
    }

    private fun parseCuePoint(data: ByteArray, start: Int, end: Int, ctx: CueReadContext) {
        var cueTimeTicks: Long? = null
        val positions = mutableListOf<CuePositionEntry>()
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            when (id) {
                ID_CUE_TIME -> cueTimeTicks = EbmlReader.readUnsignedInt(data, childStart, childEnd)
                ID_CUE_TRACK_POSITIONS -> {
                    parseCueTrackPosition(data, childStart, childEnd)?.let { positions += it }
                }
            }
        }
        val ticks = cueTimeTicks ?: return
        recordCuePointPositions(ticks, positions, ctx)
    }

    private fun recordCuePointPositions(
        ticks: Long,
        positions: List<CuePositionEntry>,
        ctx: CueReadContext,
    ) {
        val startMs = ticksToMs(ticks, ctx.timestampScaleNs)
        for (entry in positions) {
            if (entry.clusterPosition != null) {
                ctx.clusterOffsets += ctx.segmentDataStart + entry.clusterPosition
            }
            val trackNum = entry.trackNumber
            if (trackNum != null && trackNum in ctx.subTrackSet) {
                val durMs = entry.durationTicks?.let { ticksToMs(it, ctx.timestampScaleNs) }
                    ?: DEFAULT_CUE_DURATION_MS
                ctx.cuesByTrack.getOrPut(trackNum) { mutableListOf() }.add(
                    SubtitleCue(startMs, startMs + durMs.coerceAtLeast(MIN_CUE_DURATION_MS)),
                )
            }
        }
    }

    private fun parseCueTrackPosition(data: ByteArray, start: Int, end: Int): CuePositionEntry? {
        var track: Long? = null
        var clusterPos: Long? = null
        var duration: Long? = null
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            when (id) {
                ID_CUE_TRACK -> track = EbmlReader.readUnsignedInt(data, childStart, childEnd)
                ID_CUE_CLUSTER_POSITION -> clusterPos = EbmlReader.readUnsignedInt(data, childStart, childEnd)
                ID_CUE_DURATION -> duration = EbmlReader.readUnsignedInt(data, childStart, childEnd)
            }
        }
        return if (track != null || clusterPos != null) CuePositionEntry(track, clusterPos, duration) else null
    }

    private fun sampleClustersForSubtitles(
        source: ByteRangeSource,
        segment: SegmentRange,
        meta: MatroskaMetadata,
        clusterOffsets: List<Long>,
        cuesByTrack: MutableMap<Long, MutableList<SubtitleCue>>,
    ) {
        val totalLength = source.totalLength
        val scanCtx = ClusterScanContext(
            timestampScaleNs = meta.timestampScaleNs,
            trackMap = meta.subtitleTracks.associateBy { it.trackNumber },
            cuesByTrack = cuesByTrack,
        )
        if (source is LocalFileRangeSource && totalLength != null && totalLength <= FULL_SCAN_LOCAL_MAX_BYTES) {
            val startOff = meta.firstClusterOffset ?: segment.dataStart
            scanSequentialLocalFile(source, startOff, totalLength, scanCtx)
            return
        }
        val baseOffset = meta.firstClusterOffset ?: segment.dataStart
        val windows = selectClusterSampleOffsets(clusterOffsets, baseOffset, totalLength, source)
        val chunkBytes = if (source is LocalFileRangeSource) LOCAL_SAMPLE_WINDOW_BYTES else HTTP_SAMPLE_WINDOW_BYTES
        for (offset in windows) {
            if (source.isCancelled()) return
            val chunk = source.readRange(offset, chunkBytes) ?: continue
            scanClustersInBuffer(chunk, scanCtx)
        }
    }

    private fun scanSequentialLocalFile(
        source: ByteRangeSource,
        startOffset: Long,
        totalLength: Long,
        ctx: ClusterScanContext,
    ) {
        var offset = startOffset
        while (offset < totalLength && !source.isCancelled()) {
            val chunk = source.readRange(offset, LOCAL_FULL_SCAN_CHUNK_BYTES)
            if (chunk == null || chunk.isEmpty()) break
            val consumed = scanClustersInBuffer(chunk, ctx)
            offset += if (consumed > 0) consumed.toLong() else chunk.size.toLong()
        }
    }

    private fun selectClusterSampleOffsets(
        clusterOffsets: List<Long>,
        firstClusterOffset: Long,
        totalLength: Long?,
        source: ByteRangeSource,
    ): List<Long> {
        val targetCount = if (source is LocalFileRangeSource) LOCAL_SAMPLE_WINDOWS else HTTP_SAMPLE_WINDOWS
        val unique = clusterOffsets.distinct().sorted()
        if (unique.size >= MIN_UNIQUE_CLUSTERS_FOR_SAMPLING) {
            return pickEvenlySpaced(unique, targetCount)
        }
        val fileLen = totalLength ?: return listOf(firstClusterOffset)
        val span = (fileLen - firstClusterOffset).coerceAtLeast(1L)
        val count = targetCount.coerceAtMost(((span / MIN_WINDOW_SPACING_BYTES) + 1L).toInt().coerceAtLeast(1))
        val offsets = ArrayList<Long>(count)
        for (index in 0 until count) {
            val frac = if (count == 1) 0.0 else index.toDouble() / count.toDouble()
            offsets += firstClusterOffset + (span * frac).toLong()
        }
        return offsets
    }

    private fun scanClustersInBuffer(data: ByteArray, ctx: ClusterScanContext): Int {
        var pos = findNextClusterMarker(data, 0)
        var lastCompletedEnd = 0
        while (pos in 0 until data.size) {
            val cluster = EbmlReader.readElementHeader(data, pos, data.size)
            if (cluster == null || cluster.id != ID_CLUSTER) {
                pos = findNextClusterMarker(data, pos + 1)
            } else {
                val fitsInBuffer = cluster.size > 0L &&
                    cluster.dataStart.toLong() + cluster.size <= data.size.toLong()
                val clusterEnd = if (fitsInBuffer) (cluster.dataStart.toLong() + cluster.size).toInt() else data.size
                parseClusterChildren(data, cluster.dataStart, clusterEnd, ctx)
                if (fitsInBuffer) {
                    lastCompletedEnd = clusterEnd
                    pos = clusterEnd
                } else {
                    pos = data.size
                }
            }
        }
        return lastCompletedEnd
    }

    private fun parseClusterChildren(data: ByteArray, start: Int, end: Int, ctx: ClusterScanContext) {
        var clusterTimeTicks = 0L
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            when (id) {
                ID_CLUSTER_TIMESTAMP -> {
                    clusterTimeTicks = EbmlReader.readUnsignedInt(data, childStart, childEnd) ?: clusterTimeTicks
                }
                ID_SIMPLE_BLOCK -> {
                    parseSubtitleBlock(data, childStart, childEnd, clusterTimeTicks, null, ctx)
                }
                ID_BLOCK_GROUP -> {
                    parseBlockGroup(data, childStart, childEnd, clusterTimeTicks, ctx)
                }
            }
        }
    }

    private fun parseBlockGroup(
        data: ByteArray,
        start: Int,
        end: Int,
        clusterTimeTicks: Long,
        ctx: ClusterScanContext,
    ) {
        var blockStart = -1
        var blockEnd = -1
        var durationTicks: Long? = null
        EbmlReader.forEachChild(data, start, end) { id, childStart, childEnd ->
            when (id) {
                ID_BLOCK -> {
                    blockStart = childStart
                    blockEnd = childEnd
                }
                ID_BLOCK_DURATION -> durationTicks = EbmlReader.readUnsignedInt(data, childStart, childEnd)
            }
        }
        if (blockStart >= 0 && blockEnd > blockStart) {
            parseSubtitleBlock(data, blockStart, blockEnd, clusterTimeTicks, durationTicks, ctx)
        }
    }

    private fun parseSubtitleBlock(
        data: ByteArray,
        start: Int,
        end: Int,
        clusterTimeTicks: Long,
        durationTicks: Long?,
        ctx: ClusterScanContext,
    ) {
        val trackVint = EbmlReader.readVintValue(data, start, end) ?: return
        val trackInfo = ctx.trackMap[trackVint.value] ?: return
        val headerEnd = start + trackVint.byteLength + BLOCK_HEADER_EXTRA_BYTES
        if (headerEnd > end) return
        val relHi = data[start + trackVint.byteLength].toInt()
        val relLo = data[start + trackVint.byteLength + 1].toInt() and BYTE_MASK
        val relTime = (relHi shl BITS_PER_BYTE) or relLo
        val payload = EbmlReader.readUtf8String(data, headerEnd, end)
        if (!isDialogueBlockPayload(trackInfo.codecId, payload)) return
        val startMs = ticksToMs(clusterTimeTicks + relTime.toLong(), ctx.timestampScaleNs)
        val durMs = durationTicks?.let { ticksToMs(it, ctx.timestampScaleNs) } ?: DEFAULT_CUE_DURATION_MS
        if (startMs >= 0L && durMs >= MIN_CUE_DURATION_MS) {
            ctx.cuesByTrack.getOrPut(trackInfo.trackNumber) { mutableListOf() }.add(
                SubtitleCue(startMs, startMs + durMs),
            )
        }
    }

    private fun isDialogueBlockPayload(codecId: String, payload: String): Boolean {
        if (payload.isBlank()) return false
        val upper = codecId.uppercase(Locale.ROOT)
        return if (upper.contains("ASS") || upper.contains("SSA")) {
            isDialogueAssBlockPayload(payload)
        } else {
            payload.any { it.isLetterOrDigit() }
        }
    }

    private fun isDialogueAssBlockPayload(payload: String): Boolean {
        val fields = payload.split(',', limit = MKV_ASS_BLOCK_FIELDS)
        if (fields.size < MKV_ASS_BLOCK_FIELDS) return payload.any { it.isLetterOrDigit() }
        val style = fields[MKV_ASS_STYLE_INDEX].trim()
        val text = fields[MKV_ASS_TEXT_INDEX]
        val excluded = SubtitleCueParser.isNonDialogueAssStyle(style) ||
            ASS_DRAWING_REGEX.containsMatchIn(text) ||
            ASS_SIGN_REGEX.containsMatchIn(text)
        if (excluded) return false
        val clean = ASS_TAG_REGEX.replace(text, " ").replace("\\N", " ").replace("\\n", " ")
        return clean.any { it.isLetterOrDigit() }
    }

    private fun findNextClusterMarker(data: ByteArray, from: Int): Int {
        val limit = data.size - CLUSTER_MARKER_LEN
        var i = from.coerceAtLeast(0)
        while (i <= limit) {
            if (data[i] == CLUSTER_B0 &&
                data[i + 1] == CLUSTER_B1 &&
                data[i + 2] == CLUSTER_B2 &&
                data[i + CLUSTER_BYTE_3_OFFSET] == CLUSTER_B3
            ) {
                return i
            }
            i++
        }
        return -1
    }

    private fun isTextSubtitleCodec(codecId: String): Boolean {
        val upper = codecId.uppercase(Locale.ROOT)
        return upper.startsWith("S_TEXT/") || upper == "S_ASS" || upper == "S_SSA" || upper == "S_UTF8"
    }

    private fun pickEvenlySpaced(sorted: List<Long>, count: Int): List<Long> {
        if (sorted.size <= count) return sorted
        val out = ArrayList<Long>(count)
        for (i in 0 until count) {
            val idx = ((i.toLong() * (sorted.size - 1).toLong()) / (count - 1).toLong()).toInt()
            val candidate = sorted[idx]
            if (out.isEmpty() || out.last() != candidate) out += candidate
        }
        return out
    }

    private fun ticksToMs(ticks: Long, timestampScaleNs: Long): Long {
        return (ticks * timestampScaleNs) / NS_PER_MS
    }

    private data class SegmentRange(val dataStart: Long, val dataSize: Long)
    private data class CuePositionEntry(val trackNumber: Long?, val clusterPosition: Long?, val durationTicks: Long?)
    private data class MkvSubTrackInfo(
        val trackNumber: Long,
        val codecId: String,
        val language: String,
        val name: String,
        val forced: Boolean,
        val commentary: Boolean,
    )
    private data class MatroskaMetadata(
        val timestampScaleNs: Long,
        val subtitleTracks: List<MkvSubTrackInfo>,
        val cuesOffset: Long?,
        val firstClusterOffset: Long?,
    )
    private class HeaderScanState {
        val seekOffsets = mutableMapOf<Long, Long>()
        var timestampScale = DEFAULT_TIMESTAMP_SCALE_NS
        var infoParsed = false
        val tracks = mutableListOf<MkvSubTrackInfo>()
        var firstClusterOffset: Long? = null
    }
    private data class CueReadContext(
        val segmentDataStart: Long,
        val timestampScaleNs: Long,
        val subTrackSet: Set<Long>,
        val cuesByTrack: MutableMap<Long, MutableList<SubtitleCue>>,
        val clusterOffsets: MutableList<Long>,
    )
    private data class ClusterScanContext(
        val timestampScaleNs: Long,
        val trackMap: Map<Long, MkvSubTrackInfo>,
        val cuesByTrack: MutableMap<Long, MutableList<SubtitleCue>>,
    )
    private class TrackEntryAccumulator(
        var trackNumber: Long? = null,
        var trackType: Long? = null,
        var codecId: String = "",
        var language: String = "",
        var languageIetf: String = "",
        var name: String = "",
        var flagForced: Boolean = false,
        var flagCommentary: Boolean = false,
    )
}

private const val ID_EBML = 0x1A45DFA3L
private const val ID_SEGMENT = 0x18538067L
private const val ID_SEEK_HEAD = 0x114D9B74L
private const val ID_SEEK = 0x4DBBL
private const val ID_SEEK_ID = 0x53ABL
private const val ID_SEEK_POSITION = 0x53ACL
private const val ID_INFO = 0x1549A966L
private const val ID_TIMESTAMP_SCALE = 0x2AD7B1L
private const val ID_TRACKS = 0x1654AE6BL
private const val ID_TRACK_ENTRY = 0xAEL
private const val ID_TRACK_NUMBER = 0xD7L
private const val ID_TRACK_TYPE = 0x83L
private const val ID_CODEC_ID = 0x86L
private const val ID_LANGUAGE = 0x22B59CL
private const val ID_LANGUAGE_IETF = 0x22B59DL
private const val ID_TRACK_NAME = 0x536EL
private const val ID_FLAG_FORCED = 0x55AAL
private const val ID_FLAG_COMMENTARY = 0x55BCL
private const val ID_CUES = 0x1C53BB6BL
private const val ID_CUE_POINT = 0xBBL
private const val ID_CUE_TIME = 0xB3L
private const val ID_CUE_TRACK_POSITIONS = 0xB7L
private const val ID_CUE_TRACK = 0xF7L
private const val ID_CUE_CLUSTER_POSITION = 0xF1L
private const val ID_CUE_DURATION = 0xB2L
private const val ID_CLUSTER = 0x1F43B675L
private const val ID_CLUSTER_TIMESTAMP = 0xE7L
private const val ID_SIMPLE_BLOCK = 0xA3L
private const val ID_BLOCK_GROUP = 0xA0L
private const val ID_BLOCK = 0xA1L
private const val ID_BLOCK_DURATION = 0x9BL

private const val CLUSTER_B0 = 0x1F.toByte()
private const val CLUSTER_B1 = 0x43.toByte()
private const val CLUSTER_B2 = 0xB6.toByte()
private const val CLUSTER_B3 = 0x75.toByte()
private const val CLUSTER_BYTE_3_OFFSET = 3
private const val CLUSTER_MARKER_LEN = 4

private const val TRACK_TYPE_SUBTITLE = 17L
private const val DEFAULT_TIMESTAMP_SCALE_NS = 1_000_000L
private const val NS_PER_MS = 1_000_000L
private const val INITIAL_HEADER_BYTES = 512 * 1024
private const val SMALL_ELEMENT_BYTES = 64 * 1024
private const val TRACKS_READ_BYTES = 512 * 1024
private const val MAX_CUES_READ_BYTES = 4 * 1024 * 1024
private const val FULL_SCAN_LOCAL_MAX_BYTES = 32L * 1024L * 1024L
private const val LOCAL_FULL_SCAN_CHUNK_BYTES = 2 * 1024 * 1024
private const val LOCAL_SAMPLE_WINDOW_BYTES = 1024 * 1024
private const val HTTP_SAMPLE_WINDOW_BYTES = 512 * 1024
private const val LOCAL_SAMPLE_WINDOWS = 36
private const val HTTP_SAMPLE_WINDOWS = 12
private const val MIN_CUE_POINTS = 20
private const val MIN_UNIQUE_CLUSTERS_FOR_SAMPLING = 6
private const val MIN_WINDOW_SPACING_BYTES = 512L * 1024L
private const val DEFAULT_CUE_DURATION_MS = 1500L
private const val MIN_CUE_DURATION_MS = 180L
private const val BLOCK_HEADER_EXTRA_BYTES = 3
private const val MKV_ASS_BLOCK_FIELDS = 9
private const val MKV_ASS_STYLE_INDEX = 2
private const val MKV_ASS_TEXT_INDEX = 8
private const val BITS_PER_BYTE = 8
private const val BYTE_MASK = 0xFF
private val ASS_TAG_REGEX = Regex("""\{[^}]*\}""")
private val ASS_DRAWING_REGEX = Regex("""\\p[1-9]""")
private val ASS_SIGN_REGEX = Regex("""\\(?:pos|move|org|clip|iclip)\(""")
