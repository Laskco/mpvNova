package app.mpvnova.player.network

import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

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
private const val HTTP_NOT_FOUND = 404
private const val HTTP_METHOD_NOT_ALLOWED = 405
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
    private var hasRegisteredHttpSessions = false
    @Volatile
    private var configuredStreamTimeoutMs: Int? = null
    @Volatile
    private var httpAcceleratorConfig: HttpAcceleratorRuntimeConfig = HttpAcceleratorRuntimeConfig()

    fun setHttpAcceleratorConfig(config: HttpAcceleratorRuntimeConfig) {
        httpAcceleratorConfig = config
    }

    fun currentHttpAcceleratorConfig(): HttpAcceleratorRuntimeConfig = httpAcceleratorConfig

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

    private val streams = object : LinkedHashMap<String, ProxyRegisteredStream>(
        MAX_REGISTERED_STREAMS,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProxyRegisteredStream>): Boolean {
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
        var staleToClose: ProxyRegisteredStream? = null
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
                streams[hash] = ProxyRegisteredStream(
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

    fun registerAcceleratedHttpUrl(
        originalUrl: String,
        headers: Map<String, String>,
        fileName: String,
    ): String? {
        if (!httpAcceleratorConfig.enabled || !DirectHttpStreamRegistry.isEligibleForHttpAcceleration(originalUrl)) {
            return null
        }
        val port = ensureStarted()
        val safeName = fileName.trim().ifEmpty { "stream" }
        val hash = DirectHttpStreamRegistry.register(originalUrl, headers, safeName)
        hasRegisteredHttpSessions = true
        val encodedName = NetworkModels.percentEncodeSegment(safeName)
        return "http://127.0.0.1:$port/h/$sessionToken/$hash/$encodedName"
    }

    fun lookupMetadataForProxyUrl(proxyUrl: String?): RegisteredStreamMetadata? {
        val stream = lookupStreamForProxyUrl(proxyUrl) ?: return null
        return RegisteredStreamMetadata(
            networkRef = NetworkModels.encodeNetworkRef(stream.server.id, stream.relativePath),
            fileName = stream.fileName,
            sidecarSubUrls = stream.sidecarSubUrls,
        )
    }

    fun lookupDisplayFileNameForProxyUrl(proxyUrl: String?): String? =
        lookupStreamForProxyUrl(proxyUrl)?.fileName
            ?: lookupDirectHttpEntryForProxyUrl(proxyUrl)?.fileName

    const val HEADER_PREFIX_LIMIT_BYTES = HEADER_SNIFF_LIMIT_BYTES

    fun isProxyUrl(proxyUrl: String?): Boolean =
        lookupStreamForProxyUrl(proxyUrl) != null || lookupDirectHttpEntryForProxyUrl(proxyUrl) != null

    fun cachedHeaderPrefixForUrl(proxyUrl: String?): ByteArray? =
        lookupStreamForProxyUrl(proxyUrl)?.cachedHeaderPrefix
            ?: lookupDirectHttpEntryForProxyUrl(proxyUrl)?.cachedHeaderPrefix

    private fun lookupStreamForProxyUrl(proxyUrl: String?): ProxyRegisteredStream? {
        val raw = proxyUrl?.takeIf { it.isNotBlank() } ?: return null
        val pathPart = raw.substringAfter("://", "").substringAfter('/', "").substringBefore('?')
        val parts = pathPart.trimStart('/').split('/')
        if (parts.size < PATH_PARTS_MIN || parts[0] != "s" || parts[1] != sessionToken) return null
        return synchronized(registryLock) { streams[parts[2]] }
    }

    private fun lookupDirectHttpEntryForProxyUrl(proxyUrl: String?): DirectHttpStreamRegistry.DirectHttpEntry? {
        val raw = proxyUrl?.takeIf { it.isNotBlank() } ?: return null
        val pathPart = raw.substringAfter("://", "").substringAfter('/', "").substringBefore('?')
        val parts = pathPart.trimStart('/').split('/')
        if (parts.size < PATH_PARTS_MIN || parts[0] != "h" || parts[1] != sessionToken) return null
        return DirectHttpStreamRegistry.lookup(parts[2])
    }

    fun isProtocolForRef(networkRef: String?, protocol: NetworkProtocol): Boolean {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return false
        val hash = NetworkModels.stableStreamHash(ref.serverId, ref.path)
        return synchronized(registryLock) { streams[hash]?.server?.protocol == protocol }
    }

    fun closeIdleSmbHandlesAsync(minIdleMs: Long = 0L) {
        if (!hasRegisteredSmbStreams && !hasRegisteredHttpSessions) return
        workerPool.execute {
            closeIdleHandles(minIdleMs)
        }
    }

    fun releaseHttpAcceleratorSessionsAsync() {
        if (!hasRegisteredHttpSessions) return
        workerPool.execute {
            DirectHttpStreamRegistry.releaseIdleOrAll(onlyIdle = true)
            val networkStreams = synchronized(registryLock) { streams.values.toList() }
            networkStreams.forEach { it.closeHttpSessionIfIdle() }
        }
    }

    private fun closeIdleHandles(minIdleMs: Long) {
        val now = System.currentTimeMillis()
        val candidates = synchronized(registryLock) { streams.values.toList() }
        candidates.forEach { stream ->
            if (stream.isIdleFor(now, minIdleMs)) {
                stream.closeHandleIfIdle(now, minIdleMs)
            }
        }
        DirectHttpStreamRegistry.closeIdle(now, minIdleMs)
    }

    fun invalidateServerHandles(serverId: String) {
        DlnaClient.invalidateServer(serverId)
        JellyfinClient.invalidateServer(serverId)
        val toClose = ArrayList<ProxyRegisteredStream>()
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
                    { closeIdleHandles(SMB_IDLE_TIMEOUT_MS) },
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
                val req = parseProxyHttpRequest(input) ?: return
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
            writeProxyErrorResponse(output, HTTP_METHOD_NOT_ALLOWED, "Method Not Allowed")
            return
        }
        val pathOnly = req.rawTarget.substringBefore('?')
        val parts = pathOnly.trimStart('/').split('/')
        if (parts.size < PATH_PARTS_MIN || (parts[0] != "s" && parts[0] != "h") || parts[1] != sessionToken) {
            Log.w(PROXY_TAG, "Proxy rejected invalid path or session token")
            writeProxyErrorResponse(output, HTTP_NOT_FOUND, "Not Found")
            return
        }
        if (parts[0] == "h") {
            val entry = DirectHttpStreamRegistry.lookup(parts[2])
            if (entry == null) {
                Log.w(PROXY_TAG, "Proxy direct HTTP entry not found")
                writeProxyErrorResponse(output, HTTP_NOT_FOUND, "Stream Not Found")
                return
            }
            entry.serve(req.method, req.headers["range"], httpAcceleratorConfig, output)
            return
        }
        val stream = synchronized(registryLock) { streams[parts[2]] }
        if (stream == null) {
            Log.w(PROXY_TAG, "Proxy stream entry not found")
            writeProxyErrorResponse(output, HTTP_NOT_FOUND, "Stream Not Found")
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
        stream: ProxyRegisteredStream,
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
        stream: ProxyRegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val acquired = try {
            stream.acquireStreamHandle()
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed opening ${stream.server.protocol} stream handle: ${e.javaClass.simpleName}")
            writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        val handle = acquired.handle
        try {
            val totalLength = try {
                handle.fileLength()
            } catch (e: IOException) {
                Log.w(PROXY_TAG, "Failed reading ${stream.server.protocol} file length: ${e.javaClass.simpleName}")
                writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
                return
            }
            val rangeHeader = req.headers["range"]
            val byteRange = resolveByteRange(rangeHeader, totalLength)
            if (byteRange == null) {
                writeProxyRangeNotSatisfiable(output, totalLength)
                return
            }
            val contentLength = (byteRange.end - byteRange.start + 1L).coerceAtLeast(0L)
            val contentType = guessProxyMimeType(stream.fileName)
            val headersText = buildProxyResponseHeaders(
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
        stream: ProxyRegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        val remoteUrl = NetworkHttpSupport.buildTargetUrl(stream.server, stream.relativePath, isDirectory = false)
        val initialAuthHeaders = NetworkHttpSupport.buildInitialAuthHeaders(stream.server)
        val canAccelerate = httpAcceleratorConfig.enabled &&
            !stream.requiresDigestFallback.get() &&
            (stream.server.guest || stream.server.username.isBlank() || initialAuthHeaders.isNotEmpty())
        if (canAccelerate) {
            val handled = serveStreamWithAccelerator(stream, req, output) {
                HttpAcceleratedStreamSession(
                    initialUrl = remoteUrl,
                    initialHeaders = initialAuthHeaders,
                    fileName = stream.fileName,
                    onDigestAuthDetected = { stream.requiresDigestFallback.set(true) },
                    onHeaderPrefixCaptured = stream::recordHeaderPrefixIfLonger,
                )
            }
            if (handled) return
            stream.closeHttpSession()
        }
        serveHttpBackedLegacy(stream, remoteUrl, req, output)
    }

    private fun serveDlnaStream(
        stream: ProxyRegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        if (httpAcceleratorConfig.enabled) {
            serveStreamWithAccelerator(stream, req, output) {
                val targetUrl = DlnaClient.resolveStreamUrl(stream.server, stream.relativePath)
                HttpAcceleratedStreamSession(
                    initialUrl = targetUrl,
                    initialHeaders = emptyMap(),
                    fileName = stream.fileName,
                    onHeaderPrefixCaptured = stream::recordHeaderPrefixIfLonger,
                )
            }
            return
        }
        val targetUrl = try {
            DlnaClient.resolveStreamUrl(stream.server, stream.relativePath)
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed resolving DLNA stream URL: ${e.javaClass.simpleName}")
            writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
            return
        }
        serveDirectHttpUrl(targetUrl, emptyMap(), stream, req, output)
    }

    private fun serveJellyfinStream(
        stream: ProxyRegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        if (httpAcceleratorConfig.enabled) {
            serveStreamWithAccelerator(stream, req, output) {
                val jfReq = JellyfinClient.buildStreamRequest(stream.server, stream.relativePath)
                HttpAcceleratedStreamSession(
                    initialUrl = jfReq.url,
                    initialHeaders = jfReq.headers,
                    fileName = stream.fileName,
                    onUnauthorizedRetry = {
                        JellyfinClient.invalidateServer(stream.server.id)
                        val refreshed = JellyfinClient.buildStreamRequest(stream.server, stream.relativePath)
                        refreshed.url to refreshed.headers
                    },
                    onHeaderPrefixCaptured = stream::recordHeaderPrefixIfLonger,
                )
            }
            return
        }
        val jfReq = try {
            JellyfinClient.buildStreamRequest(stream.server, stream.relativePath)
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed building Jellyfin stream request: ${e.javaClass.simpleName}")
            writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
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
        stream: ProxyRegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
    ) {
        if (httpAcceleratorConfig.enabled) {
            serveStreamWithAccelerator(stream, req, output) {
                val initialReq = S3Client.buildStreamRequest(stream.server, stream.relativePath, req.method)
                HttpAcceleratedStreamSession(
                    initialUrl = initialReq.url,
                    initialHeaders = initialReq.headers,
                    fileName = stream.fileName,
                    requestSigner = { method ->
                        val signed = S3Client.buildStreamRequest(stream.server, stream.relativePath, method)
                        signed.url to signed.headers
                    },
                    onHeaderPrefixCaptured = stream::recordHeaderPrefixIfLonger,
                )
            }
            return
        }
        val s3Req = try {
            S3Client.buildStreamRequest(stream.server, stream.relativePath, req.method)
        } catch (e: IOException) {
            Log.w(PROXY_TAG, "Failed building S3 stream request: ${e.javaClass.simpleName}")
            writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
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

    private fun serveStreamWithAccelerator(
        stream: ProxyRegisteredStream,
        req: ProxyHttpRequest,
        output: OutputStream,
        factory: () -> HttpAcceleratedStreamSession,
    ): Boolean {
        stream.beginRead()
        try {
            val session = try {
                hasRegisteredHttpSessions = true
                stream.getOrCreateHttpSession(factory)
            } catch (e: IOException) {
                val err = "Failed initializing ${stream.server.protocol} HTTP session: ${e.javaClass.simpleName}"
                Log.w(PROXY_TAG, err)
                writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
                return true
            }
            return session.serveRequest(req.method, req.headers["range"], httpAcceleratorConfig, output)
        } finally {
            stream.endRead()
        }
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
}
