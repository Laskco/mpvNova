package app.mpvnova.player.network

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

private const val HTTP_PROXY_TAG = "NetworkStreamProxy"
private const val HTTP_REDIRECT_MIN = 300
private const val HTTP_NOT_MODIFIED = 304
private const val HTTP_REDIRECT_MAX = 399
private const val MAX_DIRECT_REDIRECTS = 5
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_RANGE_NOT_SATISFIABLE = 416
private const val HTTP_BAD_GATEWAY = 502

internal data class ProxyHttpRequest(
    val method: String,
    val rawTarget: String,
    val headers: Map<String, String>,
)

internal data class ByteRange(
    val start: Long,
    val end: Long,
    val isPartial: Boolean,
)

internal fun openDirectHttpWithRedirects(
    initialUrl: String,
    method: String,
    extraHeaders: Map<String, String>,
    rangeHeader: String?,
): java.net.HttpURLConnection {
    var currentUrl = initialUrl
    val originUri = runCatching { java.net.URI(initialUrl) }.getOrNull()
    for (hop in 0..MAX_DIRECT_REDIRECTS) {
        val sameOrigin = isSameOrigin(originUri, currentUrl)
        val timeoutMs = NetworkStreamProxy.currentStreamTimeoutMs()
        val conn = (java.net.URL(currentUrl).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = false
            setRequestProperty("Accept-Encoding", "identity")
            extraHeaders.forEach { (k, v) ->
                if (sameOrigin || !isSensitiveAuthHeader(k)) {
                    setRequestProperty(k, v)
                }
            }
            rangeHeader?.let { setRequestProperty("Range", it) }
        }
        val code = conn.responseCode
        val location = conn.getHeaderField("Location")
        if (code !in HTTP_REDIRECT_MIN..HTTP_REDIRECT_MAX ||
            code == HTTP_NOT_MODIFIED ||
            location.isNullOrBlank() ||
            hop == MAX_DIRECT_REDIRECTS
        ) {
            return conn
        }
        val nextUrl = runCatching { java.net.URI(currentUrl).resolve(location).toString() }.getOrDefault(location)
        conn.disconnect()
        currentUrl = nextUrl
    }
    throw IOException("Too many HTTP redirects")
}

internal fun serveHttpBackedLegacy(
    stream: ProxyRegisteredStream,
    remoteUrl: String,
    req: ProxyHttpRequest,
    output: OutputStream,
) {
    val forwardHeaders = LinkedHashMap<String, String>()
    forwardHeaders["Accept-Encoding"] = "identity"
    req.headers["range"]?.let { forwardHeaders["Range"] = it }
    val conn = try {
        NetworkHttpSupport.openAuthenticatedConnection(
            server = stream.server,
            urlString = remoteUrl,
            method = req.method,
            headers = forwardHeaders,
            timeoutMs = NetworkStreamProxy.configuredStreamTimeoutMsOrNull(),
        )
    } catch (e: IOException) {
        Log.w(HTTP_PROXY_TAG, "Failed connecting remote HTTP/WebDAV stream: ${e.javaClass.simpleName}")
        writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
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

internal fun serveDirectHttpUrl(
    remoteUrl: String,
    extraHeaders: Map<String, String>,
    stream: ProxyRegisteredStream,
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
        Log.w(HTTP_PROXY_TAG, "Direct HTTP stream error: ${e.javaClass.simpleName}")
        if (!headersWritten) {
            writeProxyErrorResponse(output, HTTP_BAD_GATEWAY, "Bad Gateway")
        }
    } finally {
        conn?.disconnect()
    }
}

internal fun writeHttpBackedHeaders(
    conn: java.net.HttpURLConnection,
    fileName: String,
    statusCode: Int,
    isGzip: Boolean,
    output: OutputStream,
): Long {
    val reason = conn.responseMessage?.takeIf { it.isNotBlank() } ?: "OK"
    val contentType = conn.contentType?.takeIf { it.isNotBlank() } ?: guessProxyMimeType(fileName)
    val contentLength = if (isGzip) {
        -1L
    } else {
        conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
    }
    val contentRange = if (isGzip) null else conn.getHeaderField("Content-Range")
    val acceptRanges = conn.getHeaderField("Accept-Ranges")?.trim()?.takeIf { it.isNotEmpty() }
    val headersText = buildProxyResponseHeaders(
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

internal fun parseProxyHttpRequest(input: InputStream): ProxyHttpRequest? {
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

internal fun resolveByteRange(rangeHeader: String?, totalLength: Long): ByteRange? {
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
    val bounds = parseRangeBounds(startStr, endStr, totalLength) ?: return null
    val (start, end) = bounds
    return if (start < 0L || start >= totalLength || end < start) {
        null
    } else {
        ByteRange(start, end, isPartial = true)
    }
}

private fun parseRangeBounds(startStr: String, endStr: String, totalLength: Long): Pair<Long, Long>? {
    if (startStr.isEmpty()) {
        val suffixLen = endStr.toLongOrNull() ?: return null
        if (suffixLen <= 0L) return null
        return (totalLength - suffixLen).coerceAtLeast(0L) to (totalLength - 1L)
    }
    val start = startStr.toLongOrNull() ?: return null
    val end = if (endStr.isEmpty()) {
        totalLength - 1L
    } else {
        (endStr.toLongOrNull() ?: return null).coerceAtMost(totalLength - 1L)
    }
    return start to end
}

internal fun buildProxyResponseHeaders(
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

internal fun writeProxyErrorResponse(output: OutputStream, statusCode: Int, reason: String) {
    val text = "HTTP/1.1 $statusCode $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    output.write(text.toByteArray(Charsets.US_ASCII))
    output.flush()
}

internal fun writeProxyRangeNotSatisfiable(output: OutputStream, totalLength: Long) {
    val text = "HTTP/1.1 $HTTP_RANGE_NOT_SATISFIABLE Range Not Satisfiable\r\n" +
        "Content-Range: bytes */$totalLength\r\n" +
        "Content-Length: 0\r\n" +
        "Connection: close\r\n\r\n"
    output.write(text.toByteArray(Charsets.US_ASCII))
    output.flush()
}

internal fun guessProxyMimeType(fileName: String): String =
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

private fun readAsciiLine(input: InputStream): String? {
    val out = ByteArrayOutputStream()
    var sawAny = false
    var b = input.read()
    while (b >= 0) {
        sawAny = true
        if (b == '\n'.code) break
        if (b != '\r'.code) out.write(b)
        b = input.read()
    }
    return if (sawAny) out.toString("US-ASCII") else null
}

private fun isSameOrigin(origin: java.net.URI?, targetUrl: String): Boolean {
    if (origin == null) return false
    val target = runCatching { java.net.URI(targetUrl) }.getOrNull() ?: return false
    val oScheme = origin.scheme?.lowercase(Locale.US) ?: return false
    val tScheme = target.scheme?.lowercase(Locale.US) ?: return false
    if (oScheme != tScheme) return false
    if (!origin.host.equals(target.host, ignoreCase = true)) return false
    val oPort = origin.port.takeIf { it > 0 } ?: if (oScheme == "https") DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
    val tPort = target.port.takeIf { it > 0 } ?: if (tScheme == "https") DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
    return oPort == tPort
}

internal fun canAccelerateHttpBackedStream(stream: ProxyRegisteredStream): Boolean {
    if (stream.requiresDigestFallback.get()) return false
    if (stream.server.guest || stream.server.username.isBlank()) return true
    return NetworkHttpSupport.buildInitialAuthHeaders(stream.server).isNotEmpty()
}

internal fun createAcceleratedSessionForNetworkStream(
    stream: ProxyRegisteredStream,
): HttpAcceleratedStreamSession? = when (stream.server.protocol) {
    NetworkProtocol.WEBDAV, NetworkProtocol.HTTP -> {
        if (!canAccelerateHttpBackedStream(stream)) {
            null
        } else {
            val remoteUrl = NetworkHttpSupport.buildTargetUrl(stream.server, stream.relativePath, isDirectory = false)
            HttpAcceleratedStreamSession(
                initialUrl = remoteUrl,
                initialHeaders = NetworkHttpSupport.buildInitialAuthHeaders(stream.server),
                fileName = stream.fileName,
                onDigestAuthDetected = { stream.requiresDigestFallback.set(true) },
                onHeaderPrefixCaptured = stream::recordHeaderPrefixIfLonger,
            )
        }
    }
    NetworkProtocol.DLNA -> {
        val targetUrl = DlnaClient.resolveStreamUrl(stream.server, stream.relativePath)
        HttpAcceleratedStreamSession(
            initialUrl = targetUrl,
            initialHeaders = emptyMap(),
            fileName = stream.fileName,
            onHeaderPrefixCaptured = stream::recordHeaderPrefixIfLonger,
        )
    }
    NetworkProtocol.JELLYFIN -> {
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
    NetworkProtocol.S3 -> {
        val initialReq = S3Client.buildStreamRequest(stream.server, stream.relativePath, "GET")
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
    NetworkProtocol.SMB,
    NetworkProtocol.FTP,
    NetworkProtocol.SFTP,
    NetworkProtocol.NFS,
    -> null
}

private fun isSensitiveAuthHeader(name: String): Boolean {
    val lower = name.lowercase(Locale.US)
    return lower == "authorization" || lower == "x-emby-authorization" || lower == "x-emby-token"
}
