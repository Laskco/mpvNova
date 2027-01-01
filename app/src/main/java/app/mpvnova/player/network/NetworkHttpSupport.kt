package app.mpvnova.player.network

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 20_000
private const val MAX_REDIRECTS = 5
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_REDIRECT_MIN = 300
private const val HTTP_REDIRECT_MAX = 399
private const val HTTP_NOT_MODIFIED = 304
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val DIGEST_NONCE_BYTES = 8
private const val HEX_CHARS = "0123456789abcdef"
private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
private const val BASE64_GROUP_BYTES = 3
private const val BASE64_GROUP_CHARS = 4
private const val BASE64_SHIFT_1 = 2
private const val BASE64_SHIFT_2 = 4
private const val BASE64_SHIFT_3 = 6
private const val BASE64_MASK_2 = 0x03
private const val BASE64_MASK_4 = 0x0F
private const val BASE64_MASK_6 = 0x3F
private val DIGEST_PARAM_REGEX = Regex("""([a-zA-Z0-9_-]+)\s*=\s*(?:"([^"]*)"|([^,\s]*))""")

internal object NetworkHttpSupport {
    private val secureRandom = SecureRandom()

    @Suppress("LongParameterList")
    fun openAuthenticatedConnection(
        server: NetworkServer,
        urlString: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        requestBody: ByteArray? = null,
        timeoutMs: Int? = null,
    ): HttpURLConnection {
        val initial = executeWithRedirects(
            server = server,
            urlString = urlString,
            method = method,
            headers = headers,
            requestBody = requestBody,
            authHeader = buildInitialBasicAuthHeader(server),
            timeoutMs = timeoutMs,
        )
        if (initial.responseCode != HTTP_UNAUTHORIZED || server.guest || server.username.isBlank()) {
            return initial
        }
        val challenges = collectWwwAuthenticateHeaders(initial)
        val digestChallenge = findDigestChallenge(challenges)
        if (digestChallenge != null) {
            val retryUrl = initial.url.toString()
            val requestUri = extractRequestUri(initial.url)
            val digestAuth = buildDigestAuthHeader(server, method, requestUri, digestChallenge) ?: return initial
            initial.disconnect()
            return executeWithRedirects(
                server = server,
                urlString = retryUrl,
                method = method,
                headers = headers,
                requestBody = requestBody,
                authHeader = digestAuth,
                timeoutMs = timeoutMs,
            )
        }
        if (challenges.any { it.startsWith("Basic", ignoreCase = true) } &&
            buildInitialBasicAuthHeader(server) == null
        ) {
            val basicAuth = buildBasicAuthHeader(server) ?: return initial
            val retryUrl = initial.url.toString()
            initial.disconnect()
            return executeWithRedirects(
                server = server,
                urlString = retryUrl,
                method = method,
                headers = headers,
                requestBody = requestBody,
                authHeader = basicAuth,
                timeoutMs = timeoutMs,
            )
        }
        return initial
    }

    fun buildInitialAuthHeaders(server: NetworkServer): Map<String, String> {
        val auth = buildInitialBasicAuthHeader(server) ?: return emptyMap()
        return mapOf("Authorization" to auth)
    }

    fun buildTargetUrl(server: NetworkServer, relativePath: String, isDirectory: Boolean = false): String {
        val base = server.buildHttpBaseUrl()
        val clean = NetworkModels.normalizeRelativePath(relativePath)
        if (clean.isEmpty()) return base
        val encoded = NetworkModels.encodePathSegments(clean)
        return if (isDirectory) "$base$encoded/" else "$base$encoded"
    }

    fun parseHttpContentLength(conn: HttpURLConnection): Long {
        val contentRange = conn.getHeaderField("Content-Range")
        if (!contentRange.isNullOrBlank()) {
            val totalPart = contentRange.substringAfter('/', "").trim()
            totalPart.toLongOrNull()?.takeIf { it >= 0L }?.let { return it }
        }
        val headerVal = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull()
        return headerVal?.takeIf { it >= 0L } ?: -1L
    }

    @Suppress("LongParameterList")
    private fun executeWithRedirects(
        server: NetworkServer,
        urlString: String,
        method: String,
        headers: Map<String, String>,
        requestBody: ByteArray?,
        authHeader: String?,
        timeoutMs: Int? = null,
    ): HttpURLConnection {
        var currentUrl = urlString
        val originUri = runCatching { URI(urlString) }.getOrNull()
        for (hop in 0..MAX_REDIRECTS) {
            val sendAuth = shouldAttachAuth(originUri, currentUrl)
            val conn = openSingleConnection(
                server = server,
                urlString = currentUrl,
                method = method,
                headers = headers,
                requestBody = requestBody,
                authHeader = if (sendAuth) authHeader else null,
                timeoutMs = timeoutMs,
            )
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            if (!isRedirect(code) || location.isNullOrBlank() || hop == MAX_REDIRECTS) {
                return conn
            }
            val nextUrl = resolveRedirectUrl(currentUrl, location)
            conn.disconnect()
            currentUrl = nextUrl
        }
        throw IOException("Too many HTTP redirects")
    }

    @Suppress("LongParameterList")
    private fun openSingleConnection(
        server: NetworkServer,
        urlString: String,
        method: String,
        headers: Map<String, String>,
        requestBody: ByteArray?,
        authHeader: String?,
        timeoutMs: Int? = null,
    ): HttpURLConnection {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs ?: CONNECT_TIMEOUT_MS
            readTimeout = timeoutMs ?: READ_TIMEOUT_MS
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent", "mpvNova")
            if (authHeader != null) {
                setRequestProperty("Authorization", authHeader)
            }
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
        }
        conn.requestMethod = method
        if (requestBody != null) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(requestBody.size)
            conn.outputStream.use { it.write(requestBody) }
        }
        return conn
    }

    fun buildInitialBasicAuthHeader(server: NetworkServer): String? =
        if (server.useHttps) buildBasicAuthHeader(server) else null

    fun buildBasicChallengeHeader(server: NetworkServer): String? = buildBasicAuthHeader(server)

    fun findDigestChallenge(challenges: List<String>): String? =
        challenges.firstOrNull { it.trim().startsWith("Digest ", ignoreCase = true) }?.trim()

    fun isSameOriginForAuth(origin: URI?, candidate: URI?): Boolean {
        if (origin == null || candidate == null) return false
        val originScheme = origin.scheme?.lowercase(Locale.US) ?: return false
        val candidateScheme = candidate.scheme?.lowercase(Locale.US) ?: return false
        if (originScheme == "https" && candidateScheme != "https") return false
        if (originScheme != candidateScheme && !(originScheme == "http" && candidateScheme == "https")) {
            return false
        }
        val originPort = normalizedPort(originScheme, origin.port)
        val candidatePort = normalizedPort(candidateScheme, candidate.port)
        return origin.host.equals(candidate.host, ignoreCase = true) && originPort == candidatePort
    }

    fun normalizedPort(scheme: String, port: Int): Int =
        if (port > 0) port else if (scheme.equals("https", ignoreCase = true)) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT

    private fun collectWwwAuthenticateHeaders(conn: HttpURLConnection): List<String> =
        conn.headerFields.entries
            .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
            .flatMap { it.value.orEmpty() }
            .filter { it.isNotBlank() }

    fun buildDigestResponseHeader(
        server: NetworkServer,
        method: String,
        uri: String,
        challenge: String,
    ): String? = buildDigestAuthHeader(server, method, uri, challenge)

    private fun buildBasicAuthHeader(server: NetworkServer): String? {
        if (server.guest || server.username.isBlank()) return null
        val raw = "${server.username}:${server.password}"
        val encoded = encodeBase64(raw.toByteArray(Charsets.UTF_8))
        return "Basic $encoded"
    }

    private fun encodeBase64(input: ByteArray): String {
        val alphabet = BASE64_ALPHABET
        val out = StringBuilder(((input.size + 2) / BASE64_GROUP_BYTES) * BASE64_GROUP_CHARS)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and BYTE_MASK
            val hasB1 = i + 1 < input.size
            val hasB2 = i + 2 < input.size
            val b1 = if (hasB1) input[i + 1].toInt() and BYTE_MASK else 0
            val b2 = if (hasB2) input[i + 2].toInt() and BYTE_MASK else 0
            out.append(alphabet[b0 ushr BASE64_SHIFT_1])
            out.append(alphabet[((b0 and BASE64_MASK_2) shl BASE64_SHIFT_2) or (b1 ushr BASE64_SHIFT_2)])
            out.append(
                if (hasB1) {
                    alphabet[((b1 and BASE64_MASK_4) shl 2) or (b2 ushr BASE64_SHIFT_3)]
                } else {
                    '='
                },
            )
            out.append(if (hasB2) alphabet[b2 and BASE64_MASK_6] else '=')
            i += BASE64_GROUP_BYTES
        }
        return out.toString()
    }

    private fun buildDigestAuthHeader(
        server: NetworkServer,
        method: String,
        uri: String,
        challenge: String,
    ): String? {
        val params = parseDigestParams(challenge)
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val qopRaw = params["qop"].orEmpty()
        val qop = qopRaw.split(',').map { it.trim() }.firstOrNull { it.equals("auth", ignoreCase = true) }
        val rawAlg = params["algorithm"]?.uppercase(Locale.US) ?: "MD5"
        val isSess = rawAlg.endsWith("-SESS")
        val hashAlg = when (rawAlg) {
            "MD5", "MD5-SESS" -> "MD5"
            "SHA-256", "SHA-256-SESS" -> "SHA-256"
            else -> return null
        }
        val nc = "00000001"
        val cnonce = randomHex(DIGEST_NONCE_BYTES)
        val baseHa1 = digestHex(hashAlg, "${server.username}:$realm:${server.password}")
        val ha1 = if (isSess) digestHex(hashAlg, "$baseHa1:$nonce:$cnonce") else baseHa1
        val ha2 = digestHex(hashAlg, "$method:$uri")
        val response = if (qop != null) {
            digestHex(hashAlg, "$ha1:$nonce:$nc:$cnonce:auth:$ha2")
        } else {
            digestHex(hashAlg, "$ha1:$nonce:$ha2")
        }
        return buildString {
            append("Digest username=\"").append(escapeQuoted(server.username)).append('"')
            append(", realm=\"").append(escapeQuoted(realm)).append('"')
            append(", nonce=\"").append(escapeQuoted(nonce)).append('"')
            append(", uri=\"").append(escapeQuoted(uri)).append('"')
            append(", response=\"").append(response).append('"')
            if (qop != null) {
                append(", qop=").append(qop)
                append(", nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append('"')
            }
            params["opaque"]?.let { append(", opaque=\"").append(escapeQuoted(it)).append('"') }
            if (params.containsKey("algorithm")) {
                append(", algorithm=").append(params["algorithm"])
            }
        }
    }

    private fun parseDigestParams(challenge: String): Map<String, String> {
        val body = challenge.substringAfter(' ', "")
        val result = LinkedHashMap<String, String>()
        DIGEST_PARAM_REGEX.findAll(body).forEach { match ->
            val key = match.groupValues[1].lowercase(Locale.US)
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
            result[key] = value
        }
        return result
    }

    private fun extractRequestUri(url: URL): String {
        val path = url.path.ifEmpty { "/" }
        val query = url.query
        return if (query.isNullOrEmpty()) path else "$path?$query"
    }

    private fun shouldAttachAuth(origin: URI?, candidateUrl: String): Boolean {
        val candidate = runCatching { URI(candidateUrl) }.getOrNull()
        return isSameOriginForAuth(origin, candidate)
    }

    private fun isRedirect(code: Int): Boolean =
        code in HTTP_REDIRECT_MIN..HTTP_REDIRECT_MAX && code != HTTP_NOT_MODIFIED

    private fun resolveRedirectUrl(currentUrl: String, location: String): String =
        runCatching { URI(currentUrl).resolve(location).toString() }.getOrDefault(location)

    private fun digestHex(algorithm: String, input: String): String {
        val bytes = MessageDigest.getInstance(algorithm).digest(input.toByteArray(Charsets.UTF_8))
        return bytesToHex(bytes)
    }

    private fun randomHex(byteCount: Int): String {
        val buf = ByteArray(byteCount)
        secureRandom.nextBytes(buf)
        return bytesToHex(buf)
    }

    private fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        bytes.forEach { byte ->
            val v = byte.toInt() and BYTE_MASK
            append(HEX_CHARS[v ushr HIGH_NIBBLE_SHIFT])
            append(HEX_CHARS[v and LOW_NIBBLE_MASK])
        }
    }

    private fun escapeQuoted(value: String): String = value
        .replace("\r", "")
        .replace("\n", "")
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
}
