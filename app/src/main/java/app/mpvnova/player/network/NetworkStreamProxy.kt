package app.mpvnova.player.network

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val PROXY_TAG = "NetworkStreamProxy"
private const val PROXY_BACKLOG = 32
private const val SOCKET_READ_TIMEOUT_MS = 30_000
private const val MIN_STREAM_TIMEOUT_SECONDS = 5
private const val MAX_STREAM_TIMEOUT_SECONDS = 300
private const val MILLIS_PER_SECOND = 1_000
private const val SMB_IDLE_TIMEOUT_MS = 90_000L
private const val SMB_SWEEP_INTERVAL_SECONDS = 60L
private const val MAX_REGISTERED_STREAMS = 1024
private const val TOKEN_BYTE_COUNT = 16
private const val HEX_CHARS = "0123456789abcdef"
private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private const val PATH_PARTS_MIN = 4
private const val HTTP_OK = 200
private const val HTTP_PARTIAL = 206
private const val HTTP_BAD_REQUEST = 400
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_NOT_FOUND = 404
private const val HTTP_METHOD_NOT_ALLOWED = 405
private const val HTTP_RANGE_NOT_SATISFIABLE = 416
private const val HTTP_BAD_GATEWAY = 502
private const val LOOPBACK_OCTET_1: Byte = 127
private const val LOOPBACK_OCTET_2: Byte = 0
private const val LOOPBACK_OCTET_3: Byte = 0
private const val LOOPBACK_OCTET_4: Byte = 1

internal object NetworkStreamProxy {
    private val loopbackIpv4: InetAddress = InetAddress.getByAddress(
        byteArrayOf(LOOPBACK_OCTET_1, LOOPBACK_OCTET_2, LOOPBACK_OCTET_3, LOOPBACK_OCTET_4),
    )
    private val serverLock = Any()
    private val registryLock = Any()
    private val random = SecureRandom()
    private val sessionToken: String = generateHexToken(TOKEN_BYTE_COUNT)

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var idleSweeper: ScheduledExecutorService? = null
    @Volatile
    private var hasRegisteredSmbStreams = false
    @Volatile
    private var configuredStreamTimeoutMs: Int? = null

    fun setStreamTimeoutSeconds(seconds: Int?) {
        configuredStreamTimeoutMs = seconds
            ?.takeIf { it in MIN_STREAM_TIMEOUT_SECONDS..MAX_STREAM_TIMEOUT_SECONDS }
            ?.let { it * MILLIS_PER_SECOND }
    }

    fun configuredStreamTimeoutMsOrNull(): Int? = configuredStreamTimeoutMs

    fun currentStreamTimeoutMs(defaultMs: Int = SOCKET_READ_TIMEOUT_MS): Int =
        configuredStreamTimeoutMs ?: defaultMs
    private val workerPool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mpvNova-net-proxy-worker").apply { isDaemon = true }
    }

    internal data class RegisteredStreamMetadata(
        val networkRef: String,
        val fileName: String,
        val sidecarSubUrls: List<String>,
    )

    private val streams = object : LinkedHashMap<String, RegisteredStream>(
        MAX_REGISTERED_STREAMS,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RegisteredStream>): Boolean {
            if (size <= MAX_REGISTERED_STREAMS) return false
            val evicted = eldest.value
            workerPool.execute { evicted.closeHandle() }
            return true
        }
    }

    fun registerFile(
        server: NetworkServer,
        relativePath: String,
        fileName: String,
        sidecarSubUrls: List<String>? = null,
    ): String {
        val port = ensureStarted()
        val normalizedPath = NetworkModels.normalizeRelativePath(relativePath)
        val hash = NetworkModels.stableStreamHash(server.id, normalizedPath)
        val safeName = fileName.trim().ifEmpty { normalizedPath.substringAfterLast('/').ifEmpty { "stream" } }
        if (isRandomAccessProtocol(server.protocol)) {
            hasRegisteredSmbStreams = true
        }
        var staleToClose: RegisteredStream? = null
        synchronized(registryLock) {
            val existing = streams[hash]
            if (existing != null && existing.server.hasSameConnection(server) &&
                existing.relativePath == normalizedPath
            ) {
                if (sidecarSubUrls != null) {
                    existing.sidecarSubUrls = sidecarSubUrls
                }
                existing.touch()
                streams[hash] = existing
            } else {
                staleToClose = existing
                streams[hash] = RegisteredStream(
                    server = server,
                    relativePath = normalizedPath,
                    fileName = safeName,
                    sidecarSubUrls = sidecarSubUrls.orEmpty(),
                )
            }
        }
        staleToClose?.let { stale ->
            workerPool.execute { stale.closeHandle() }
        }
        val encodedName = NetworkModels.percentEncodeSegment(safeName)
        return "http://127.0.0.1:$port/s/$sessionToken/$hash/$encodedName"
    }

    fun lookupMetadataForProxyUrl(proxyUrl: String?): RegisteredStreamMetadata? {
        val stream = lookupStreamForProxyUrl(proxyUrl) ?: return null
        return RegisteredStreamMetadata(
            networkRef = NetworkModels.encodeNetworkRef(stream.server.id, stream.relativePath),
            fileName = stream.fileName,
            sidecarSubUrls = stream.sidecarSubUrls,
        )
    }

    const val HEADER_PREFIX_LIMIT_BYTES = HEADER_SNIFF_LIMIT_BYTES

    fun isProxyUrl(proxyUrl: String?): Boolean = lookupStreamForProxyUrl(proxyUrl) != null

    fun cachedHeaderPrefixForUrl(proxyUrl: String?): ByteArray? =
        lookupStreamForProxyUrl(proxyUrl)?.cachedHeaderPrefix

    private fun lookupStreamForProxyUrl(proxyUrl: String?): RegisteredStream? {
        val raw = proxyUrl?.takeIf { it.isNotBlank() } ?: return null
        val pathPart = raw.substringAfter("://", "").substringAfter('/', "").substringBefore('?')
        val parts = pathPart.trimStart('/').split('/')
        if (parts.size < PATH_PARTS_MIN || parts[0] != "s" || parts[1] != sessionToken) return null
        return synchronized(registryLock) { streams[parts[2]] }
    }

    fun isProtocolForRef(networkRef: String?, protocol: NetworkProtocol): Boolean {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return false
        val hash = NetworkModels.stableStreamHash(ref.serverId, ref.path)
        return synchronized(registryLock) { streams[hash]?.server?.protocol == protocol }
    }

    fun closeIdleSmbHandlesAsync(minIdleMs: Long = 0L) {
        if (!hasRegisteredSmbStreams) return
        workerPool.execute {
            closeIdleSmbHandles(minIdleMs)
        }
    }

    private fun closeIdleSmbHandles(minIdleMs: Long) {
        val now = System.currentTimeMillis()
        val candidates = synchronized(registryLock) {
            streams.values.filter { isRandomAccessProtocol(it.server.protocol) }
        }
        candidates.forEach { stream ->
            if (stream.isIdleFor(now, minIdleMs)) {
                stream.closeHandleIfIdle(now, minIdleMs)
            }
        }
    }

    fun invalidateServerHandles(serverId: String) {
        DlnaClient.invalidateServer(serverId)
        JellyfinClient.invalidateServer(serverId)
        val toClose = ArrayList<RegisteredStream>()
        synchronized(registryLock) {
            val iter = streams.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.value.server.id == serverId) {
                    toClose.add(entry.value)
                    iter.remove()
                }
            }
        }
        if (toClose.isNotEmpty()) {
            workerPool.execute {
                toClose.forEach { it.closeHandle() }
            }
        }
    }

    private fun ensureStarted(): Int = synchronized(serverLock) {
        val existing = serverSocket
        if (existing != null && !existing.isClosed) {
            return existing.localPort
        }
        val bound = ServerSocket(0, PROXY_BACKLOG, loopbackIpv4)
        serverSocket = bound
        val thread = Thread({ acceptLoop(bound) }, "mpvNova-net-proxy-accept").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
        if (idleSweeper == null) {
            idleSweeper = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "mpvNova-net-smb-reaper").apply { isDaemon = true }
            }.apply {
                scheduleWithFixedDelay(
                    { closeIdleSmbHandles(SMB_IDLE_TIMEOUT_MS) },
                    SMB_SWEEP_INTERVAL_SECONDS,
                    SMB_SWEEP_INTERVAL_SECONDS,
                    TimeUnit.SECONDS,
                )
            }
        }
        bound.localPort
    }

    private fun acceptLoop(bound: ServerSocket) {
        while (!bound.isClosed) {
            try {
                val client = bound.accept()
                workerPool.execute { handleClient(client) }
            } catch (e: SocketException) {
                if (!bound.isClosed) {
                    Log.w(PROXY_TAG, "Proxy accept socket error", e)
                }
            } catch (e: IOException) {
                Log.w(PROXY_TAG, "Proxy accept IO error", e)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                client.soTimeout = currentStreamTimeoutMs()
                client.tcpNoDelay = true
                val input = BufferedInputStream(client.getInputStream())
                val output = client.getOutputStream()
                val req = parseRequest(input) ?: return
                dispatchRequest(req, output)
            } catch (_: SocketException) {
                // Normal when libmpv aborts a probe/read during seek or playback end.
                Log.v(PROXY_TAG, "Proxy client closed connection")
            } catch (e: IOException) {
                Log.w(PROXY_TAG, "Proxy client IO error: ${e.javaClass.simpleName}")
            } catch (e: RuntimeException) {
                Log.w(PROXY_TAG, "Proxy client unexpected error: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun dispatchRequest(req: ProxyHttpRequest, output: OutputStream) {
        if (req.method != "GET" && req.method != "HEAD") {
            writeErrorResponse(output, HTTP_METHOD_NOT_ALLOWED, "Method Not Allowed")
            return
        }
        val pathOnly = req.rawTarget.substringBefore('?')
        val parts = pathOnly.trimStart('/').split('/')
        if (parts.size < PATH_PARTS_MIN || parts[0] != "s" || parts[1] != sessionToken) {
            Log.w(PROXY_TAG, "Proxy rejected invalid path or session token")
            writeErrorResponse(output, HTTP_NOT_FOUND, "Not Found")
            return
        }
        val stream = synchronized(registryLock) { streams[parts[2]] }
        if (stream == null) {
            Log.w(PROXY_TAG, "Proxy stream entry not found")
            writeErrorResponse(output, HTTP_NOT_FOUND, "Stream Not Found")
            return
        }
        when (stream.server.protocol) {
            NetworkProtocol.SMB,
            NetworkProtocol.FTP,
            NetworkProtocol.SFTP,
            NetworkProtocol.NFS,
            -> serveRandomAccessStream(stream, req, output)
            NetworkProtocol.WEBDAV, NetworkProtocol.HTTP -> serveHttpBackedStream(stream, req, output)
            NetworkProtocol.DLNA -> serveDlnaStream(stream, req, output)
            NetworkProtocol.JELLYFIN -> serveJellyfinStream(stream, req, output)
            NetworkProtocol.S3 -> serveS3Stream(stream, req, output)
        }
    }

    private fun isRandomAccessProtocol(protocol: NetworkProtocol): Boolean = when (protocol) {
        NetworkProtocol.SMB,
        NetworkProtocol.FTP,
        NetworkProtocol.SFTP,
        NetworkProtocol.NFS,
        -> true
        NetworkProtocol.WEBDAV,
        NetworkProtocol.HTTP,
        NetworkProtocol.DLNA,
        NetworkProtocol.JELLYFIN,
        NetworkProtocol.S3,
        -> false
    }

    private fun serveRandomAccessStream(
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        stream.beginRead()
        try {
            serveRandomAccessStreamActive(stream, req, output)
        } finally {
            stream.endRead()
        }
    }

    private fun serveRandomAccessStreamActive(
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val acquired = try {
            stream.acquireStreamHandle()
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed opening ${stream.server.protocol} stream handle: ${e.javaClass.simpleName}")
            writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        val handle = acquired.handle
        try {
            val totalLength = try {
                handle.fileLength()
            } catch (e: IOException) {
                Log.w(PROXY_TAG, "Failed reading ${stream.server.protocol} file length: ${e.javaClass.simpleName}")
                writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
                return
            }
            val rangeHeader = req.headers["range"]
            val byteRange = resolveByteRange(rangeHeader, totalLength)
            if (byteRange == null) {
                writeRangeNotSatisfiable(output, totalLength)
                return
            }
            val contentLength = (byteRange.end - byteRange.start + 1L).coerceAtLeast(0L)
            val contentType = guessMimeType(stream.fileName)
            val headersText = buildResponseHeaders(
                statusCode = if (byteRange.isPartial) HTTP_PARTIAL else HTTP_OK,
                statusReason = if (byteRange.isPartial) "Partial Content" else "OK",
                contentType = contentType,
                contentLength = contentLength,
                contentRange = if (byteRange.isPartial) {
                    "bytes ${byteRange.start}-${byteRange.end}/$totalLength"
                } else {
                    null
                },
            )
            output.write(headersText.toByteArray(Charsets.US_ASCII))
            output.flush()
            if (req.method == "HEAD" || contentLength <= 0L) return

            ProxyTransferBuffers.streamRandomAccessBody(
                handle = handle,
                startOffset = byteRange.start,
                contentLength = contentLength,
                existingPrefixBytes = stream.cachedHeaderPrefix?.size ?: 0,
                output = output,
                onPrefixComplete = stream::recordHeaderPrefixIfLonger,
            )
        } finally {
            stream.releaseStreamHandle(acquired)
        }
    }

    private fun serveHttpBackedStream(
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val remoteUrl = NetworkHttpSupport.buildTargetUrl(stream.server, stream.relativePath, isDirectory = false)
        val forwardHeaders = LinkedHashMap<String, String>()
        forwardHeaders["Accept-Encoding"] = "identity"
        req.headers["range"]?.let { forwardHeaders["Range"] = it }
        val conn = try {
            NetworkHttpSupport.openAuthenticatedConnection(
                server = stream.server,
                urlString = remoteUrl,
                method = req.method,
                headers = forwardHeaders,
                timeoutMs = configuredStreamTimeoutMsOrNull(),
            )
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed connecting remote HTTP/WebDAV stream: ${e.javaClass.simpleName}")
            writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        try {
            val statusCode = conn.responseCode
            val contentEncoding = conn.getHeaderField("Content-Encoding")?.trim()?.lowercase(Locale.US).orEmpty()
            val isGzip = contentEncoding == "gzip" || contentEncoding == "x-gzip"
            val contentLength = writeHttpBackedHeaders(conn, stream.fileName, statusCode, isGzip, output)
            if (req.method != "HEAD") {
                ProxyTransferBuffers.streamHttpBody(
                    conn = conn,
                    statusCode = statusCode,
                    isGzip = isGzip,
                    contentLength = contentLength,
                    existingPrefixBytes = stream.cachedHeaderPrefix?.size ?: 0,
                    capturePrefix = ProxyTransferBuffers.isStartOfFileRange(req.headers["range"]),
                    output = output,
                    onPrefixComplete = stream::recordHeaderPrefixIfLonger,
                )
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun serveDlnaStream(
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val targetUrl = try {
            DlnaClient.resolveStreamUrl(stream.server, stream.relativePath)
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed resolving DLNA stream URL: ${e.javaClass.simpleName}")
            writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        serveDirectHttpUrl(targetUrl, emptyMap(), stream, req, output)
    }

    private fun serveJellyfinStream(
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val jfReq = try {
            JellyfinClient.buildStreamRequest(stream.server, stream.relativePath)
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed building Jellyfin stream request: ${e.javaClass.simpleName}")
            writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        serveDirectHttpUrl(
            remoteUrl = jfReq.url,
            extraHeaders = jfReq.headers,
            stream = stream,
            req = req,
            output = output,
            onUnauthorizedRetry = {
                JellyfinClient.invalidateServer(stream.server.id)
                val refreshed = JellyfinClient.buildStreamRequest(stream.server, stream.relativePath)
                refreshed.url to refreshed.headers
            },
        )
    }

    private fun serveS3Stream(
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val s3Req = try {
            S3Client.buildStreamRequest(stream.server, stream.relativePath, req.method)
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed building S3 stream request: ${e.javaClass.simpleName}")
            writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        serveDirectHttpUrl(
            remoteUrl = s3Req.url,
            extraHeaders = s3Req.headers,
            stream = stream,
            req = req,
            output = output,
        )
    }

    @Suppress("LongParameterList")
    private fun serveDirectHttpUrl(
        remoteUrl: String,
        extraHeaders: Map<String, String>,
        stream: RegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
        onUnauthorizedRetry: (() -> Pair<String, Map<String, String>>)? = null,
    ) {
        var conn: java.net.HttpURLConnection? = null
        var headersWritten = false
        try {
            conn = openDirectHttpWithRedirects(remoteUrl, req.method, extraHeaders, req.headers["range"])
            var statusCode = conn.responseCode
            if (statusCode == HTTP_UNAUTHORIZED && onUnauthorizedRetry != null) {
                conn.disconnect()
                val (retryUrl, retryHeaders) = onUnauthorizedRetry()
                conn = openDirectHttpWithRedirects(retryUrl, req.method, retryHeaders, req.headers["range"])
                statusCode = conn.responseCode
            }
            val contentEncoding = conn.getHeaderField("Content-Encoding")?.trim()?.lowercase(Locale.US).orEmpty()
            val isGzip = contentEncoding == "gzip" || contentEncoding == "x-gzip"
            val contentLength = writeHttpBackedHeaders(conn, stream.fileName, statusCode, isGzip, output)
            headersWritten = true
            if (req.method != "HEAD") {
                ProxyTransferBuffers.streamHttpBody(
                    conn = conn,
                    statusCode = statusCode,
                    isGzip = isGzip,
                    contentLength = contentLength,
                    existingPrefixBytes = stream.cachedHeaderPrefix?.size ?: 0,
                    capturePrefix = ProxyTransferBuffers.isStartOfFileRange(req.headers["range"]),
                    output = output,
                    onPrefixComplete = stream::recordHeaderPrefixIfLonger,
                )
            }
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Direct HTTP stream error: ${e.javaClass.simpleName}")
            if (!headersWritten) {
                writeErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            }
        } finally {
            conn?.disconnect()
        }
    }

    private fun writeHttpBackedHeaders(
        conn: java.net.HttpURLConnection,
        fileName: String,
        statusCode: Int,
        isGzip: Boolean,
        output: OutputStream,
    ): Long {
        val reason = conn.responseMessage?.takeIf { it.isNotBlank() } ?: "OK"
        val contentType = conn.contentType?.takeIf { it.isNotBlank() } ?: guessMimeType(fileName)
        val contentLength = if (isGzip) {
            -1L
        } else {
            conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
        }
        val contentRange = if (isGzip) null else conn.getHeaderField("Content-Range")
        val acceptRanges = conn.getHeaderField("Accept-Ranges")?.trim()?.takeIf { it.isNotEmpty() }
        val headersText = buildResponseHeaders(
            statusCode = statusCode,
            statusReason = reason,
            contentType = contentType,
            contentLength = contentLength,
            contentRange = contentRange,
            acceptRanges = acceptRanges,
        )
        output.write(headersText.toByteArray(Charsets.US_ASCII))
        output.flush()
        return contentLength
    }

    private data class ProxyHttpRequest(
        val method: String,
        val rawTarget: String,
        val headers: Map<String, String>,
    )

    private fun parseRequest(input: InputStream): ProxyHttpRequest? {
        val requestLine = readAsciiLine(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        var line = readAsciiLine(input)
        while (!line.isNullOrEmpty()) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                    line.substring(colon + 1).trim()
            }
            line = readAsciiLine(input)
        }
        return ProxyHttpRequest(
            method = parts[0].uppercase(Locale.US),
            rawTarget = parts[1],
            headers = headers,
        )
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (sawAny) out.toString("US-ASCII") else null
            sawAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("US-ASCII")
    }

    private data class ByteRange(
        val start: Long,
        val end: Long,
        val isPartial: Boolean,
    )

    private fun resolveByteRange(rangeHeader: String?, totalLength: Long): ByteRange? {
        if (totalLength <= 0L) {
            return if (rangeHeader.isNullOrBlank()) ByteRange(0L, -1L, isPartial = false) else null
        }
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return ByteRange(0L, totalLength - 1L, isPartial = false)
        }
        val spec = rangeHeader.substringAfter('=').substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()
        val start: Long
        val end: Long
        if (startStr.isEmpty()) {
            val suffixLen = endStr.toLongOrNull() ?: return null
            if (suffixLen <= 0L) return null
            start = (totalLength - suffixLen).coerceAtLeast(0L)
            end = totalLength - 1L
        } else {
            start = startStr.toLongOrNull() ?: return null
            end = if (endStr.isEmpty()) {
                totalLength - 1L
            } else {
                (endStr.toLongOrNull() ?: return null).coerceAtMost(totalLength - 1L)
            }
        }
        if (start < 0L || start >= totalLength || end < start) return null
        return ByteRange(start, end, isPartial = true)
    }

    private fun buildResponseHeaders(
        statusCode: Int,
        statusReason: String,
        contentType: String,
        contentLength: Long,
        contentRange: String?,
        acceptRanges: String? = "bytes",
    ): String = buildString {
        append("HTTP/1.1 ").append(statusCode).append(' ').append(statusReason).append("\r\n")
        if (!acceptRanges.isNullOrBlank()) {
            append("Accept-Ranges: ").append(acceptRanges).append("\r\n")
        }
        append("Content-Type: ").append(contentType).append("\r\n")
        if (contentLength >= 0L) {
            append("Content-Length: ").append(contentLength).append("\r\n")
        }
        if (!contentRange.isNullOrBlank()) {
            append("Content-Range: ").append(contentRange).append("\r\n")
        }
        append("Connection: close\r\n\r\n")
    }

    private fun writeErrorResponse(output: OutputStream, statusCode: Int, reason: String) {
        val text = "HTTP/1.1 $statusCode $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun writeRangeNotSatisfiable(output: OutputStream, totalLength: Long) {
        val text = "HTTP/1.1 $HTTP_RANGE_NOT_SATISFIABLE Range Not Satisfiable\r\n" +
            "Content-Range: bytes */$totalLength\r\n" +
            "Content-Length: 0\r\n" +
            "Connection: close\r\n\r\n"
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun guessMimeType(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mkv" -> "video/x-matroska"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "ts", "m2ts" -> "video/mp2t"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "srt" -> "application/x-subrip"
            "ass", "ssa" -> "text/x-ssa"
            "vtt" -> "text/vtt"
            else -> "application/octet-stream"
        }

    private fun generateHexToken(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return buildString(byteCount * 2) {
            bytes.forEach { byte ->
                val v = byte.toInt() and BYTE_MASK
                append(HEX_CHARS[v ushr HIGH_NIBBLE_SHIFT])
                append(HEX_CHARS[v and LOW_NIBBLE_MASK])
            }
        }
    }

    private data class AcquiredStreamHandle(
        val handle: RandomAccessStreamHandle,
        val dedicated: Boolean,
    )

    private class RegisteredStream(
        val server: NetworkServer,
        val relativePath: String,
        val fileName: String,
        @Volatile var sidecarSubUrls: List<String> = emptyList(),
        @Volatile var cachedHeaderPrefix: ByteArray? = null,
    ) {
        fun recordHeaderPrefixIfLonger(bytes: ByteArray) {
            if (bytes.isEmpty()) return
            synchronized(handleLock) {
                val currentSize = cachedHeaderPrefix?.size ?: 0
                if (bytes.size > currentSize) {
                    cachedHeaderPrefix = bytes
                }
            }
        }
        private val handleLock = Any()
        private var streamHandle: RandomAccessStreamHandle? = null
        private var exclusiveBorrowed = false
        private val activeReaders = AtomicInteger(0)
        private val lastAccessAtMs = AtomicLong(System.currentTimeMillis())

        fun touch() {
            lastAccessAtMs.set(System.currentTimeMillis())
        }

        fun beginRead() {
            activeReaders.incrementAndGet()
            touch()
        }

        fun endRead() {
            touch()
            activeReaders.decrementAndGet()
        }

        fun isIdleFor(nowMs: Long, minIdleMs: Long): Boolean =
            activeReaders.get() <= 0 && (nowMs - lastAccessAtMs.get()) >= minIdleMs

        fun acquireStreamHandle(): AcquiredStreamHandle = synchronized(handleLock) {
            touch()
            if (server.protocol == NetworkProtocol.FTP) {
                if (!exclusiveBorrowed) {
                    exclusiveBorrowed = true
                    val shared = streamHandle ?: openHandleForServer().also { streamHandle = it }
                    return AcquiredStreamHandle(shared, dedicated = false)
                }
                return AcquiredStreamHandle(openHandleForServer(), dedicated = true)
            }
            val shared = streamHandle ?: openHandleForServer().also { streamHandle = it }
            AcquiredStreamHandle(shared, dedicated = false)
        }

        fun releaseStreamHandle(acquired: AcquiredStreamHandle) {
            if (acquired.dedicated) {
                runCatching { acquired.handle.close() }
                return
            }
            if (server.protocol == NetworkProtocol.FTP) {
                synchronized(handleLock) {
                    exclusiveBorrowed = false
                }
            }
        }

        private fun openHandleForServer(): RandomAccessStreamHandle = when (server.protocol) {
            NetworkProtocol.SMB -> SmbClientManager.openStreamHandle(server, relativePath)
            NetworkProtocol.FTP -> FtpClientManager.openStreamHandle(server, relativePath)
            NetworkProtocol.SFTP -> SftpClientManager.openStreamHandle(server, relativePath)
            NetworkProtocol.NFS -> NfsClientManager.openStreamHandle(server, relativePath)
            NetworkProtocol.WEBDAV,
            NetworkProtocol.HTTP,
            NetworkProtocol.DLNA,
            NetworkProtocol.JELLYFIN,
            NetworkProtocol.S3,
            -> throw IOException("Unsupported random-access protocol ${server.protocol}")
        }

        fun closeHandleIfIdle(nowMs: Long, minIdleMs: Long) = synchronized(handleLock) {
            if (streamHandle != null && isIdleFor(nowMs, minIdleMs)) {
                streamHandle?.close()
                streamHandle = null
            }
        }

        fun closeHandle() = synchronized(handleLock) {
            streamHandle?.close()
            streamHandle = null
        }
    }
}
