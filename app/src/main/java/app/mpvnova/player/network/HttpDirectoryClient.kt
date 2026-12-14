package app.mpvnova.player.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale

private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val MAX_HTML_BYTES = 4 * 1024 * 1024
private const val HTML_BUFFER_BYTES = 16 * 1024
private val ANCHOR_REGEX = Regex(
    """<a\s+[^>]*href\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))[^>]*>(.*?)</a>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val HTML_TAG_REGEX = Regex("<[^>]+>")
private val SIZE_TOKEN_REGEX = Regex("""\b(\d+(?:\.\d+)?)\s*([KMGTP]?i?B|[KMGTP])\b""", RegexOption.IGNORE_CASE)
private const val KIB = 1024.0

internal object HttpDirectoryClient {
    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val targetUrl = NetworkHttpSupport.buildTargetUrl(server, relativePath, isDirectory = true)
        val conn = NetworkHttpSupport.openAuthenticatedConnection(
            server = server,
            urlString = targetUrl,
            method = "GET",
            headers = mapOf("Accept" to "text/html, */*"),
        )
        try {
            val code = conn.responseCode
            if (code !in HTTP_OK_MIN..HTTP_OK_MAX) {
                throw IOException("HTTP directory listing failed (HTTP $code)")
            }
            val html = conn.inputStream.use { stream ->
                String(readBoundedBytes(stream, MAX_HTML_BYTES), Charsets.UTF_8)
            }
            val finalUrl = conn.url.toString()
            return parseHtmlDirectory(html, server, relativePath, finalUrl)
        } finally {
            conn.disconnect()
        }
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

    internal fun parseHtmlDirectory(
        html: String,
        server: NetworkServer,
        requestedRelativePath: String,
        finalUrl: String,
    ): List<NetworkEntry> {
        val currentUri = runCatching { URI(finalUrl) }.getOrNull() ?: return emptyList()
        val baseUri = runCatching { URI(server.buildHttpBaseUrl()) }.getOrNull() ?: currentUri
        val currentDecoded = decodeNormalizedPath(currentUri.rawPath.orEmpty())
        val baseDecoded = decodeNormalizedPath(baseUri.rawPath.orEmpty())
        val seenPaths = HashSet<String>()
        val entries = ArrayList<NetworkEntry>()

        ANCHOR_REGEX.findAll(html).forEach { match ->
            val rawHref = (match.groupValues[1].ifEmpty { match.groupValues[2] }.ifEmpty { match.groupValues[3] })
                .trim()
            val labelText = stripHtml(match.groupValues[4]).trim()
            val entry = parseAnchorToEntry(
                rawHref = rawHref,
                labelText = labelText,
                trailingSnippet = extractTrailingLine(html, match.range.last + 1),
                currentUri = currentUri,
                currentDecoded = currentDecoded,
                baseDecoded = baseDecoded,
                requestedRelativePath = requestedRelativePath,
            )
            if (entry != null && seenPaths.add(entry.path)) {
                entries.add(entry)
            }
        }
        return entries
    }

    private fun parseAnchorToEntry(
        rawHref: String,
        labelText: String,
        trailingSnippet: String,
        currentUri: URI,
        currentDecoded: String,
        baseDecoded: String,
        requestedRelativePath: String,
    ): NetworkEntry? {
        if (shouldIgnoreHref(rawHref, labelText)) return null
        val unescapedHref = decodeHtmlEntities(rawHref)
        val safeHref = encodeUnsafeHrefChars(unescapedHref)
        val resolved = runCatching { currentUri.resolve(safeHref) }.getOrNull() ?: return null
        if (!isSameOrigin(resolved, currentUri)) return null
        val decodedTarget = decodeNormalizedPath(resolved.rawPath.orEmpty())
        if (decodedTarget == currentDecoded || isParentPath(decodedTarget, currentDecoded)) return null
        if (currentDecoded.isNotEmpty() && !decodedTarget.startsWith("$currentDecoded/")) return null

        val isDir = unescapedHref.endsWith('/') || resolved.rawPath.orEmpty().endsWith('/')
        val relative = resolveRelativePath(decodedTarget, baseDecoded, currentDecoded, requestedRelativePath)
        val cleanName = relative.substringAfterLast('/').ifEmpty { labelText.trimEnd('/') }
        if (cleanName.isEmpty() || cleanName == "." || cleanName == "..") return null

        val sizeBytes = if (isDir) -1L else parseTrailingSize(trailingSnippet)
        val finalRelative = relative.ifEmpty { NetworkModels.joinRelativePath(requestedRelativePath, cleanName) }
        return NetworkEntry(
            name = cleanName,
            path = finalRelative,
            isDirectory = isDir,
            sizeBytes = sizeBytes,
        )
    }

    private fun isSameOrigin(resolved: URI, currentUri: URI): Boolean {
        val resolvedScheme = resolved.scheme?.lowercase(Locale.US).orEmpty()
        val currentScheme = currentUri.scheme?.lowercase(Locale.US).orEmpty()
        return resolvedScheme == currentScheme &&
            resolved.host.equals(currentUri.host, ignoreCase = true) &&
            NetworkHttpSupport.normalizedPort(resolvedScheme, resolved.port) ==
            NetworkHttpSupport.normalizedPort(currentScheme, currentUri.port)
    }

    private fun resolveRelativePath(
        decodedTarget: String,
        baseDecoded: String,
        currentDecoded: String,
        requestedRelativePath: String,
    ): String = when {
        baseDecoded.isNotEmpty() && decodedTarget.startsWith("$baseDecoded/") ->
            NetworkModels.normalizeRelativePath(decodedTarget.removePrefix("$baseDecoded/"))
        currentDecoded.isNotEmpty() && decodedTarget.startsWith("$currentDecoded/") ->
            NetworkModels.joinRelativePath(requestedRelativePath, decodedTarget.removePrefix("$currentDecoded/"))
        else -> decodedTarget
    }

    private fun shouldIgnoreHref(rawHref: String, labelText: String): Boolean {
        if (rawHref.isEmpty() || rawHref.startsWith('#') || rawHref.startsWith('?')) return true
        val lowerHref = rawHref.lowercase(Locale.US)
        if (lowerHref.startsWith("javascript:") || lowerHref.startsWith("mailto:")) return true
        if (rawHref == "." || rawHref == "./" || rawHref == ".." || rawHref == "../") return true
        val lowerLabel = labelText.lowercase(Locale.US)
        return lowerLabel == "parent directory" || lowerLabel == "../" || lowerLabel == ".."
    }

    private fun isParentPath(candidate: String, current: String): Boolean {
        if (current.isEmpty()) return false
        return candidate.isEmpty() || current.startsWith("$candidate/")
    }

    private fun decodeNormalizedPath(rawPath: String): String {
        val decoded = rawPath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { NetworkModels.percentDecodeSegment(it) }
        return NetworkModels.normalizeRelativePath(decoded)
    }

    private fun decodeHtmlEntities(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")

    private fun stripHtml(raw: String): String = decodeHtmlEntities(raw.replace(HTML_TAG_REGEX, ""))

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(HTML_BUFFER_BYTES)
        var total = 0
        while (total < maxBytes) {
            val toRead = (maxBytes - total).coerceAtMost(buf.size)
            val read = stream.read(buf, 0, toRead)
            if (read < 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun extractTrailingLine(html: String, startIndex: Int): String {
        if (startIndex >= html.length) return ""
        val newlineIdx = html.indexOf('\n', startIndex)
        val endIdx = if (newlineIdx in startIndex..(startIndex + MAX_TRAILING_SCAN)) {
            newlineIdx
        } else {
            (startIndex + MAX_TRAILING_SCAN).coerceAtMost(html.length)
        }
        return stripHtml(html.substring(startIndex, endIdx))
    }

    private fun parseTrailingSize(snippet: String): Long {
        val match = SIZE_TOKEN_REGEX.find(snippet) ?: return -1L
        val value = match.groupValues[1].toDoubleOrNull() ?: return -1L
        val unit = match.groupValues[2].uppercase(Locale.US)
        val multiplier = when {
            unit.startsWith("P") -> KIB * KIB * KIB * KIB * KIB
            unit.startsWith("T") -> KIB * KIB * KIB * KIB
            unit.startsWith("G") -> KIB * KIB * KIB
            unit.startsWith("M") -> KIB * KIB
            unit.startsWith("K") -> KIB
            else -> 1.0
        }
        return (value * multiplier).toLong()
    }

    private fun encodeUnsafeHrefChars(rawHref: String): String = buildString(rawHref.length) {
        rawHref.forEach { ch ->
            when (ch) {
                ' ' -> append("%20")
                '[' -> append("%5B")
                ']' -> append("%5D")
                '{' -> append("%7B")
                '}' -> append("%7D")
                '^' -> append("%5E")
                '`' -> append("%60")
                '|' -> append("%7C")
                else -> append(ch)
            }
        }
    }

    private const val MAX_TRAILING_SCAN = 120
}
