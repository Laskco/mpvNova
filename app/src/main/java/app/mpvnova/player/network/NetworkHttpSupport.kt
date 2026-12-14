package app.mpvnova.player.network

import android.annotation.SuppressLint
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 20_000
private const val MAX_REDIRECTS = 5
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_REDIRECT_MIN = 300
private const val HTTP_REDIRECT_MAX = 399
private const val HTTP_NOT_MODIFIED = 304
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

    fun openAuthenticatedConnection(
        server: NetworkServer,
        urlString: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        requestBody: ByteArray? = null,
    ): HttpURLConnection {
        val initial = executeWithRedirects(
            server = server,
            urlString = urlString,
            method = method,
            headers = headers,
            requestBody = requestBody,
            authHeader = buildBasicAuthHeader(server),
        )
        if (initial.responseCode != HTTP_UNAUTHORIZED || server.guest || server.username.isBlank()) {
            return initial
        }
        val challenge = initial.getHeaderField("WWW-Authenticate").orEmpty()
        if (!challenge.startsWith("Digest ", ignoreCase = true)) {
            return initial
        }
        val requestUri = extractRequestUri(initial.url)
        val digestAuth = buildDigestAuthHeader(server, method, requestUri, challenge) ?: return initial
        initial.disconnect()
        return executeWithRedirects(
            server = server,
            urlString = urlString,
            method = method,
            headers = headers,
            requestBody = requestBody,
            authHeader = digestAuth,
        )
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

    private fun executeWithRedirects(
        server: NetworkServer,
        urlString: String,
        method: String,
        headers: Map<String, String>,
        requestBody: ByteArray?,
        authHeader: String?,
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

    private fun openSingleConnection(
        server: NetworkServer,
        urlString: String,
        method: String,
        headers: Map<String, String>,
        requestBody: ByteArray?,
        authHeader: String?,
    ): HttpURLConnection {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent", "mpvNova")
            if (authHeader != null) {
                setRequestProperty("Authorization", authHeader)
            }
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
        }
        if (conn is HttpsURLConnection && server.allowUntrustedCerts) {
            applyUntrustedTls(conn)
        }
        conn.requestMethod = method
        if (requestBody != null) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(requestBody.size)
            conn.outputStream.use { it.write(requestBody) }
        }
        return conn
    }

    fun buildInitialBasicAuthHeader(server: NetworkServer): String? = buildBasicAuthHeader(server)

    fun buildDigestResponseHeader(
        server: NetworkServer,
        method: String,
        uri: String,
        challenge: String,
    ): String? = buildDigestAuthHeader(server, method, uri, challenge)

    fun createUntrustedSslContext(): SSLContext {
        val trustAll = createTrustAllManager()
        try {
            return SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(trustAll), secureRandom)
            }
        } catch (e: GeneralSecurityException) {
            throw IOException("Failed to initialize custom TLS context", e)
        }
    }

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
        val qop = qopRaw.split(',').map { it.trim() }.firstOrNull { it == "auth" }
        val rawAlg = params["algorithm"]?.uppercase(Locale.US) ?: "MD5"
        val hashAlg = when {
            rawAlg.startsWith("SHA-256") -> "SHA-256"
            else -> "MD5"
        }
        val ha1 = digestHex(hashAlg, "${server.username}:$realm:${server.password}")
        val ha2 = digestHex(hashAlg, "$method:$uri")
        val nc = "00000001"
        val cnonce = randomHex(DIGEST_NONCE_BYTES)
        val response = if (qop != null) {
            digestHex(hashAlg, "$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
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
        if (origin == null) return true
        val candidate = runCatching { URI(candidateUrl) }.getOrNull() ?: return false
        return origin.host.equals(candidate.host, ignoreCase = true) && origin.port == candidate.port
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

    private fun escapeQuoted(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager", "BadHostnameVerifier")
    private fun applyUntrustedTls(conn: HttpsURLConnection) {
        conn.sslSocketFactory = createUntrustedSslContext().socketFactory
        conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun createTrustAllManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
