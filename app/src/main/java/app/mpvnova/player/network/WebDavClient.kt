package app.mpvnova.player.network

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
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
private const val HTTP_UNAUTHORIZED = 401
private const val HEX_RADIX = 16
private const val STREAM_BUFFER_SIZE = 16 * 1024
private const val MAX_XML_BYTES = 8 * 1024 * 1024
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
        val headers: Map<String, String>,
        val body: ByteArray,
        val finalUrl: String,
    )

    private fun executePropfind(server: NetworkServer, initialUrl: String): RawHttpResponse {
        val initialAuth = NetworkHttpSupport.buildInitialBasicAuthHeader(server)
        val first = executePropfindWithRedirects(server, initialUrl, initialAuth)
        if (first.statusCode != HTTP_UNAUTHORIZED || server.guest || server.username.isBlank()) {
            return first
        }
        val challenge = first.headers["www-authenticate"].orEmpty()
        if (!challenge.startsWith("Digest ", ignoreCase = true)) {
            return first
        }
        val uri = URI(first.finalUrl)
        val requestTarget = buildRequestTarget(uri)
        val digestAuth = NetworkHttpSupport.buildDigestResponseHeader(
            server = server,
            method = "PROPFIND",
            uri = requestTarget,
            challenge = challenge,
        ) ?: return first
        return executePropfindWithRedirects(server, first.finalUrl, digestAuth)
    }

    private fun executePropfindWithRedirects(
        server: NetworkServer,
        startUrl: String,
        authHeader: String?,
    ): RawHttpResponse {
        var currentUrl = startUrl
        val originUri = URI(startUrl)
        for (hop in 0..MAX_PROPFIND_REDIRECTS) {
            val uri = URI(currentUrl)
            val sendAuth = uri.host.equals(originUri.host, ignoreCase = true) && uri.port == originUri.port
            val resp = sendSinglePropfind(server, uri, if (sendAuth) authHeader else null)
            val location = resp.headers["location"]
            if (resp.statusCode !in HTTP_REDIRECT_MIN..HTTP_REDIRECT_MAX ||
                location.isNullOrBlank() ||
                hop == MAX_PROPFIND_REDIRECTS
            ) {
                return resp
            }
            currentUrl = uri.resolve(location).toString()
        }
        throw IOException("Too many WebDAV redirects")
    }

    private fun sendSinglePropfind(
        server: NetworkServer,
        uri: URI,
        authHeader: String?,
    ): RawHttpResponse {
        val isHttps = uri.scheme.equals("https", ignoreCase = true)
        val host = uri.host ?: throw IOException("Missing WebDAV host")
        val port = uri.port.takeIf { it > 0 } ?: if (isHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val bodyBytes = PROPFIND_BODY.toByteArray(Charsets.UTF_8)
        val requestText = buildPropfindRequest(uri, host, port, isHttps, authHeader, bodyBytes.size)
        val headerBytes = requestText.toByteArray(Charsets.US_ASCII)
        val combined = ByteArray(headerBytes.size + bodyBytes.size).apply {
            System.arraycopy(headerBytes, 0, this, 0, headerBytes.size)
            System.arraycopy(bodyBytes, 0, this, headerBytes.size, bodyBytes.size)
        }
        openSocket(host, port, isHttps, server.allowUntrustedCerts).use { socket ->
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            socket.tcpNoDelay = true
            val out = socket.getOutputStream()
            out.write(combined)
            out.flush()
            val input = BufferedInputStream(socket.getInputStream(), STREAM_BUFFER_SIZE)
            return readHttpResponse(input, uri.toString())
        }
    }

    private fun openSocket(host: String, port: Int, isHttps: Boolean, allowUntrusted: Boolean): Socket {
        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(host, port), SOCKET_CONNECT_TIMEOUT_MS)
        if (!isHttps) return rawSocket
        val factory: SSLSocketFactory = if (allowUntrusted) {
            NetworkHttpSupport.createUntrustedSslContext().socketFactory
        } else {
            SSLSocketFactory.getDefault() as SSLSocketFactory
        }
        val sslSocket = factory.createSocket(rawSocket, host, port, true) as SSLSocket
        sslSocket.startHandshake()
        if (!allowUntrusted && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sslSocket.session)) {
            sslSocket.close()
            throw IOException("TLS hostname verification failed for $host")
        }
        return sslSocket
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
        val statusLine = readAsciiLine(input) ?: throw IOException("Empty WebDAV response")
        val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw IOException("Malformed HTTP status line: $statusLine")
        val headers = LinkedHashMap<String, String>()
        var line = readAsciiLine(input)
        while (!line.isNullOrEmpty()) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
            line = readAsciiLine(input)
        }
        val rawBody = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> readChunkedBody(input)
            headers["content-length"] != null -> readFixedBody(input, headers["content-length"]?.toLongOrNull() ?: 0L)
            else -> readUntilEof(input)
        }
        val decodedBody = if (headers["content-encoding"]?.equals("gzip", ignoreCase = true) == true &&
            rawBody.isNotEmpty()
        ) {
            GZIPInputStream(ByteArrayInputStream(rawBody)).use { it.readBytes() }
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
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("US-ASCII")
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        var chunkSize = nextChunkSize(input)
        while (chunkSize > 0) {
            copyExact(input, out, chunkSize.toLong())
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
        return sizeToken.toIntOrNull(HEX_RADIX) ?: throw IOException("Invalid chunk size: $sizeToken")
    }

    private fun readFixedBody(input: InputStream, length: Long): ByteArray {
        if (length <= 0L) return ByteArray(0)
        val out = ByteArrayOutputStream(length.coerceAtMost(MAX_XML_BYTES.toLong()).toInt())
        copyExact(input, out, length)
        return out.toByteArray()
    }

    private fun readUntilEof(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_BUFFER_SIZE)
        var total = 0
        while (total < MAX_XML_BYTES) {
            val read = input.read(buf)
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
            if (read < 0) break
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
        val requestedDecodedPath = normalizeUrlPath(URI(finalUrl).rawPath.orEmpty())
        val baseDecodedPath = normalizeUrlPath(URI(server.buildHttpBaseUrl()).rawPath.orEmpty())
        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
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
            val displayName = firstDescendantText(responseEl, "displayname")
            val isCollection = hasDescendantTag(responseEl, "collection")
            val contentLength = firstDescendantText(responseEl, "getcontentlength").toLongOrNull() ?: -1L
            val lastModifiedMs = parseHttpDate(firstDescendantText(responseEl, "getlastmodified"))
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
        if (href.isBlank()) return null
        val rawHrefPath = runCatching { URI(href).rawPath }.getOrNull().orEmpty().ifEmpty { href }
        val decodedHrefPath = normalizeUrlPath(rawHrefPath)
        if (decodedHrefPath == requestedDecodedPath) return null
        val isDir = isCollection || href.endsWith('/')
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
