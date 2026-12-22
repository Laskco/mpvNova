package app.mpvnova.player.network

import java.io.IOException

private const val PORTMAP_PORT = 111
private const val PORTMAP_PROGRAM = 100_000
private const val PORTMAP_VERSION = 2
private const val PMAPPROC_GETPORT = 3
private const val IPPROTO_TCP = 6

private const val MOUNT_PROGRAM = 100_005
private const val MOUNT_VERSION_3 = 3
private const val MOUNTPROC3_MNT = 1
private const val MOUNTPROC3_EXPORT = 5

private const val NFS_DEFAULT_PORT = 2049
private const val NFS_PROGRAM = 100_003
private const val NFS_VERSION_3 = 3
private const val NFSPROC3_GETATTR = 1
private const val NFSPROC3_LOOKUP = 3
private const val NFSPROC3_READ = 6
private const val NFSPROC3_READDIR = 16
private const val NFSPROC3_READDIRPLUS = 17

private const val NFS3_OK = 0
private const val NFS3ERR_NOTSUPP = 10_004
private const val NF3REG = 1
private const val NF3DIR = 2
private const val NF3LNK = 5

private const val READDIR_DIRCOUNT = 32_768
private const val READDIR_MAXCOUNT = 65_536
private const val COOKIE_VERF_SIZE = 8
private const val NFS_MAX_READ_CHUNK = 512 * 1024
private const val MAX_READDIR_PAGES = 256
private const val MILLIS_PER_SEC = 1_000L

private data class NfsAttr3(
    val type: Int,
    val size: Long,
    val mtimeMs: Long,
)

private data class NfsTarget(
    val exportPath: String,
    val innerSegments: List<String>,
)

internal object NfsClientManager {
    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val host = server.host.trim()
        val exportSpec = normalizeExportPath(server.share)
        val cleanRel = NetworkModels.normalizeRelativePath(relativePath)
        if (exportSpec.isEmpty() && cleanRel.isEmpty()) {
            return listExports(host)
        }
        val target = resolveTarget(exportSpec, server.basePath, cleanRel)
        val rootFh = mountExport(host, target.exportPath)
        val nfsPort = resolveNfsPort(host, server)
        OncRpcTcpClient(host, nfsPort).use { rpc ->
            val dirFh = walkPath(rpc, rootFh, target.innerSegments)
            return readDirectory(rpc, dirFh, cleanRel)
        }
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val startMs = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        return NetworkTestResult(true, "Connected (${entries.size} items, ${elapsed}ms)")
    }

    fun openStreamHandle(server: NetworkServer, relativePath: String): RandomAccessStreamHandle =
        NfsStreamHandle(server, relativePath)

    private fun listExports(host: String): List<NetworkEntry> {
        val mountPort = lookupPort(host, MOUNT_PROGRAM, MOUNT_VERSION_3)
            ?: throw IOException("NFS mount service not advertised on portmapper ($host:111)")
        OncRpcTcpClient(host, mountPort).use { rpc ->
            val reply = rpc.call(MOUNT_PROGRAM, MOUNT_VERSION_3, MOUNTPROC3_EXPORT, useAuthUnix = false)
            val entries = ArrayList<NetworkEntry>()
            val seen = HashSet<String>()
            while (reply.readBool()) {
                val rawExport = reply.readString().trim()
                while (reply.readBool()) {
                    reply.readString() // allowed host group
                }
                val clean = normalizeExportPath(rawExport)
                if (clean.isNotEmpty() && seen.add(clean)) {
                    val encodedExport = NetworkModels.percentEncodeSegment(clean)
                    entries.add(
                        NetworkEntry(
                            name = clean,
                            path = encodedExport,
                            isDirectory = true,
                            isShareRoot = true,
                        ),
                    )
                }
            }
            return entries
        }
    }

    private fun openRpcClient(host: String, port: Int, timeoutMs: Int?): OncRpcTcpClient =
        if (timeoutMs != null) {
            OncRpcTcpClient(
                host = host,
                port = port,
                connectTimeoutMs = timeoutMs,
                readTimeoutMs = timeoutMs,
            )
        } else {
            OncRpcTcpClient(host, port)
        }

    private fun mountExport(host: String, exportPath: String, timeoutMs: Int? = null): ByteArray {
        val mountPort = lookupPort(host, MOUNT_PROGRAM, MOUNT_VERSION_3, timeoutMs)
            ?: throw IOException("NFS mount service not found on $host:111")
        openRpcClient(host, mountPort, timeoutMs).use { rpc ->
            val reply = rpc.call(MOUNT_PROGRAM, MOUNT_VERSION_3, MOUNTPROC3_MNT, useAuthUnix = true) { w ->
                w.writeString(exportPath)
            }
            val status = reply.readInt()
            if (status != NFS3_OK) {
                throw IOException("NFS mount failed for $exportPath (status $status)")
            }
            return reply.readOpaque()
        }
    }

    private fun resolveNfsPort(host: String, server: NetworkServer, timeoutMs: Int? = null): Int {
        val explicit = server.port
        if (explicit != null && explicit > 0) return explicit
        return lookupPort(host, NFS_PROGRAM, NFS_VERSION_3, timeoutMs) ?: NFS_DEFAULT_PORT
    }

    private fun lookupPort(host: String, program: Int, version: Int, timeoutMs: Int? = null): Int? = runCatching {
        openRpcClient(host, PORTMAP_PORT, timeoutMs).use { rpc ->
            val reply = rpc.call(PORTMAP_PROGRAM, PORTMAP_VERSION, PMAPPROC_GETPORT, useAuthUnix = false) { w ->
                w.writeInt(program)
                w.writeInt(version)
                w.writeInt(IPPROTO_TCP)
                w.writeInt(0)
            }
            reply.readInt().takeIf { it > 0 }
        }
    }.getOrNull()

    private fun walkPath(rpc: OncRpcTcpClient, startFh: ByteArray, segments: List<String>): ByteArray {
        var current = startFh
        for (segment in segments) {
            val reply = rpc.call(NFS_PROGRAM, NFS_VERSION_3, NFSPROC3_LOOKUP, useAuthUnix = true) { w ->
                w.writeOpaque(current)
                w.writeString(segment)
            }
            val status = reply.readInt()
            if (status != NFS3_OK) {
                throw IOException("NFS lookup failed for '$segment' (status $status)")
            }
            current = reply.readOpaque()
        }
        return current
    }

    private fun readDirectory(rpc: OncRpcTcpClient, dirFh: ByteArray, baseRel: String): List<NetworkEntry> =
        readDirectoryPlus(rpc, dirFh, baseRel) ?: readDirectoryBasic(rpc, dirFh, baseRel)

    private fun readDirectoryPlus(rpc: OncRpcTcpClient, dirFh: ByteArray, baseRel: String): List<NetworkEntry>? {
        val entries = ArrayList<NetworkEntry>()
        var cookie = 0L
        var verifier = ByteArray(COOKIE_VERF_SIZE)
        for (page in 0 until MAX_READDIR_PAGES) {
            val reply = rpc.call(NFS_PROGRAM, NFS_VERSION_3, NFSPROC3_READDIRPLUS, useAuthUnix = true) { w ->
                w.writeOpaque(dirFh)
                w.writeLong(cookie)
                w.writeFixedBytes(verifier)
                w.writeInt(READDIR_DIRCOUNT)
                w.writeInt(READDIR_MAXCOUNT)
            }
            val status = reply.readInt()
            if (status == NFS3ERR_NOTSUPP) return null
            if (status != NFS3_OK) throw IOException("NFS READDIRPLUS failed (status $status)")
            skipPostOpAttr(reply)
            verifier = reply.readFixedBytes(COOKIE_VERF_SIZE)
            while (reply.readBool()) {
                reply.readLong() // fileid
                val name = reply.readString()
                cookie = reply.readLong()
                val attr = readPostOpAttr(reply)
                if (reply.readBool()) reply.readOpaque() // post_op_fh3
                if (name.isNotEmpty() && name != "." && name != "..") {
                    val resolvedAttr = attr ?: lookupAttrQuietly(rpc, dirFh, name)
                    entries.add(buildEntry(baseRel, name, resolvedAttr))
                }
            }
            if (reply.readBool()) break // eof
        }
        return entries
    }

    private fun readDirectoryBasic(rpc: OncRpcTcpClient, dirFh: ByteArray, baseRel: String): List<NetworkEntry> {
        val entries = ArrayList<NetworkEntry>()
        var cookie = 0L
        var verifier = ByteArray(COOKIE_VERF_SIZE)
        for (page in 0 until MAX_READDIR_PAGES) {
            val reply = rpc.call(NFS_PROGRAM, NFS_VERSION_3, NFSPROC3_READDIR, useAuthUnix = true) { w ->
                w.writeOpaque(dirFh)
                w.writeLong(cookie)
                w.writeFixedBytes(verifier)
                w.writeInt(READDIR_MAXCOUNT)
            }
            val status = reply.readInt()
            if (status != NFS3_OK) throw IOException("NFS READDIR failed (status $status)")
            skipPostOpAttr(reply)
            verifier = reply.readFixedBytes(COOKIE_VERF_SIZE)
            while (reply.readBool()) {
                reply.readLong() // fileid
                val name = reply.readString()
                cookie = reply.readLong()
                if (name.isNotEmpty() && name != "." && name != "..") {
                    val attr = lookupAttrQuietly(rpc, dirFh, name)
                    entries.add(buildEntry(baseRel, name, attr))
                }
            }
            if (reply.readBool()) break // eof
        }
        return entries
    }

    private fun lookupAttrQuietly(rpc: OncRpcTcpClient, dirFh: ByteArray, name: String): NfsAttr3? = runCatching {
        val reply = rpc.call(NFS_PROGRAM, NFS_VERSION_3, NFSPROC3_LOOKUP, useAuthUnix = true) { w ->
            w.writeOpaque(dirFh)
            w.writeString(name)
        }
        if (reply.readInt() != NFS3_OK) return@runCatching null
        reply.readOpaque()
        readPostOpAttr(reply)
    }.getOrNull()

    private fun buildEntry(baseRel: String, name: String, attr: NfsAttr3?): NetworkEntry {
        val isDir = attr?.type == NF3DIR
        val isRegular = attr?.type == NF3REG || attr?.type == NF3LNK || attr == null
        return NetworkEntry(
            name = name,
            path = NetworkModels.joinRelativePath(baseRel, name),
            isDirectory = isDir,
            sizeBytes = if (!isDir && isRegular && attr != null) attr.size else -1L,
            modifiedAtMs = attr?.mtimeMs ?: 0L,
        )
    }

    private fun getAttr(rpc: OncRpcTcpClient, fh: ByteArray): NfsAttr3 {
        val reply = rpc.call(NFS_PROGRAM, NFS_VERSION_3, NFSPROC3_GETATTR, useAuthUnix = true) { w ->
            w.writeOpaque(fh)
        }
        val status = reply.readInt()
        if (status != NFS3_OK) throw IOException("NFS GETATTR failed (status $status)")
        return readFattr3(reply)
    }

    private fun readPostOpAttr(reader: XdrReader): NfsAttr3? =
        if (reader.readBool()) readFattr3(reader) else null

    private fun skipPostOpAttr(reader: XdrReader) {
        if (reader.readBool()) readFattr3(reader)
    }

    internal fun parseFattr3ForTest(reader: XdrReader): Triple<Int, Long, Long> {
        val attr = readFattr3(reader)
        return Triple(attr.type, attr.size, attr.mtimeMs)
    }

    private fun readFattr3(reader: XdrReader): NfsAttr3 {
        val type = reader.readInt()
        reader.skipBytes(FATTR_SKIP_BEFORE_SIZE) // mode, nlink, uid, gid
        val size = reader.readLong()
        reader.skipBytes(FATTR_SKIP_AFTER_SIZE) // used, rdev(8), fsid(8), fileid(8), atime(8)
        val mtimeSec = reader.readInt().toLong() and UINT32_MASK
        reader.readInt() // mtime nsec
        reader.skipBytes(FATTR_SKIP_CTIME) // ctime(8)
        return NfsAttr3(type = type, size = size.coerceAtLeast(0L), mtimeMs = mtimeSec * MILLIS_PER_SEC)
    }

    private fun resolveTarget(exportSpec: String, basePath: String, cleanRel: String): NfsTarget {
        if (exportSpec.isNotEmpty()) {
            val combined = NetworkModels.joinRelativePath(basePath, cleanRel)
            val segments = combined.split('/').filter { it.isNotEmpty() }
            return NfsTarget(exportSpec, segments)
        }
        val parts = cleanRel.split('/').filter { it.isNotEmpty() }
        val first = parts.firstOrNull() ?: throw IOException("NFS export path is required")
        val decodedExport = normalizeExportPath(NetworkModels.percentDecodeSegment(first))
        val rest = parts.drop(1)
        return NfsTarget(decodedExport, rest)
    }

    private fun normalizeExportPath(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty()) return ""
        val withLeading = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return if (withLeading == "/") "/" else withLeading.trimEnd('/')
    }

    private class NfsStreamHandle(
        private val server: NetworkServer,
        private val relativePath: String,
    ) : RandomAccessStreamHandle {
        private val lock = Any()
        private var closed = false
        private var rpc: OncRpcTcpClient? = null
        private var fileHandle: ByteArray? = null
        private var cachedLength: Long = -1L

        override fun fileLength(): Long = synchronized(lock) {
            if (closed) throw IOException("NFS stream handle closed")
            if (cachedLength >= 0L) return cachedLength
            ensureOpenLocked()
            val len = getAttr(checkNotNull(rpc), checkNotNull(fileHandle)).size
            cachedLength = len
            len
        }

        override fun readAt(offset: Long, buffer: ByteArray, maxBytes: Int): Int = synchronized(lock) {
            if (closed) throw IOException("NFS stream handle closed")
            if (maxBytes <= 0) return 0
            try {
                readOnceLocked(offset, buffer, maxBytes)
            } catch (e: IOException) {
                if (closed) throw e
                closeInternalLocked()
                readOnceLocked(offset, buffer, maxBytes)
            }
        }

        private fun readOnceLocked(offset: Long, buffer: ByteArray, maxBytes: Int): Int {
            ensureOpenLocked()
            val count = maxBytes.coerceAtMost(NFS_MAX_READ_CHUNK)
            val reply = checkNotNull(rpc).call(NFS_PROGRAM, NFS_VERSION_3, NFSPROC3_READ, useAuthUnix = true) { w ->
                w.writeOpaque(checkNotNull(fileHandle))
                w.writeLong(offset)
                w.writeInt(count)
            }
            val status = reply.readInt()
            if (status != NFS3_OK) throw IOException("NFS READ failed (status $status)")
            skipPostOpAttr(reply)
            reply.readInt() // count
            val eof = reply.readBool()
            val copyLen = reply.readOpaqueInto(buffer, maxBytes)
            return if (copyLen == 0) {
                if (eof) -1 else 0
            } else {
                copyLen
            }
        }

        private fun ensureOpenLocked() {
            if (closed) throw IOException("NFS stream handle closed")
            if (rpc != null && fileHandle != null) return
            val host = server.host.trim()
            val exportSpec = normalizeExportPath(server.share)
            val cleanRel = NetworkModels.normalizeRelativePath(relativePath)
            val target = resolveTarget(exportSpec, server.basePath, cleanRel)
            val customTimeoutMs = NetworkStreamProxy.configuredStreamTimeoutMsOrNull()
            val rootFh = mountExport(host, target.exportPath, customTimeoutMs)
            val nfsPort = resolveNfsPort(host, server, customTimeoutMs)
            val client = openRpcClient(host, nfsPort, customTimeoutMs)
            try {
                fileHandle = walkPath(client, rootFh, target.innerSegments)
                rpc = client
            } catch (e: IOException) {
                client.close()
                throw e
            }
        }

        private fun closeInternalLocked() {
            runCatching { rpc?.close() }
            rpc = null
            fileHandle = null
        }

        override fun close() = synchronized(lock) {
            closed = true
            closeInternalLocked()
        }
    }

    private const val FATTR_SKIP_BEFORE_SIZE = 16
    private const val FATTR_SKIP_AFTER_SIZE = 40
    private const val FATTR_SKIP_CTIME = 8
    private const val UINT32_MASK = 0xFFFFFFFFL
}
