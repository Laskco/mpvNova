package app.mpvnova.player.network

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val S3_CONNECT_TIMEOUT_MS = 10_000
private const val S3_READ_TIMEOUT_MS = 20_000
private const val S3_DEFAULT_REGION = "us-east-1"
private const val S3_SERVICE_NAME = "s3"
private const val S3_MAX_KEYS = 1_000
private const val S3_MAX_LIST_PAGES = 1_000
private const val S3_MAX_ENTRIES = 100_000
private const val S3_UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"
private const val S3_HTTP_OK_MIN = 200
private const val S3_HTTP_OK_MAX = 299
private const val S3_HTTP_REDIRECT_MIN = 300
private const val S3_HTTP_REDIRECT_MAX = 399
private const val S3_HTTP_NOT_MODIFIED = 304
private const val S3_MAX_REDIRECTS = 3
private const val S3_HTTP_UNAUTHORIZED = 401
private const val S3_HTTP_FORBIDDEN = 403
private const val S3_HTTP_NOT_FOUND = 404
private const val S3_ERROR_BODY_LIMIT = 4_096
private const val S3_DEFAULT_HTTP_PORT = 80
private const val S3_DEFAULT_HTTPS_PORT = 443
private const val S3_HEX_CHARS = "0123456789abcdef"
private const val S3_BYTE_MASK = 0xFF
private const val S3_HIGH_NIBBLE_SHIFT = 4
private const val S3_LOW_NIBBLE_MASK = 0x0F

internal object S3Client {
    data class S3SignedRequest(
        val url: String,
        val headers: Map<String, String>,
    )

    private data class ResolvedBucketPath(
        val bucket: String,
        val keyOrPrefix: String,
    )

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val startMs = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsedMs = System.currentTimeMillis() - startMs
        val targetLabel = server.share.trim().trim('/').ifEmpty { "buckets" }
        return NetworkTestResult(
            success = true,
            message = "Connected to $targetLabel (${entries.size} items, ${elapsedMs}ms)",
        )
    }

    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val directory = NetworkModels.normalizeRelativePath(relativePath)
        val target = resolveBucketAndPath(server, directory)
        val prefix = normalizePrefix(target.keyOrPrefix)
        val query = linkedMapOf<String, String>()
        if (target.bucket.isNotEmpty()) {
            query["delimiter"] = "/"
            query["list-type"] = "2"
            query["max-keys"] = S3_MAX_KEYS.toString()
            if (prefix.isNotEmpty()) query["prefix"] = prefix
        }

        val entries = LinkedHashMap<String, NetworkEntry>()
        val tokens = HashSet<String>()
        val uri = "/${encodeS3Path(target.bucket)}"
        while (true) {
            val next = executeSignedGet(server, uri, query) { reader ->
                parseListing(reader, target.bucket.isEmpty(), prefix, directory) { entry ->
                    entries.putIfAbsent(entry.path, entry)
                    if (entries.size > S3_MAX_ENTRIES) {
                        throw IOException("S3 listing too large. Choose a bucket or a narrower prefix.")
                    }
                }
            } ?: break
            if (!tokens.add(next) || tokens.size >= S3_MAX_LIST_PAGES) {
                throw IOException("S3 listing incomplete: invalid or excessive pagination")
            }
            query["continuation-token"] = next
        }
        return entries.values.toList()
    }

    fun buildStreamRequest(
        server: NetworkServer,
        relativePath: String,
        method: String = "GET",
    ): S3SignedRequest {
        val target = resolveBucketAndPath(server, relativePath)
        if (target.bucket.isEmpty() || target.keyOrPrefix.isEmpty()) {
            throw IOException("Invalid S3 object path")
        }
        val objectPath = "/${encodeS3Path(target.bucket)}/${encodeS3Path(target.keyOrPrefix)}"
        return buildSignedRequest(
            server = server,
            method = method,
            canonicalUri = objectPath,
            queryParams = emptyMap(),
        )
    }

    private fun executeSignedGet(
        server: NetworkServer,
        canonicalUri: String,
        queryParams: Map<String, String>,
        parse: (Reader) -> String?,
    ): String? {
        var current = S3RedirectTarget(server, canonicalUri, queryParams)
        for (hop in 0..S3_MAX_REDIRECTS) {
            val signed = buildSignedRequest(current.server, "GET", current.canonicalUri, current.queryParams)
            val conn = openSignedGetConnection(signed)
            try {
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (isFollowableRedirect(code, location, hop)) {
                    current = resolveRedirectTarget(
                        currentServer = current.server,
                        currentUrl = signed.url,
                        location = location.orEmpty(),
                        bucketRegionHeader = conn.getHeaderField("x-amz-bucket-region"),
                    )
                    continue
                }
                return readSignedGetResponse(conn, code, parse)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many S3 redirects")
    }

    private fun readSignedGetResponse(
        conn: HttpURLConnection,
        code: Int,
        parse: (Reader) -> String?,
    ): String? {
        if (code !in S3_HTTP_OK_MIN..S3_HTTP_OK_MAX) {
            throw IOException(formatS3HttpError(code, readS3ErrorBody(conn)))
        }
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use(parse)
        } catch (e: XmlPullParserException) {
            throw IOException("Invalid S3 listing: malformed XML", e)
        }
    }

    private fun openSignedGetConnection(signed: S3SignedRequest): HttpURLConnection =
        (URL(signed.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = S3_CONNECT_TIMEOUT_MS
            readTimeout = S3_READ_TIMEOUT_MS
            signed.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }

    private fun isFollowableRedirect(code: Int, location: String?, hop: Int): Boolean =
        code in S3_HTTP_REDIRECT_MIN..S3_HTTP_REDIRECT_MAX &&
            code != S3_HTTP_NOT_MODIFIED &&
            !location.isNullOrBlank() &&
            hop < S3_MAX_REDIRECTS

    private fun readS3ErrorBody(conn: HttpURLConnection): String = runCatching {
        conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val buffer = CharArray(S3_ERROR_BODY_LIMIT)
            buffer.concatToString(0, reader.read(buffer).coerceAtLeast(0))
        }.orEmpty()
    }.getOrDefault("")

    private data class S3RedirectTarget(
        val server: NetworkServer,
        val canonicalUri: String,
        val queryParams: Map<String, String>,
    )

    private fun resolveRedirectTarget(
        currentServer: NetworkServer,
        currentUrl: String,
        location: String,
        bucketRegionHeader: String?,
    ): S3RedirectTarget {
        val resolved = runCatching { URI(currentUrl).resolve(location) }.getOrNull()
        val scheme = resolved?.scheme?.lowercase(Locale.US)
        val nextHost = resolved?.host?.takeIf { it.isNotBlank() }
        val error = when {
            resolved == null -> "Invalid S3 redirect URL"
            scheme != "https" && scheme != "http" -> "Unsupported S3 redirect scheme"
            nextHost == null -> "Invalid S3 redirect host"
            !currentServer.guest && currentServer.useHttps && scheme != "https" ->
                "Refused insecure HTTP redirect for authenticated S3 request"
            !currentServer.guest && !isTrustedS3RedirectHost(currentServer.host, nextHost) ->
                "Refused cross-domain redirect for authenticated S3 request"
            else -> null
        }
        if (error != null) throw IOException(error)
        val nextHttps = scheme == "https"
        val validHost = checkNotNull(nextHost)
        val validResolved = checkNotNull(resolved)
        val nextPort = validResolved.port.takeIf { it > 0 }
        val nextRegion = bucketRegionHeader?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (validHost.equals(currentServer.host, ignoreCase = true)) currentServer.domain else ""
        val nextUri = validResolved.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val nextQuery = parseRawQueryParams(validResolved.rawQuery)
        val nextServer = currentServer.copy(
            host = validHost,
            port = nextPort,
            useHttps = nextHttps,
            domain = nextRegion,
        )
        return S3RedirectTarget(nextServer, nextUri, nextQuery)
    }

    private fun isTrustedS3RedirectHost(originalHost: String, redirectHost: String): Boolean {
        val orig = originalHost.trim().lowercase(Locale.US).trimEnd('.')
        val next = redirectHost.trim().lowercase(Locale.US).trimEnd('.')
        if (orig == next) return true
        val origParts = orig.split('.')
        val nextParts = next.split('.')
        if (origParts.size < 2 || nextParts.size < 2) return false
        val origBase = "${origParts[origParts.size - 2]}.${origParts[origParts.size - 1]}"
        val nextBase = "${nextParts[nextParts.size - 2]}.${nextParts[nextParts.size - 1]}"
        return origBase == nextBase
    }

    private fun parseRawQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val eq = pair.indexOf('=')
            val rawKey = if (eq < 0) pair else pair.substring(0, eq)
            val rawVal = if (eq < 0) "" else pair.substring(eq + 1)
            val key = URLDecoder.decode(rawKey.replace("+", "%2B"), Charsets.UTF_8.name())
            val value = URLDecoder.decode(rawVal.replace("+", "%2B"), Charsets.UTF_8.name())
            result[key] = value
        }
        return result
    }

    internal fun buildSignedRequest(
        server: NetworkServer,
        method: String,
        canonicalUri: String,
        queryParams: Map<String, String>,
        nowDate: Date = Date(),
    ): S3SignedRequest {
        val scheme = if (server.useHttps) "https" else "http"
        val port = server.effectivePort()
        val defaultPort = if (server.useHttps) S3_DEFAULT_HTTPS_PORT else S3_DEFAULT_HTTP_PORT
        val formattedHost = formatHostForUri(server.host).lowercase(Locale.US)
        val hostHeader = if (port != defaultPort) "$formattedHost:$port" else formattedHost
        val canonicalQuery = buildCanonicalQueryString(queryParams)
        val fullUrl = buildString {
            append(scheme).append("://").append(hostHeader).append(canonicalUri)
            if (canonicalQuery.isNotEmpty()) append('?').append(canonicalQuery)
        }
        val headers = LinkedHashMap<String, String>()
        val accessKey = server.username.trim()
        val secretKey = server.password
        if (!server.guest) {
            if (accessKey.isEmpty() || secretKey.isBlank()) {
                throw IOException("S3 access key and secret key are required unless guest access is enabled")
            }
            val region = resolveRegion(server)
            val amzDate = formatAmzDate(nowDate)
            val dateStamp = amzDate.substring(0, 8)
            headers["x-amz-content-sha256"] = S3_UNSIGNED_PAYLOAD
            headers["x-amz-date"] = amzDate
            val authHeader = computeSigV4Authorization(
                method = method.uppercase(Locale.US),
                canonicalUri = canonicalUri,
                canonicalQuery = canonicalQuery,
                hostHeader = hostHeader,
                amzDate = amzDate,
                dateStamp = dateStamp,
                region = region,
                accessKey = accessKey,
                secretKey = secretKey,
            )
            headers["Authorization"] = authHeader
        }
        return S3SignedRequest(url = fullUrl, headers = headers)
    }

    internal fun computeSigV4Authorization(
        method: String,
        canonicalUri: String,
        canonicalQuery: String,
        hostHeader: String,
        amzDate: String,
        dateStamp: String,
        region: String,
        accessKey: String,
        secretKey: String,
    ): String {
        val canonicalHeaders =
            "host:$hostHeader\n" +
                "x-amz-content-sha256:$S3_UNSIGNED_PAYLOAD\n" +
                "x-amz-date:$amzDate\n"
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"
        val canonicalRequest = listOf(
            method,
            canonicalUri,
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            S3_UNSIGNED_PAYLOAD,
        ).joinToString("\n")
        val credentialScope = "$dateStamp/$region/$S3_SERVICE_NAME/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            credentialScope,
            sha256Hex(canonicalRequest),
        ).joinToString("\n")
        val signingKey = deriveSigningKey(secretKey, dateStamp, region, S3_SERVICE_NAME)
        val signature = bytesToHex(hmacSha256(signingKey, stringToSign))
        return "AWS4-HMAC-SHA256 Credential=$accessKey/$credentialScope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"
    }

    internal fun resolveRegion(server: NetworkServer): String {
        val explicit = server.domain.trim()
        if (explicit.isNotEmpty()) return explicit
        val host = server.host.trim().lowercase(Locale.US)
        return when {
            host.endsWith(".r2.cloudflarestorage.com") -> "auto"
            host.endsWith(".amazonaws.com") -> {
                val match = AWS_REGION_REGEX.find(host)
                match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: S3_DEFAULT_REGION
            }
            host.endsWith(".digitaloceanspaces.com") -> {
                host.substringBefore('.').takeIf { it.isNotBlank() && it != host } ?: S3_DEFAULT_REGION
            }
            host.endsWith(".backblazeb2.com") -> {
                val match = B2_REGION_REGEX.find(host)
                match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: S3_DEFAULT_REGION
            }
            host.endsWith(".wasabisys.com") -> {
                val match = WASABI_REGION_REGEX.find(host)
                match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: S3_DEFAULT_REGION
            }
            else -> S3_DEFAULT_REGION
        }
    }

    internal fun buildCanonicalQueryString(queryParams: Map<String, String>): String {
        if (queryParams.isEmpty()) return ""
        val sorted = TreeMap<String, String>()
        queryParams.forEach { (k, v) ->
            sorted[NetworkModels.percentEncodeSegment(k)] = NetworkModels.percentEncodeSegment(v)
        }
        return sorted.entries.joinToString("&") { "${it.key}=${it.value}" }
    }

    private fun resolveBucketAndPath(server: NetworkServer, relativePath: String): ResolvedBucketPath {
        val configuredBucket = server.share.trim().trim('/', '\\')
        val cleanRelative = NetworkModels.normalizeRelativePath(relativePath)
        // With no fixed bucket the first browser segment selects the bucket, never the prefix.
        if (configuredBucket.isEmpty() && cleanRelative.isEmpty()) return ResolvedBucketPath("", "")
        val bucket = configuredBucket.ifEmpty { cleanRelative.substringBefore('/') }
        val child = if (configuredBucket.isEmpty()) cleanRelative.substringAfter('/', "") else cleanRelative
        return ResolvedBucketPath(bucket, NetworkModels.joinRelativePath(server.basePath, child))
    }

    private fun normalizePrefix(raw: String): String {
        val clean = NetworkModels.normalizeRelativePath(raw)
        return if (clean.isEmpty()) "" else "$clean/"
    }

    private fun encodeS3Path(path: String): String =
        NetworkModels.encodePathSegments(path)

    private fun formatHostForUri(rawHost: String): String {
        val trimmed = rawHost.trim()
        val isIpv6 = trimmed.count { it == ':' } >= 2
        if (!isIpv6) return trimmed
        val bare = trimmed.removePrefix("[").removeSuffix("]")
        return "[$bare]"
    }

    private fun parseListing(
        reader: Reader,
        buckets: Boolean,
        prefix: String,
        directory: String,
        add: (NetworkEntry) -> Unit,
    ): String? {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(reader)
        }
        val root = if (buckets) "ListAllMyBucketsResult" else "ListBucketResult"
        if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != root) {
            throw IOException("Unexpected S3 response: expected $root")
        }
        var truncated = false
        var token: String? = null
        parser.forEachChild { tag ->
            if (buckets) {
                when (tag) {
                    "Buckets" -> parser.forEachChild { if (it == "Bucket") parseBucket(parser)?.let(add) }
                    "ContinuationToken" -> token = parser.nextText().trim()
                }
            } else {
                when (tag) {
                    "Contents", "CommonPrefixes" -> parseEntry(parser, prefix, directory)?.let(add)
                    "IsTruncated" -> truncated = parser.nextText().trim().equals("true", ignoreCase = true)
                    "NextContinuationToken" -> token = parser.nextText().trim()
                }
            }
        }
        parser.next()
        parser.require(XmlPullParser.END_DOCUMENT, null, null)
        return continuationToken(buckets, truncated, token)
    }

    private fun continuationToken(buckets: Boolean, truncated: Boolean, token: String?): String? {
        if (truncated && token.isNullOrEmpty()) throw IOException("Missing S3 continuation token")
        return token?.takeIf { it.isNotEmpty() && (buckets || truncated) }
    }

    // Visit direct children only. Unknown subtrees (e.g. Owner) cannot override entry fields.
    private fun XmlPullParser.forEachChild(visit: (String) -> Unit) {
        val parentDepth = depth
        while (true) {
            when (next()) {
                XmlPullParser.START_TAG -> if (depth == parentDepth + 1) visit(name)
                XmlPullParser.END_TAG -> if (depth == parentDepth) return
                XmlPullParser.END_DOCUMENT -> throw IOException("Incomplete S3 listing")
            }
        }
    }

    private fun parseBucket(parser: XmlPullParser): NetworkEntry? {
        var bucket = ""
        var created = 0L
        parser.forEachChild { tag ->
            when (tag) {
                "Name" -> bucket = parser.nextText().trim()
                "CreationDate" -> created = parseIsoDateMs(parser.nextText().trim())
            }
        }
        if (bucket.isEmpty()) return null
        return NetworkEntry(bucket, bucket, isDirectory = true, modifiedAtMs = created, isShareRoot = true)
    }

    private fun parseEntry(parser: XmlPullParser, prefix: String, directory: String): NetworkEntry? {
        val folder = parser.name == "CommonPrefixes"
        val keyTag = if (folder) "Prefix" else "Key"
        var key = ""
        var size = -1L
        var modified = 0L
        parser.forEachChild { tag ->
            when (tag) {
                keyTag -> key = parser.nextText()
                "Size" -> size = parser.nextText().trim().toLongOrNull() ?: -1L
                "LastModified" -> modified = parseIsoDateMs(parser.nextText().trim())
            }
        }

        // S3 returns full keys. Keep only the child in the browser's relative path.
        if (!key.startsWith(prefix) || (!folder && key.endsWith('/'))) return null
        val name = key.removePrefix(prefix).removeSuffix("/")
        if (name.isBlank() || '/' in name || NetworkModels.normalizeRelativePath(name) != name) return null
        return NetworkEntry(
            name = name,
            path = NetworkModels.joinRelativePath(directory, name),
            isDirectory = folder,
            sizeBytes = size,
            modifiedAtMs = modified,
        )
    }

    private fun formatS3HttpError(code: Int, body: String): String {
        val xmlCode = ERROR_CODE_REGEX.find(body)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val xmlMessage = ERROR_MESSAGE_REGEX.find(body)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val detail = when {
            xmlMessage.isNotEmpty() -> xmlMessage
            xmlCode.isNotEmpty() -> xmlCode
            code == S3_HTTP_UNAUTHORIZED || code == S3_HTTP_FORBIDDEN -> "Access denied (check keys, region, or bucket)"
            code == S3_HTTP_NOT_FOUND -> "Bucket or path not found"
            else -> "HTTP $code"
        }
        return "S3 error ($code): $detail"
    }

    private fun formatAmzDate(date: Date): String = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(date)

    private fun parseIsoDateMs(raw: String): Long {
        if (raw.isEmpty()) return 0L
        val normalized = raw.replace(Regex("""\.\d+Z$"""), "Z")
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(normalized)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun deriveSigningKey(secretKey: String, dateStamp: String, region: String, service: String): ByteArray {
        val kDate = hmacSha256("AWS4$secretKey".toByteArray(Charsets.UTF_8), dateStamp)
        val kRegion = hmacSha256(kDate, region)
        val kService = hmacSha256(kRegion, service)
        return hmacSha256(kService, "aws4_request")
    }

    private fun hmacSha256(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data.toByteArray(Charsets.UTF_8))
        }

    private fun sha256Hex(data: String): String =
        bytesToHex(MessageDigest.getInstance("SHA-256").digest(data.toByteArray(Charsets.UTF_8)))

    private fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        bytes.forEach { byte ->
            val v = byte.toInt() and S3_BYTE_MASK
            append(S3_HEX_CHARS[v ushr S3_HIGH_NIBBLE_SHIFT])
            append(S3_HEX_CHARS[v and S3_LOW_NIBBLE_MASK])
        }
    }

    private val AWS_REGION_REGEX = Regex("""(?:^|\.)s3[.-]([a-z0-9-]+)\.amazonaws\.com$""")
    private val B2_REGION_REGEX = Regex("""(?:^|\.)s3\.([a-z0-9-]+)\.backblazeb2\.com$""")
    private val WASABI_REGION_REGEX = Regex("""(?:^|\.)s3\.([a-z0-9-]+)\.wasabisys\.com$""")
    private val ERROR_CODE_REGEX = Regex("""<Code>([^<]+)</Code>""")
    private val ERROR_MESSAGE_REGEX = Regex("""<Message>([^<]+)</Message>""")
}
