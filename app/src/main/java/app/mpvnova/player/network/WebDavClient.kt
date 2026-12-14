package app.mpvnova.player.network

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URISyntaxException
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

private const val SOCKET_CONNECT_TIMEOUT_MS = 10_000
private const val SOCKET_READ_TIMEOUT_MS = 20_000
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val MAX_PROPFIND_REDIRECTS = 5
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val HTTP_REDIRECT_MIN = 300
private const val HTTP_REDIRECT_MAX = 399
private const val HTTP_NOT_MODIFIED = 304
private const val HTTP_INFO_MIN = 100
private const val HTTP_INFO_MAX = 199
private const val HTTP_UNAUTHORIZED = 401
private const val HEX_RADIX = 16
private const val STREAM_BUFFER_SIZE = 16 * 1024
private const val MAX_HEADER_LINE_BYTES = 16 * 1024
private const val MAX_XML_BYTES = 8 * 1024 * 1024
private val IGNORED_DAV_HREFS = setOf(".", "./", "..", "../")
private const val PROPFIND_BODY =
    "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<D:propfind xmlns:D=\"DAV:\"><D:prop>" +
        "<D:displayname/><D:resourcetype/><D:getcontentlength/><D:getlastmodified/>" +
        "</D:prop></D:propfind>"

internal object WebDavClient {
    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val targetUrl = NetworkHttpSupport.buildTargetUrl(server, relativePath, isDirectory = true)
        val response = executePropfind(server, targetUrl)
        if (response.statusCode !in HTTP_OK_MIN..HTTP_OK_MAX) {
            throw IOException("WebDAV PROPFIND failed (HTTP ${response.statusCode})")
        }
        return parsePropfindXml(response.body, server, relativePath, response.finalUrl)
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val started = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsedMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        return NetworkTestResult(
            success = true,
            message = "Connected (${entries.size} items, ${elapsedMs}ms)",
        )
    }

    private data class RawHttpResponse(
        val statusCode: Int,
        val headers: Map<String, List<String>>,
        val body: ByteArray,
        val finalUrl: String,
    ) {
        fun firstHeader(name: String): String? = headers[name.lowercase(Locale.US)]?.firstOrNull()
        fun allHeaders(name: String): List<String> = headers[name.lowercase(Locale.US)].orEmpty()
    }

    private fun executePropfind(server: NetworkServer, initialUrl: String): RawHttpResponse {
        val initialAuth = NetworkHttpSupport.buildInitialBasicAuthHeader(server)
        val first = executePropfindWithRedirects(server, initialUrl, initialAuth)
        if (first.statusCode != HTTP_UNAUTHORIZED || server.guest || server.username.isBlank()) {
            return first
        }
        val challenges = first.allHeaders("www-authenticate")
        val digestChallenge = NetworkHttpSupport.findDigestChallenge(challenges)
        if (digestChallenge != null) {
            val uri = parseUriOrThrow(first.finalUrl)
            val requestTarget = buildRequestTarget(uri)
            val digestAuth = NetworkHttpSupport.buildDigestResponseHeader(
                server = server,
                method = "PROPFIND",
                uri = requestTarget,
                challenge = digestChallenge,
            ) ?: return first
            return executePropfindWithRedirects(server, first.finalUrl, digestAuth)
        }
        if (initialAuth == null && challenges.any { it.trim().startsWith("Basic", ignoreCase = true) }) {
            val basicAuth = NetworkHttpSupport.buildBasicChallengeHeader(server) ?: return first
            return executePropfindWithRedirects(server, first.finalUrl, basicAuth)
        }
        return first
    }

    private fun executePropfindWithRedirects(
        server: NetworkServer,
        startUrl: String,
        authHeader: String?,
    ): RawHttpResponse {
        var currentUrl = startUrl
        val originUri = parseUriOrThrow(startUrl)
        for (hop in 0..MAX_PROPFIND_REDIRECTS) {
            val uri = parseUriOrThrow(currentUrl)
            val sendAuth = NetworkHttpSupport.isSameOriginForAuth(originUri, uri)
            val resp = sendSinglePropfind(server, uri, if (sendAuth) authHeader else null)
            val location = resp.firstHeader("location")
            val isRedirect = resp.statusCode in HTTP_REDIRECT_MIN..HTTP_REDIRECT_MAX &&
                resp.statusCode != HTTP_NOT_MODIFIED
            if (!isRedirect || location.isNullOrBlank() || hop == MAX_PROPFIND_REDIRECTS) {
                return resp
            }
            currentUrl = try {
                uri.resolve(location).toString()
            } catch (e: IllegalArgumentException) {
                throw IOException("Invalid WebDAV redirect URL", e)
            }
        }
        throw IOException("Too many WebDAV redirects")
    }

    private fun parseUriOrThrow(url: String): URI = try {
        URI(url)
    } catch (e: URISyntaxException) {
        throw IOException("Invalid WebDAV URL", e)
    }

    private fun sendSinglePropfind(
        server: NetworkServer,
        uri: URI,
        authHeader: String?,
    ): RawHttpResponse {
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "http" && scheme != "https") {
            throw IOException("Unsupported WebDAV URL scheme: $scheme")
        }
        val isHttps = scheme == "https"
        val host = uri.host ?: throw IOException("Missing WebDAV host")
        val port = uri.port.takeIf { it > 0 } ?: if (isHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val bodyBytes = PROPFIND_BODY.toByteArray(Charsets.UTF_8)
        val requestText = buildPropfindRequest(uri, host, port, isHttps, authHeader, bodyBytes.size)
        val headerBytes = requestText.toByteArray(Charsets.US_ASCII)
        val combined = ByteArray(headerBytes.size + bodyBytes.size).apply {
            System.arraycopy(headerBytes, 0, this, 0, headerBytes.size)
            System.arraycopy(bodyBytes, 0, this, headerBytes.size, bodyBytes.size)
        }
        openSocket(host, port, isHttps).use { socket ->
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            socket.tcpNoDelay = true
            val out = socket.getOutputStream()
            out.write(combined)
            out.flush()
            val input = BufferedInputStream(socket.getInputStream(), STREAM_BUFFER_SIZE)
            return readHttpResponse(input, uri.toString())
        }
    }

    private fun openSocket(host: String, port: Int, isHttps: Boolean): Socket {
        val bareHost = host.removePrefix("[").removeSuffix("]")
        val rawSocket = Socket()
        try {
            rawSocket.connect(InetSocketAddress(bareHost, port), SOCKET_CONNECT_TIMEOUT_MS)
            rawSocket.soTimeout = SOCKET_READ_TIMEOUT_MS
            return if (isHttps) wrapSslSocket(rawSocket, bareHost, port) else rawSocket
        } catch (e: IOException) {
            closeQuietly(rawSocket)
            throw e
        }
    }

    private fun wrapSslSocket(rawSocket: Socket, bareHost: String, port: Int): SSLSocket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val sslSocket = factory.createSocket(rawSocket, bareHost, port, true) as SSLSocket
        try {
            sslSocket.soTimeout = SOCKET_READ_TIMEOUT_MS
            sslSocket.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(bareHost, sslSocket.session)) {
                throw IOException("TLS hostname verification failed for $bareHost")
            }
            return sslSocket
        } catch (e: IOException) {
            closeQuietly(sslSocket)
            throw e
        }
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
            // Ignore close errors during cleanup.
        }
    }

    private fun buildPropfindRequest(
        uri: URI,
        host: String,
        port: Int,
        isHttps: Boolean,
        authHeader: String?,
        bodyLength: Int,
    ): String {
        val defaultPort = if (isHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val hostHeader = if (port == defaultPort) host else "$host:$port"
        return buildString {
            append("PROPFIND ").append(buildRequestTarget(uri)).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("User-Agent: mpvNova\r\n")
            append("Depth: 1\r\n")
            append("Content-Type: application/xml; charset=utf-8\r\n")
            append("Accept: application/xml, text/xml\r\n")
            append("Accept-Encoding: gzip\r\n")
            append("Content-Length: ").append(bodyLength).append("\r\n")
            if (authHeader != null) {
                append("Authorization: ").append(authHeader).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
    }

    private fun buildRequestTarget(uri: URI): String {
        val rawPath = uri.rawPath.orEmpty().ifEmpty { "/" }
        val rawQuery = uri.rawQuery
        return if (rawQuery.isNullOrEmpty()) rawPath else "$rawPath?$rawQuery"
    }

    private fun readHttpResponse(input: BufferedInputStream, finalUrl: String): RawHttpResponse {
        var statusCode: Int
        val headers = LinkedHashMap<String, MutableList<String>>()
        while (true) {
            headers.clear()
            val statusLine = readAsciiLine(input) ?: throw IOException("Empty WebDAV response")
            statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed HTTP status line: $statusLine")
            var line = readAsciiLine(input)
            while (!line.isNullOrEmpty()) {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers.getOrPut(key) { ArrayList() }.add(value)
                }
                line = readAsciiLine(input)
            }
            if (statusCode !in HTTP_INFO_MIN..HTTP_INFO_MAX) break
        }
        val transferEncoding = headers["transfer-encoding"]?.joinToString(",")
        val contentLength = headers["content-length"]?.firstOrNull()
        val rawBody = when {
            transferEncoding?.contains("chunked", ignoreCase = true) == true -> readChunkedBody(input)
            contentLength != null -> readFixedBody(input, contentLength.toLongOrNull() ?: 0L)
            else -> readBounded(input, MAX_XML_BYTES)
        }
        val isGzip = headers["content-encoding"]?.firstOrNull()?.equals("gzip", ignoreCase = true) == true
        val decodedBody = if (isGzip && rawBody.isNotEmpty()) {
            GZIPInputStream(ByteArrayInputStream(rawBody)).use { readBounded(it, MAX_XML_BYTES) }
        } else {
            rawBody
        }
        return RawHttpResponse(statusCode, headers, decodedBody, finalUrl)
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (sawAny) out.toString("US-ASCII") else null
            sawAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (out.size() >= MAX_HEADER_LINE_BYTES) {
                    throw IOException("HTTP response header line too long")
                }
                out.write(b)
            }
        }
        return out.toString("US-ASCII")
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        var total = 0L
        var chunkSize = nextChunkSize(input)
        while (chunkSize > 0) {
            if (total + chunkSize > MAX_XML_BYTES) {
                throw IOException("WebDAV response exceeds maximum supported size")
            }
            copyExact(input, out, chunkSize.toLong())
            total += chunkSize
            readAsciiLine(input)
            chunkSize = nextChunkSize(input)
        }
        return out.toByteArray()
    }

    private fun nextChunkSize(input: InputStream): Int {
        var line = readAsciiLine(input)
        while (line != null && line.trim().isEmpty()) {
            line = readAsciiLine(input)
        }
        val sizeToken = line?.substringBefore(';')?.trim() ?: return 0
        val parsed = sizeToken.toIntOrNull(HEX_RADIX) ?: throw IOException("Invalid chunk size: $sizeToken")
        if (parsed < 0) throw IOException("Negative chunk size: $sizeToken")
        return parsed
    }

    private fun readFixedBody(input: InputStream, length: Long): ByteArray {
        if (length <= 0L) return ByteArray(0)
        if (length > MAX_XML_BYTES.toLong()) {
            throw IOException("WebDAV response exceeds maximum supported size")
        }
        val out = ByteArrayOutputStream(length.toInt())
        copyExact(input, out, length)
        return out.toByteArray()
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_BUFFER_SIZE)
        var total = 0
        while (total < maxBytes) {
            val toRead = (maxBytes - total).coerceAtMost(buf.size)
            val read = input.read(buf, 0, toRead)
            if (read < 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun copyExact(input: InputStream, out: ByteArrayOutputStream, count: Long) {
        val buf = ByteArray(STREAM_BUFFER_SIZE)
        var remaining = count
        while (remaining > 0L) {
            val toRead = remaining.coerceAtMost(buf.size.toLong()).toInt()
            val read = input.read(buf, 0, toRead)
            if (read < 0) throw EOFException("Unexpected end of WebDAV response body")
            out.write(buf, 0, read)
            remaining -= read
        }
    }

    private fun parsePropfindXml(
        xmlBytes: ByteArray,
        server: NetworkServer,
        requestedRelativePath: String,
        finalUrl: String,
    ): List<NetworkEntry> {
        val requestedDecodedPath = normalizeUrlPath(parseUriOrThrow(finalUrl).rawPath.orEmpty())
        val baseDecodedPath = normalizeUrlPath(parseUriOrThrow(server.buildHttpBaseUrl()).rawPath.orEmpty())
        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                try {
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                } catch (_: ParserConfigurationException) {
                    // Android Expat DOM lacks this Xerces feature; EntityResolver blocks external refs.
                } catch (_: UnsupportedOperationException) {
                    // Ignore unsupported parser feature on Android DOM implementations.
                }
            }
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver(EntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) })
            }
            builder.parse(ByteArrayInputStream(xmlBytes))
        } catch (e: ParserConfigurationException) {
            throw IOException("Failed to configure WebDAV XML parser", e)
        } catch (e: SAXException) {
            throw IOException("Failed to parse WebDAV XML response", e)
        }
        val entries = ArrayList<NetworkEntry>()
        val responses = document.getElementsByTagNameNS("*", "response")
        for (i in 0 until responses.length) {
            val responseEl = responses.item(i) as? Element ?: continue
            val href = firstDescendantText(responseEl, "href")
            val okProp = findOkPropElement(responseEl) ?: responseEl
            val displayName = firstDescendantText(okProp, "displayname")
            val isCollection = hasDescendantTag(okProp, "collection")
            val contentLength = firstDescendantText(okProp, "getcontentlength").toLongOrNull() ?: -1L
            val lastModifiedMs = parseHttpDate(firstDescendantText(okProp, "getlastmodified"))
            buildDavEntry(
                href = href,
                displayName = displayName,
                isCollection = isCollection,
                contentLength = contentLength,
                lastModifiedMs = lastModifiedMs,
                requestedDecodedPath = requestedDecodedPath,
                baseDecodedPath = baseDecodedPath,
                requestedRelativePath = requestedRelativePath,
            )?.let(entries::add)
        }
        return entries
    }

    private fun findOkPropElement(responseEl: Element): Element? {
        val propstats = responseEl.getElementsByTagNameNS("*", "propstat")
        for (i in 0 until propstats.length) {
            val ps = propstats.item(i) as? Element ?: continue
            val status = firstDescendantText(ps, "status")
            val code = status.split(' ').getOrNull(1)?.toIntOrNull()
            if (code == null || code in HTTP_OK_MIN..HTTP_OK_MAX) {
                val props = ps.getElementsByTagNameNS("*", "prop")
                if (props.length > 0) return props.item(0) as? Element
            }
        }
        return null
    }

    private fun firstDescendantText(parent: Element, localName: String): String {
        val nodes = parent.getElementsByTagNameNS("*", localName)
        if (nodes.length == 0) return ""
        val node: Node? = nodes.item(0)
        return node?.textContent?.trim().orEmpty()
    }

    private fun hasDescendantTag(parent: Element, localName: String): Boolean =
        parent.getElementsByTagNameNS("*", localName).length > 0

    private fun buildDavEntry(
        href: String,
        displayName: String,
        isCollection: Boolean,
        contentLength: Long,
        lastModifiedMs: Long,
        requestedDecodedPath: String,
        baseDecodedPath: String,
        requestedRelativePath: String,
    ): NetworkEntry? {
        val trimmedHref = href.trim()
        if (trimmedHref.isEmpty() || trimmedHref in IGNORED_DAV_HREFS) {
            return null
        }
        val safeHref = trimmedHref.replace(" ", "%20").replace("[", "%5B").replace("]", "%5D")
        val rawHrefPath = runCatching { URI(safeHref).rawPath }.getOrNull().orEmpty().ifEmpty { trimmedHref }
        val decodedHrefPath = normalizeUrlPath(rawHrefPath)
        if (decodedHrefPath == requestedDecodedPath) return null
        val isDir = isCollection || trimmedHref.endsWith('/')
        val relative = computeRelativePath(decodedHrefPath, baseDecodedPath, requestedRelativePath)
        val fallbackName = relative.substringAfterLast('/')
        val name = displayName.trim().ifEmpty { fallbackName }.trimEnd('/')
        if (name.isEmpty()) return null
        return NetworkEntry(
            name = name,
            path = relative,
            isDirectory = isDir,
            sizeBytes = if (isDir) -1L else contentLength,
            modifiedAtMs = lastModifiedMs,
        )
    }

    private fun computeRelativePath(
        decodedHrefPath: String,
        baseDecodedPath: String,
        requestedRelativePath: String,
    ): String {
        if (baseDecodedPath.isNotEmpty() && decodedHrefPath.startsWith("$baseDecodedPath/")) {
            return NetworkModels.normalizeRelativePath(decodedHrefPath.removePrefix("$baseDecodedPath/"))
        }
        val leaf = decodedHrefPath.substringAfterLast('/')
        return NetworkModels.joinRelativePath(requestedRelativePath, leaf)
    }

    private fun normalizeUrlPath(rawPath: String): String {
        val decoded = rawPath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { NetworkModels.percentDecodeSegment(it) }
        return NetworkModels.normalizeRelativePath(decoded)
    }

    private fun parseHttpDate(value: String): Long {
        if (value.isBlank()) return 0L
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        )
        for (pattern in patterns) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsed = try {
                fmt.parse(value)?.time
            } catch (_: ParseException) {
                null
            }
            if (parsed != null) return parsed
        }
        return 0L
    }
}
