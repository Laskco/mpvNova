package app.mpvnova.player.network

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

private const val RPC_VERSION = 2
private const val RPC_CALL = 0
private const val RPC_REPLY = 1
private const val RPC_MSG_ACCEPTED = 0
private const val RPC_ACCEPT_SUCCESS = 0
private const val AUTH_NONE = 0
private const val AUTH_UNIX = 1
private const val XDR_ALIGN = 4
private const val XDR_ALIGN_MASK = 3
private const val FRAGMENT_LAST_BIT = Int.MIN_VALUE
private const val FRAGMENT_LEN_MASK = 0x7FFFFFFF
private const val MAX_RPC_REPLY_BYTES = 8 * 1024 * 1024
private const val RPC_CONNECT_TIMEOUT_MS = 10_000
private const val RPC_READ_TIMEOUT_MS = 15_000

internal class XdrWriter {
    private val out = ByteArrayOutputStream()
    private val dos = DataOutputStream(out)

    fun writeInt(value: Int) {
        dos.writeInt(value)
    }

    fun writeLong(value: Long) {
        dos.writeLong(value)
    }

    fun writeFixedBytes(bytes: ByteArray) {
        dos.write(bytes)
        writePadding(bytes.size)
    }

    fun writeOpaque(bytes: ByteArray) {
        dos.writeInt(bytes.size)
        dos.write(bytes)
        writePadding(bytes.size)
    }

    fun writeString(value: String) {
        writeOpaque(value.toByteArray(Charsets.UTF_8))
    }

    fun toByteArray(): ByteArray {
        dos.flush()
        return out.toByteArray()
    }

    private fun writePadding(length: Int) {
        val rem = length and XDR_ALIGN_MASK
        if (rem != 0) {
            repeat(XDR_ALIGN - rem) { dos.writeByte(0) }
        }
    }
}

internal class XdrReader(private val buf: ByteBuffer) {
    constructor(bytes: ByteArray) : this(ByteBuffer.wrap(bytes))

    fun readInt(): Int {
        if (buf.remaining() < Int.SIZE_BYTES) throw IOException("Truncated XDR int")
        return buf.int
    }

    fun readLong(): Long {
        if (buf.remaining() < Long.SIZE_BYTES) throw IOException("Truncated XDR hyper")
        return buf.long
    }

    fun readBool(): Boolean = readInt() != 0

    fun readFixedBytes(length: Int): ByteArray {
        if (length < 0 || length > buf.remaining()) throw IOException("Invalid XDR fixed length $length")
        val bytes = ByteArray(length)
        buf.get(bytes)
        skipPadding(length)
        return bytes
    }

    fun readOpaque(): ByteArray {
        val len = readInt()
        if (len < 0 || len > buf.remaining()) throw IOException("Invalid XDR opaque length $len")
        val bytes = ByteArray(len)
        buf.get(bytes)
        skipPadding(len)
        return bytes
    }

    fun readOpaqueInto(dest: ByteArray, maxBytes: Int): Int {
        val len = readInt()
        if (len < 0 || len > buf.remaining()) throw IOException("Invalid XDR opaque length $len")
        val copyLen = len.coerceAtMost(maxBytes).coerceAtMost(dest.size)
        if (copyLen > 0) {
            buf.get(dest, 0, copyLen)
        }
        val skipped = len - copyLen
        if (skipped > 0) {
            buf.position(buf.position() + skipped)
        }
        skipPadding(len)
        return copyLen
    }

    fun readString(): String = String(readOpaque(), Charsets.UTF_8)

    fun skipBytes(count: Int) {
        if (count < 0 || count > buf.remaining()) throw IOException("Invalid XDR skip $count")
        buf.position(buf.position() + count)
    }

    private fun skipPadding(length: Int) {
        val rem = length and XDR_ALIGN_MASK
        if (rem != 0) {
            val pad = XDR_ALIGN - rem
            if (pad <= buf.remaining()) {
                buf.position(buf.position() + pad)
            }
        }
    }
}

internal class OncRpcTcpClient(
    host: String,
    port: Int,
    connectTimeoutMs: Int = RPC_CONNECT_TIMEOUT_MS,
    readTimeoutMs: Int = RPC_READ_TIMEOUT_MS,
) : Closeable {
    private val socket = Socket()
    private val input: DataInputStream
    private val output: DataOutputStream

    init {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = readTimeoutMs
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
    }

    fun call(
        program: Int,
        version: Int,
        procedure: Int,
        useAuthUnix: Boolean,
        writeArgs: (XdrWriter) -> Unit = {},
    ): XdrReader {
        val xid = nextXid.incrementAndGet()
        val req = XdrWriter()
        req.writeInt(xid)
        req.writeInt(RPC_CALL)
        req.writeInt(RPC_VERSION)
        req.writeInt(program)
        req.writeInt(version)
        req.writeInt(procedure)
        writeCredentials(req, useAuthUnix)
        req.writeInt(AUTH_NONE)
        req.writeInt(0)
        writeArgs(req)

        val payload = req.toByteArray()
        output.writeInt(FRAGMENT_LAST_BIT or payload.size)
        output.write(payload)
        output.flush()

        val replyBytes = readRecordMarkedReply()
        val reader = XdrReader(replyBytes)
        validateRpcReplyHeader(reader, xid)
        return reader
    }

    private fun validateRpcReplyHeader(reader: XdrReader, expectedXid: Int) {
        val replyXid = reader.readInt()
        val msgType = reader.readInt()
        if (replyXid != expectedXid || msgType != RPC_REPLY) {
            throw IOException("Unexpected ONC-RPC reply header (xid=$replyXid, type=$msgType)")
        }
        val replyStat = reader.readInt()
        val errMsg = if (replyStat != RPC_MSG_ACCEPTED) {
            "ONC-RPC call rejected (${reader.readInt()})"
        } else {
            reader.readInt() // verifier flavor
            reader.readOpaque() // verifier body
            val acceptStat = reader.readInt()
            if (acceptStat != RPC_ACCEPT_SUCCESS) "ONC-RPC accept error ($acceptStat)" else null
        }
        if (errMsg != null) throw IOException(errMsg)
    }

    private fun writeCredentials(writer: XdrWriter, useAuthUnix: Boolean) {
        if (!useAuthUnix) {
            writer.writeInt(AUTH_NONE)
            writer.writeInt(0)
            return
        }
        val body = XdrWriter().apply {
            writeInt((System.currentTimeMillis() / MILLIS_PER_SEC).toInt())
            writeString("mpvnova")
            writeInt(0) // uid
            writeInt(0) // gid
            writeInt(0) // aux gids count
        }.toByteArray()
        writer.writeInt(AUTH_UNIX)
        writer.writeOpaque(body)
    }

    private fun readRecordMarkedReply(): ByteArray {
        var out: ByteArrayOutputStream? = null
        var total = 0
        while (true) {
            val header = try {
                input.readInt()
            } catch (e: EOFException) {
                throw IOException("NFS server closed connection", e)
            }
            val isLast = (header and FRAGMENT_LAST_BIT) != 0
            val len = header and FRAGMENT_LEN_MASK
            if (len < 0 || len > MAX_RPC_REPLY_BYTES - total) {
                throw IOException("ONC-RPC reply too large ($len bytes)")
            }
            if (isLast && out == null) {
                if (len == 0) return ByteArray(0)
                val single = ByteArray(len)
                input.readFully(single)
                return single
            }
            if (len > 0) {
                val target = out ?: ByteArrayOutputStream(len).also { out = it }
                val chunk = ByteArray(len)
                input.readFully(chunk)
                target.write(chunk)
                total += len
            }
            if (isLast) break
        }
        return out?.toByteArray() ?: ByteArray(0)
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private companion object {
        const val MILLIS_PER_SEC = 1_000L
        val nextXid = AtomicInteger(1)
    }
}
