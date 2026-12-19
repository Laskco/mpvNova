package app.mpvnova.player.network

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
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
private const val S3_MAX_LIST_PAGES = 20
private const val S3_UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"
private const val S3_HTTP_OK_MIN = 200
private const val S3_HTTP_OK_MAX = 299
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
        val target = resolveBucketAndPath(server, relativePath)
        if (target.bucket.isEmpty()) {
            return listBuckets(server)
        }
        val prefix = normalizePrefix(target.keyOrPrefix)
        val entries = LinkedHashMap<String, NetworkEntry>()
        var continuationToken: String? = null
        var page = 0
        do {
            val queryParams = linkedMapOf(
                "delimiter" to "/",
                "list-type" to "2",
                "max-keys" to S3_MAX_KEYS.toString(),
            )
            if (prefix.isNotEmpty()) {
                queryParams["prefix"] = prefix
            }
            if (!continuationToken.isNullOrEmpty()) {
                queryParams["continuation-token"] = continuationToken
            }
            val xmlBody = executeSignedGet(server, "/${encodeS3Path(target.bucket)}", queryParams)
            val parsed = parseListObjectsV2Xml(xmlBody, prefix, server.share.isBlank(), target.bucket)
            parsed.entries.forEach { entry ->
                entries.putIfAbsent(entry.path, entry)
            }
            continuationToken = if (parsed.isTruncated) parsed.nextContinuationToken else null
            page++
        } while (!continuationToken.isNullOrEmpty() && page < S3_MAX_LIST_PAGES)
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

    private fun listBuckets(server: NetworkServer): List<NetworkEntry> {
        val xmlBody = executeSignedGet(server, "/", emptyMap())
        return parseListBucketsXml(xmlBody)
    }

    private fun executeSignedGet(
        server: NetworkServer,
        canonicalUri: String,
        queryParams: Map<String, String>,
    ): String {
        val signed = buildSignedRequest(server, "GET", canonicalUri, queryParams)
        val conn = (URL(signed.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = S3_CONNECT_TIMEOUT_MS
            readTimeout = S3_READ_TIMEOUT_MS
            signed.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            if (code !in S3_HTTP_OK_MIN..S3_HTTP_OK_MAX) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        reader.readText().take(S3_ERROR_BODY_LIMIT)
                    }.orEmpty()
                }.getOrDefault("")
                throw IOException(formatS3HttpError(code, errBody))
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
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
        val formattedHost = formatHostForUri(server.host)
        val hostHeader = if (port != defaultPort) "$formattedHost:$port" else formattedHost
        val canonicalQuery = buildCanonicalQueryString(queryParams)
        val fullUrl = buildString {
            append(scheme).append("://").append(hostHeader).append(canonicalUri)
            if (canonicalQuery.isNotEmpty()) append('?').append(canonicalQuery)
        }
        val headers = LinkedHashMap<String, String>()
        val accessKey = server.username.trim()
        val secretKey = server.password
        if (!server.guest && accessKey.isNotEmpty() && secretKey.isNotEmpty()) {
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
        return if (configuredBucket.isNotEmpty()) {
            ResolvedBucketPath(
                bucket = configuredBucket,
                keyOrPrefix = NetworkModels.joinRelativePath(server.basePath, cleanRelative),
            )
        } else {
            val combined = NetworkModels.joinRelativePath(server.basePath, cleanRelative)
            if (combined.isEmpty()) {
                ResolvedBucketPath(bucket = "", keyOrPrefix = "")
            } else {
                val slash = combined.indexOf('/')
                if (slash < 0) {
                    ResolvedBucketPath(bucket = combined, keyOrPrefix = "")
                } else {
                    ResolvedBucketPath(
                        bucket = combined.substring(0, slash),
                        keyOrPrefix = combined.substring(slash + 1),
                    )
                }
            }
        }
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

    internal data class ParsedListResult(
        val entries: List<NetworkEntry>,
        val isTruncated: Boolean,
        val nextContinuationToken: String?,
    )

    internal fun parseListBucketsXml(xml: String): List<NetworkEntry> {
        val parser = newPullParser(xml)
        val buckets = ArrayList<NetworkEntry>()
        var inBucket = false
        var currentTag: String? = null
        var bucketName = ""
        var creationDateMs = 0L

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name
                    if (name == "Bucket") {
                        inBucket = true
                        bucketName = ""
                        creationDateMs = 0L
                    } else if (inBucket) {
                        currentTag = name
                    }
                }
                XmlPullParser.TEXT -> if (inBucket) {
                    when (currentTag) {
                        "Name" -> bucketName += parser.text.orEmpty()
                        "CreationDate" -> creationDateMs = parseIsoDateMs(parser.text.orEmpty().trim())
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "Bucket" && inBucket) {
                        val trimmed = bucketName.trim()
                        if (trimmed.isNotEmpty()) {
                            buckets.add(
                                NetworkEntry(
                                    name = trimmed,
                                    path = trimmed,
                                    isDirectory = true,
                                    modifiedAtMs = creationDateMs,
                                    isShareRoot = true,
                                ),
                            )
                        }
                        inBucket = false
                    }
                    currentTag = null
                }
            }
            eventType = parser.next()
        }
        return buckets
    }

    private class ListObjectsXmlState(
        private val prefix: String,
        private val includeBucketInPath: Boolean,
        private val bucket: String,
    ) {
        val entries = ArrayList<NetworkEntry>()
        var isTruncated = false
        var nextToken: String? = null
        private var currentSection: String? = null
        private var currentTag: String? = null
        private var objKey = ""
        private var objSize = -1L
        private var objModifiedMs = 0L
        private var commonPrefix = ""

        fun onStartTag(name: String) {
            if (name == "Contents" || name == "CommonPrefixes") {
                currentSection = name
                objKey = ""
                objSize = -1L
                objModifiedMs = 0L
                commonPrefix = ""
            } else {
                currentTag = name
            }
        }

        fun onText(text: String) {
            when (currentSection) {
                "Contents" -> when (currentTag) {
                    "Key" -> objKey += text
                    "Size" -> objSize = text.trim().toLongOrNull() ?: objSize
                    "LastModified" -> objModifiedMs = parseIsoDateMs(text.trim())
                }
                "CommonPrefixes" -> if (currentTag == "Prefix") {
                    commonPrefix += text
                }
                else -> when (currentTag) {
                    "IsTruncated" -> isTruncated = text.trim().equals("true", ignoreCase = true)
                    "NextContinuationToken" -> {
                        nextToken = (nextToken.orEmpty() + text).trim().ifEmpty { null }
                    }
                }
            }
        }

        fun onEndTag(name: String) {
            if (name == "Contents" && currentSection == "Contents") {
                buildObjectEntry(objKey, prefix, objSize, objModifiedMs, includeBucketInPath, bucket)
                    ?.let(entries::add)
                currentSection = null
            } else if (name == "CommonPrefixes" && currentSection == "CommonPrefixes") {
                buildFolderEntry(commonPrefix, prefix, includeBucketInPath, bucket)
                    ?.let(entries::add)
                currentSection = null
            }
            currentTag = null
        }
    }

    internal fun parseListObjectsV2Xml(
        xml: String,
        prefix: String,
        includeBucketInPath: Boolean,
        bucket: String,
    ): ParsedListResult {
        val parser = newPullParser(xml)
        val state = ListObjectsXmlState(prefix, includeBucketInPath, bucket)
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> state.onStartTag(parser.name)
                XmlPullParser.TEXT -> state.onText(parser.text.orEmpty())
                XmlPullParser.END_TAG -> state.onEndTag(parser.name)
            }
            eventType = parser.next()
        }
        return ParsedListResult(state.entries, state.isTruncated, state.nextToken)
    }

    private fun buildObjectEntry(
        rawKey: String,
        prefix: String,
        sizeBytes: Long,
        modifiedAtMs: Long,
        includeBucketInPath: Boolean,
        bucket: String,
    ): NetworkEntry? {
        if (rawKey.isEmpty() || rawKey == prefix || rawKey.endsWith('/')) return null
        val displayName = rawKey.removePrefix(prefix).substringAfterLast('/').trim()
        if (displayName.isEmpty()) return null
        val entryPath = if (includeBucketInPath) {
            NetworkModels.joinRelativePath(bucket, rawKey)
        } else {
            NetworkModels.normalizeRelativePath(rawKey)
        }
        return NetworkEntry(
            name = displayName,
            path = entryPath,
            isDirectory = false,
            sizeBytes = sizeBytes,
            modifiedAtMs = modifiedAtMs,
        )
    }

    private fun buildFolderEntry(
        rawPrefix: String,
        currentPrefix: String,
        includeBucketInPath: Boolean,
        bucket: String,
    ): NetworkEntry? {
        val clean = rawPrefix.trimEnd('/')
        if (clean.isEmpty() || rawPrefix == currentPrefix) return null
        val displayName = clean.removePrefix(currentPrefix).substringAfterLast('/').trim()
        if (displayName.isEmpty()) return null
        val entryPath = if (includeBucketInPath) {
            NetworkModels.joinRelativePath(bucket, clean)
        } else {
            NetworkModels.normalizeRelativePath(clean)
        }
        return NetworkEntry(
            name = displayName,
            path = entryPath,
            isDirectory = true,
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

    private fun newPullParser(xml: String): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(StringReader(xml))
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
