package app.mpvnova.player

private val H264_HIGH_PROFILE_IDS = setOf(
    100,
    110,
    122,
    244,
    44,
    83,
    86,
    118,
    128,
    138,
    139,
    134,
    135,
)
private const val H264_NAL_TYPE_MASK = 0x1F
private const val H264_NAL_TYPE_SPS = 7

internal data class H264SpsCharacteristics(
    val isTenBit: Boolean = false,
    val isInterlaced: Boolean = false,
)

internal fun h264CsdCharacteristics(csd: ByteArray): H264SpsCharacteristics {
    if (csd.isEmpty())
        return H264SpsCharacteristics()
    return h264NalUnits(csd)
        .mapNotNull(::parseH264SpsCharacteristics)
        .fold(H264SpsCharacteristics()) { acc, info ->
            H264SpsCharacteristics(
                isTenBit = acc.isTenBit || info.isTenBit,
                isInterlaced = acc.isInterlaced || info.isInterlaced,
            )
        }
}

internal fun h264CsdIndicatesTenBit(csd: ByteArray): Boolean =
    h264CsdCharacteristics(csd).isTenBit

internal fun h264CsdIndicatesInterlaced(csd: ByteArray): Boolean =
    h264CsdCharacteristics(csd).isInterlaced

private fun h264NalUnits(data: ByteArray): Sequence<ByteArray> {
    return when {
        data.indices.any { data.annexBStartCodeLengthAt(it) > 0 } -> annexBNalUnits(data)
        data.size > AVC_CONFIG_HEADER_SIZE &&
            data[0].toInt() == AVC_CONFIG_VERSION -> avcConfigSpsNalUnits(data)
        else -> sequenceOf(data)
    }
}

private fun annexBNalUnits(data: ByteArray): Sequence<ByteArray> = sequence {
    var start = data.nextAnnexBStartCode(0)
    while (start >= 0) {
        val nalStart = start + data.annexBStartCodeLengthAt(start)
        val next = data.nextAnnexBStartCode(nalStart)
        val nalEnd = if (next >= 0) next else data.size
        if (nalEnd > nalStart)
            yield(data.copyOfRange(nalStart, nalEnd))
        start = next
    }
}

private fun ByteArray.nextAnnexBStartCode(from: Int): Int {
    var index = from.coerceAtLeast(0)
    while (index < size) {
        if (annexBStartCodeLengthAt(index) > 0)
            return index
        index++
    }
    return -1
}

private fun ByteArray.annexBStartCodeLengthAt(index: Int): Int = when {
    matchesBytesAt(index, ANNEX_B_THREE_BYTE_START_CODE) -> ANNEX_B_THREE_BYTE_START_CODE.size
    matchesBytesAt(index, ANNEX_B_FOUR_BYTE_START_CODE) -> ANNEX_B_FOUR_BYTE_START_CODE.size
    else -> 0
}

private fun ByteArray.matchesBytesAt(index: Int, expected: ByteArray): Boolean =
    index + expected.size <= size &&
        expected.indices.all { expectedIndex -> this[index + expectedIndex] == expected[expectedIndex] }

private fun avcConfigSpsNalUnits(data: ByteArray): Sequence<ByteArray> = sequence {
    var offset = AVC_CONFIG_HEADER_SIZE
    val sequenceParameterSetCount = data[offset++].toInt() and AVC_CONFIG_SPS_COUNT_MASK
    repeat(sequenceParameterSetCount) {
        if (offset + AVC_CONFIG_NAL_LENGTH_BYTES > data.size)
            return@sequence
        val length = data.readUnsignedShort(offset)
        offset += AVC_CONFIG_NAL_LENGTH_BYTES
        if (length <= 0 || offset + length > data.size)
            return@sequence
        yield(data.copyOfRange(offset, offset + length))
        offset += length
    }
}

private fun ByteArray.readUnsignedShort(offset: Int): Int =
    ((this[offset].toInt() and BYTE_MASK) shl Byte.SIZE_BITS) or
        (this[offset + 1].toInt() and BYTE_MASK)

@Suppress("ReturnCount", "CyclomaticComplexMethod")
private fun parseH264SpsCharacteristics(nal: ByteArray): H264SpsCharacteristics? {
    if (nal.isEmpty() || (nal[0].toInt() and H264_NAL_TYPE_MASK) != H264_NAL_TYPE_SPS)
        return null
    val rbsp = nal.copyOfRange(1, nal.size).removeEmulationPreventionBytes()
    val bits = BitReader(rbsp)
    val profileIdc = bits.readBits(Byte.SIZE_BITS) ?: return null
    if (!bits.skipBits(Byte.SIZE_BITS) || !bits.skipBits(Byte.SIZE_BITS))
        return null
    bits.readUnsignedExpGolomb() ?: return null

    var isTenBit = false
    if (profileIdc in H264_HIGH_PROFILE_IDS) {
        val chromaFormatIdc = bits.readUnsignedExpGolomb() ?: return null
        if (chromaFormatIdc == H264_CHROMA_FORMAT_444 && !bits.skipBits(1))
            return null
        val bitDepthLumaMinus8 = bits.readUnsignedExpGolomb() ?: return null
        val bitDepthChromaMinus8 = bits.readUnsignedExpGolomb() ?: return null
        isTenBit = bitDepthLumaMinus8 > 0 || bitDepthChromaMinus8 > 0
        if (!bits.skipBits(1)) return H264SpsCharacteristics(isTenBit = isTenBit)
        val seqScalingMatrixPresent = bits.readBits(1) ?: return H264SpsCharacteristics(isTenBit = isTenBit)
        if (seqScalingMatrixPresent == 1 && !bits.skipH264ScalingMatrix(chromaFormatIdc)) {
            return H264SpsCharacteristics(isTenBit = isTenBit)
        }
    }

    val isInterlaced = bits.readH264InterlacedFlag() == true
    return H264SpsCharacteristics(isTenBit = isTenBit, isInterlaced = isInterlaced)
}

@Suppress("ReturnCount")
private fun BitReader.readH264InterlacedFlag(): Boolean? {
    readUnsignedExpGolomb() ?: return null // log2_max_frame_num_minus4
    if (!skipH264PicOrderCnt()) return null
    readUnsignedExpGolomb() ?: return null // max_num_ref_frames
    if (!skipBits(1)) return null // gaps_in_frame_num_value_allowed_flag
    readUnsignedExpGolomb() ?: return null // pic_width_in_mbs_minus1
    readUnsignedExpGolomb() ?: return null // pic_height_in_map_units_minus1
    val frameMbsOnlyFlag = readBits(1) ?: return null
    return frameMbsOnlyFlag == 0
}

@Suppress("ReturnCount")
private fun BitReader.skipH264PicOrderCnt(): Boolean {
    return when (readUnsignedExpGolomb() ?: return false) {
        0 -> readUnsignedExpGolomb() != null // log2_max_pic_order_cnt_lsb_minus4
        1 -> skipH264PicOrderCntType1()
        else -> true
    }
}

@Suppress("ReturnCount")
private fun BitReader.skipH264PicOrderCntType1(): Boolean {
    if (!skipBits(1)) return false // delta_pic_order_always_zero_flag
    readSignedExpGolomb() ?: return false // offset_for_non_ref_pic
    readSignedExpGolomb() ?: return false // offset_for_top_to_bottom_field
    val cycleLength = readUnsignedExpGolomb() ?: return false
    if (cycleLength > H264_MAX_POC_CYCLE_LENGTH) return false
    repeat(cycleLength) {
        readSignedExpGolomb() ?: return false
    }
    return true
}

@Suppress("ReturnCount")
private fun BitReader.skipH264ScalingMatrix(chromaFormatIdc: Int): Boolean {
    val count = if (chromaFormatIdc != H264_CHROMA_FORMAT_444) {
        H264_SCALING_LIST_COUNT_420
    } else {
        H264_SCALING_LIST_COUNT_444
    }
    for (index in 0 until count) {
        val present = readBits(1) ?: return false
        if (present == 1) {
            val size = if (index < H264_SCALING_LIST_4X4_COUNT) {
                H264_SCALING_LIST_4X4_SIZE
            } else {
                H264_SCALING_LIST_8X8_SIZE
            }
            if (!skipH264ScalingList(size)) return false
        }
    }
    return true
}

private fun BitReader.skipH264ScalingList(size: Int): Boolean {
    var lastScale = H264_SCALING_LIST_INITIAL
    var nextScale = H264_SCALING_LIST_INITIAL
    repeat(size) {
        if (nextScale != 0) {
            val delta = readSignedExpGolomb() ?: return false
            nextScale = (lastScale + delta + H264_SCALING_LIST_MODULO) % H264_SCALING_LIST_MODULO
        }
        lastScale = if (nextScale == 0) lastScale else nextScale
    }
    return true
}

private fun ByteArray.removeEmulationPreventionBytes(): ByteArray {
    val output = ArrayList<Byte>(size)
    var zeroCount = 0
    for (byte in this) {
        if (zeroCount >= 2 && byte == EMULATION_PREVENTION_BYTE) {
            zeroCount = 0
            continue
        }
        output.add(byte)
        zeroCount = if (byte == 0.toByte()) zeroCount + 1 else 0
    }
    return output.toByteArray()
}

private class BitReader(private val data: ByteArray) {
    private var bitOffset = 0

    fun readBits(count: Int): Int? {
        if (count < 0 || bitOffset + count > data.size * Byte.SIZE_BITS)
            return null
        var value = 0
        repeat(count) {
            val byteIndex = bitOffset / Byte.SIZE_BITS
            val bitIndex = BIT_INDEX_MSB - (bitOffset % Byte.SIZE_BITS)
            value = (value shl 1) or ((data[byteIndex].toInt() shr bitIndex) and 1)
            bitOffset++
        }
        return value
    }

    fun skipBits(count: Int): Boolean = readBits(count) != null

    @Suppress("ReturnCount")
    fun readUnsignedExpGolomb(): Int? {
        var leadingZeroBits = 0
        while (true) {
            val bit = readBits(1) ?: return null
            if (bit == 1)
                break
            leadingZeroBits++
            if (leadingZeroBits > MAX_EXP_GOLOMB_LEADING_ZEROES)
                return null
        }
        val suffix = if (leadingZeroBits == 0) 0 else readBits(leadingZeroBits) ?: return null
        return ((1 shl leadingZeroBits) - 1) + suffix
    }

    fun readSignedExpGolomb(): Int? {
        val codeNum = readUnsignedExpGolomb() ?: return null
        return if ((codeNum and 1) == 1) (codeNum + 1) ushr 1 else -(codeNum ushr 1)
    }
}

private const val AVC_CONFIG_VERSION = 1
private const val AVC_CONFIG_HEADER_SIZE = 5
private const val AVC_CONFIG_NAL_LENGTH_BYTES = 2
private const val AVC_CONFIG_SPS_COUNT_MASK = 0x1F
private val ANNEX_B_THREE_BYTE_START_CODE = byteArrayOf(0, 0, 1)
private val ANNEX_B_FOUR_BYTE_START_CODE = byteArrayOf(0, 0, 0, 1)
private const val H264_CHROMA_FORMAT_444 = 3
private const val H264_MAX_POC_CYCLE_LENGTH = 256
private const val H264_SCALING_LIST_COUNT_420 = 8
private const val H264_SCALING_LIST_COUNT_444 = 12
private const val H264_SCALING_LIST_4X4_COUNT = 6
private const val H264_SCALING_LIST_4X4_SIZE = 16
private const val H264_SCALING_LIST_8X8_SIZE = 64
private const val H264_SCALING_LIST_INITIAL = 8
private const val H264_SCALING_LIST_MODULO = 256
private const val BYTE_MASK = 0xFF
private const val BIT_INDEX_MSB = 7
private const val MAX_EXP_GOLOMB_LEADING_ZEROES = 30
private const val EMULATION_PREVENTION_BYTE = 0x03.toByte()
