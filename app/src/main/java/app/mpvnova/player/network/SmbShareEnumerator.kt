package app.mpvnova.player.network

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.NamedPipe
import com.hierynomus.smbj.share.PipeShare
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumSet

private const val DCERPC_VERSION = 5
private const val DCERPC_MINOR = 0
private const val PDU_TYPE_REQUEST = 0
private const val PDU_TYPE_RESPONSE = 2
private const val PDU_TYPE_BIND = 11
private const val PDU_TYPE_BIND_ACK = 12
private const val PFC_FIRST_FRAG = 0x01
private const val PFC_LAST_FRAG = 0x02
private const val PDU_HEADER_LEN = 24
private const val BIND_FRAG_LEN = 72
private const val MAX_FRAG_SIZE = 4280
private const val OPNUM_NETR_SHARE_ENUM = 15
private const val SHARE_TYPE_MASK = 0xFFFF
private const val SHARE_TYPE_DISKTREE = 0
private const val RESPONSE_BUFFER_SIZE = 65_536
private const val MAX_STUB_BYTES = 1024 * 1024
private const val MAX_SHARES_GUARD = 1024
private const val PTR_SERVER = 0x00020000
private const val PTR_CONTAINER = 0x00020004
private const val PTR_RESUME = 0x00020008
private const val ALIGN_BYTES = 4
private const val ALIGN_MASK = 3
private const val BYTE_MASK = 0xFF
private const val DATA_REP_LITTLE_ENDIAN = 0x00000010
private const val SRVSVC_VERSION: Short = 3
private const val SHIFT_8 = 8
private const val SHIFT_16 = 16
private const val SHIFT_24 = 24

// srvsvc UUID: 4b324fc8-1670-01d3-1278-5a47bf6ee188 (v3.0)
private val SRVSVC_UUID = byteArrayOf(
    0xC8.toByte(), 0x4F, 0x32, 0x4B,
    0x70, 0x16, 0xD3.toByte(), 0x01,
    0x12, 0x78, 0x5A, 0x47,
    0xBF.toByte(), 0x6E, 0xE1.toByte(), 0x88.toByte(),
)

// NDR32 transfer syntax: 8a885d04-1ceb-11c9-9fe8-08002b104860 (v2.0)
private val NDR32_UUID = byteArrayOf(
    0x04, 0x5D, 0x88.toByte(), 0x8A.toByte(),
    0xEB.toByte(), 0x1C, 0xC9.toByte(), 0x11,
    0x9F.toByte(), 0xE8.toByte(), 0x08, 0x00,
    0x2B, 0x10, 0x48, 0x60,
)

internal object SmbShareEnumerator {
    fun listDiskShares(session: Session, host: String): List<String> {
        val ipc = session.connectShare("IPC$") as? PipeShare
            ?: throw IOException("Server did not expose IPC$ pipe share")
        ipc.use { pipeShare ->
            val pipe = pipeShare.open(
                "srvsvc",
                SMB2ImpersonationLevel.Impersonation,
                EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
            pipe.use { namedPipe ->
                val bindResp = namedPipe.transact(buildBindPdu())
                if (bindResp.size < PDU_HEADER_LEN || (bindResp[2].toInt() and BYTE_MASK) != PDU_TYPE_BIND_ACK) {
                    throw IOException("SMB srvsvc DCE/RPC bind failed")
                }
                val stub = readReassembledStub(namedPipe, buildNetShareEnumRequest(host))
                return parseNetShareEnumStub(stub)
            }
        }
    }

    private fun readReassembledStub(
        pipe: NamedPipe,
        request: ByteArray,
    ): ByteArray {
        val assembled = ByteArrayOutputStream()
        val pending = ByteArrayOutputStream()
        pending.write(pipe.transact(request))
        val readBuf = ByteArray(RESPONSE_BUFFER_SIZE)
        var done = false
        while (!done) {
            val fragment = readNextResponseFragment(pipe, pending, readBuf)
            val stubLen = (fragment.fragLen - fragment.authLen - PDU_HEADER_LEN).coerceAtLeast(0)
            if (assembled.size() + stubLen > MAX_STUB_BYTES) {
                throw IOException("DCE/RPC share enumeration response too large")
            }
            if (stubLen > 0) {
                assembled.write(fragment.data, PDU_HEADER_LEN, stubLen)
            }
            done = (fragment.flags and PFC_LAST_FRAG) != 0
        }
        return assembled.toByteArray()
    }

    private data class RpcFragment(
        val data: ByteArray,
        val flags: Int,
        val fragLen: Int,
        val authLen: Int,
    )

    private fun readNextResponseFragment(
        pipe: NamedPipe,
        pending: ByteArrayOutputStream,
        readBuf: ByteArray,
    ): RpcFragment {
        readUntilBuffered(pipe, pending, readBuf, PDU_HEADER_LEN)
        val header = pending.toByteArray()
        val pduType = header[2].toInt() and BYTE_MASK
        val fragLen = (header[8].toInt() and BYTE_MASK) or ((header[9].toInt() and BYTE_MASK) shl SHIFT_8)
        if (pduType != PDU_TYPE_RESPONSE || fragLen < PDU_HEADER_LEN) {
            throw IOException("Invalid DCE/RPC response PDU: type=$pduType fragLen=$fragLen")
        }
        readUntilBuffered(pipe, pending, readBuf, fragLen)
        val data = pending.toByteArray()
        val flags = data[3].toInt() and BYTE_MASK
        val authLen = (data[10].toInt() and BYTE_MASK) or ((data[11].toInt() and BYTE_MASK) shl SHIFT_8)
        pending.reset()
        if (data.size > fragLen) {
            pending.write(data, fragLen, data.size - fragLen)
        }
        return RpcFragment(data = data, flags = flags, fragLen = fragLen, authLen = authLen)
    }

    private fun readUntilBuffered(
        pipe: NamedPipe,
        pending: ByteArrayOutputStream,
        readBuf: ByteArray,
        minBytes: Int,
    ) {
        while (pending.size() < minBytes) {
            val n = pipe.read(readBuf)
            if (n <= 0) throw IOException("Truncated DCE/RPC response fragment")
            pending.write(readBuf, 0, n)
        }
    }

    private fun buildBindPdu(): ByteArray {
        val bb = ByteBuffer.allocate(BIND_FRAG_LEN).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(DCERPC_VERSION.toByte())
        bb.put(DCERPC_MINOR.toByte())
        bb.put(PDU_TYPE_BIND.toByte())
        bb.put((PFC_FIRST_FRAG or PFC_LAST_FRAG).toByte())
        bb.putInt(DATA_REP_LITTLE_ENDIAN)
        bb.putShort(BIND_FRAG_LEN.toShort())
        bb.putShort(0)
        bb.putInt(1)
        bb.putShort(MAX_FRAG_SIZE.toShort())
        bb.putShort(MAX_FRAG_SIZE.toShort())
        bb.putInt(0)
        bb.put(1)
        bb.put(0)
        bb.putShort(0)
        bb.putShort(0)
        bb.put(1)
        bb.put(0)
        bb.put(SRVSVC_UUID)
        bb.putShort(SRVSVC_VERSION)
        bb.putShort(0)
        bb.put(NDR32_UUID)
        bb.putInt(2)
        return bb.array()
    }

    private fun buildNetShareEnumRequest(host: String): ByteArray {
        val stub = buildNetShareEnumStub("\\\\$host")
        val totalLen = PDU_HEADER_LEN + stub.size
        val bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(DCERPC_VERSION.toByte())
        bb.put(DCERPC_MINOR.toByte())
        bb.put(PDU_TYPE_REQUEST.toByte())
        bb.put((PFC_FIRST_FRAG or PFC_LAST_FRAG).toByte())
        bb.putInt(DATA_REP_LITTLE_ENDIAN)
        bb.putShort(totalLen.toShort())
        bb.putShort(0)
        bb.putInt(2)
        bb.putInt(stub.size)
        bb.putShort(0)
        bb.putShort(OPNUM_NETR_SHARE_ENUM.toShort())
        bb.put(stub)
        return bb.array()
    }

    private fun buildNetShareEnumStub(uncServer: String): ByteArray {
        val charsWithNull = uncServer + "\u0000"
        val utf16 = charsWithNull.toByteArray(Charsets.UTF_16LE)
        val charCount = charsWithNull.length
        val out = ByteArrayOutputStream()
        writeLeInt(out, PTR_SERVER)
        writeLeInt(out, charCount)
        writeLeInt(out, 0)
        writeLeInt(out, charCount)
        out.write(utf16)
        align4(out)
        writeLeInt(out, 1) // Level = 1
        writeLeInt(out, 1) // Switch = 1
        writeLeInt(out, PTR_CONTAINER)
        writeLeInt(out, 0) // EntriesRead = 0
        writeLeInt(out, 0) // Buffer = NULL
        writeLeInt(out, -1) // PreferedMaximumLength = 0xFFFFFFFF
        writeLeInt(out, PTR_RESUME)
        writeLeInt(out, 0) // ResumeHandle = 0
        return out.toByteArray()
    }

    private fun parseNetShareEnumStub(stub: ByteArray): List<String> {
        val reader = NdrReader(stub)
        val level = reader.readInt()
        val unionSwitch = reader.readInt()
        if (level != 1 || unionSwitch != 1) {
            throw IOException("Unexpected NetrShareEnum info level: $level/$unionSwitch")
        }
        val containerPtr = reader.readInt()
        if (containerPtr == 0) return emptyList()
        val entriesRead = reader.readInt()
        val arrayPtr = reader.readInt()
        if (entriesRead <= 0 || arrayPtr == 0) return emptyList()
        val maxCount = reader.readInt()
        if (maxCount < 0 || entriesRead > maxCount || entriesRead > MAX_SHARES_GUARD) {
            throw IOException("Invalid NetrShareEnum entry count: $entriesRead/$maxCount")
        }
        return readShareEntries(reader, entriesRead)
    }

    private fun readShareEntries(reader: NdrReader, entriesRead: Int): List<String> {
        val headers = ArrayList<ShareInfoHeader>(entriesRead)
        for (i in 0 until entriesRead) {
            headers.add(
                ShareInfoHeader(
                    namePtr = reader.readInt(),
                    type = reader.readInt(),
                    remarkPtr = reader.readInt(),
                ),
            )
        }
        val shares = ArrayList<String>()
        headers.forEach { header ->
            val name = if (header.namePtr != 0) reader.readConformantUtf16String() else ""
            if (header.remarkPtr != 0) reader.readConformantUtf16String()
            val cleanName = name.trim()
            val baseType = header.type and SHARE_TYPE_MASK
            if (cleanName.isNotEmpty() && baseType == SHARE_TYPE_DISKTREE && !cleanName.endsWith('$')) {
                shares.add(cleanName)
            }
        }
        return shares.sortedBy { it.lowercase() }
    }

    private data class ShareInfoHeader(
        val namePtr: Int,
        val type: Int,
        val remarkPtr: Int,
    )

    private class NdrReader(private val data: ByteArray) {
        private var pos = 0

        fun readInt(): Int {
            align4()
            if (pos + ALIGN_BYTES > data.size) throw IOException("Unexpected end of NDR buffer")
            val v = ByteBuffer.wrap(data, pos, ALIGN_BYTES).order(ByteOrder.LITTLE_ENDIAN).int
            pos += ALIGN_BYTES
            return v
        }

        fun readConformantUtf16String(): String {
            readInt() // maxCount
            readInt() // offset
            val actualCount = readInt()
            if (actualCount < 0) throw IOException("Invalid NDR string length")
            val byteCountLong = actualCount.toLong() * 2L
            if (byteCountLong > (data.size - pos).toLong()) throw IOException("Truncated NDR string")
            val byteCount = byteCountLong.toInt()
            val raw = String(data, pos, byteCount, Charsets.UTF_16LE)
            pos += byteCount
            align4()
            return raw.trimEnd('\u0000')
        }

        private fun align4() {
            val rem = pos and ALIGN_MASK
            if (rem != 0) pos += (ALIGN_BYTES - rem)
        }
    }

    private fun writeLeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and BYTE_MASK)
        out.write((value ushr SHIFT_8) and BYTE_MASK)
        out.write((value ushr SHIFT_16) and BYTE_MASK)
        out.write((value ushr SHIFT_24) and BYTE_MASK)
    }

    private fun align4(out: ByteArrayOutputStream) {
        val rem = out.size() and ALIGN_MASK
        if (rem != 0) {
            repeat(ALIGN_BYTES - rem) { out.write(0) }
        }
    }
}
