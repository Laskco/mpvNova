package app.mpvnova.player.autosync

internal data class EbmlElement(
    val id: Long,
    val dataStart: Int,
    val size: Long,
)

internal data class VintResult(
    val value: Long,
    val byteLength: Int,
)

internal object EbmlReader {
    inline fun forEachChild(
        data: ByteArray,
        start: Int,
        end: Int,
        visitor: (id: Long, dataStart: Int, childEnd: Int) -> Unit,
    ) {
        var pos = start
        while (pos < end) {
            val child = readElementHeader(data, pos, end)
            val childEnd = if (child != null) computeChildEnd(child, end) else -1
            if (child == null || childEnd > end || childEnd <= pos) {
                pos = end
            } else {
                visitor(child.id, child.dataStart, childEnd)
                pos = childEnd
            }
        }
    }

    fun computeChildEnd(elem: EbmlElement, limit: Int): Int {
        if (elem.size < 0L) return limit
        val endLong = elem.dataStart.toLong() + elem.size
        return if (endLong > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else endLong.toInt()
    }

    fun readElementHeader(data: ByteArray, offset: Int, limit: Int): EbmlElement? {
        if (offset >= limit) return null
        val idRes = readElementId(data, offset, limit) ?: return null
        val sizeOffset = offset + idRes.byteLength
        val sizeRes = readVintValue(data, sizeOffset, limit) ?: return null
        return EbmlElement(
            id = idRes.value,
            dataStart = sizeOffset + sizeRes.byteLength,
            size = sizeRes.value,
        )
    }

    fun readElementId(data: ByteArray, offset: Int, limit: Int): VintResult? {
        if (offset >= limit) return null
        val first = data[offset].toInt() and BYTE_MASK
        val len = vintLength(first)
        if (len !in 1..MAX_ELEMENT_ID_BYTES || offset + len > limit) return null
        var value = first.toLong()
        for (i in 1 until len) {
            value = (value shl BITS_PER_BYTE) or (data[offset + i].toInt() and BYTE_MASK).toLong()
        }
        return VintResult(value, len)
    }

    fun readVintValue(data: ByteArray, offset: Int, limit: Int): VintResult? {
        if (offset >= limit) return null
        val first = data[offset].toInt() and BYTE_MASK
        val len = vintLength(first)
        if (len !in 1..MAX_VINT_BYTES || offset + len > limit) return null
        val mask = (1 shl (BITS_PER_BYTE - len)) - 1
        var value = (first and mask).toLong()
        for (i in 1 until len) {
            value = (value shl BITS_PER_BYTE) or (data[offset + i].toInt() and BYTE_MASK).toLong()
        }
        val unknownSentinel = if (len == MAX_VINT_BYTES) UNKNOWN_VINT_8 else (1L shl (SEVEN_BITS * len)) - 1L
        return VintResult(if (value == unknownSentinel) -1L else value, len)
    }

    fun readUnsignedInt(data: ByteArray, start: Int, end: Int): Long? {
        val len = end - start
        if (len !in 1..MAX_VINT_BYTES || end > data.size) return null
        var value = 0L
        for (i in start until end) {
            value = (value shl BITS_PER_BYTE) or (data[i].toInt() and BYTE_MASK).toLong()
        }
        return value
    }

    fun readUtf8String(data: ByteArray, start: Int, end: Int): String {
        if (start >= end || end > data.size) return ""
        var actualEnd = end
        while (actualEnd > start && data[actualEnd - 1] == 0.toByte()) actualEnd--
        return String(data, start, actualEnd - start, Charsets.UTF_8)
    }

    private fun vintLength(firstByte: Int): Int {
        if (firstByte == 0) return -1
        var mask = TOP_BIT_MASK
        for (len in 1..MAX_VINT_BYTES) {
            if ((firstByte and mask) != 0) return len
            mask = mask shr 1
        }
        return -1
    }
}

private const val MAX_ELEMENT_ID_BYTES = 4
private const val MAX_VINT_BYTES = 8
private const val BITS_PER_BYTE = 8
private const val SEVEN_BITS = 7
private const val BYTE_MASK = 0xFF
private const val TOP_BIT_MASK = 0x80
private const val UNKNOWN_VINT_8 = 0x00FFFFFFFFFFFFFFL
