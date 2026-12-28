package app.mpvnova.player.network

import app.mpvnova.player.Utils
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

private const val SMB_DEFAULT_PORT = 445
private const val HTTP_DEFAULT_PORT = 80
private const val HTTPS_DEFAULT_PORT = 443
private const val FTP_DEFAULT_PORT = 21
private const val SFTP_DEFAULT_PORT = 22
private const val NFS_DEFAULT_PORT = 2049
private const val DLNA_DEFAULT_PORT = 8200
private const val JELLYFIN_DEFAULT_PORT = 8096
private const val JELLYFIN_HTTPS_PORT = 8920
private const val MAX_VALID_PORT = 65_535
private const val NETWORK_REF_SCHEME = "mpvnova-net"
private const val HEX_CHARS = "0123456789abcdef"
private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
internal val NETWORK_SUBTITLE_EXTENSIONS = setOf(
    "srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi", "lrc", "txt",
    "mks", "sbv", "ttml", "dfxp", "stl",
)

enum class NetworkProtocol(
    val wireValue: String,
    val badgeLabel: String,
    val defaultPort: Int,
) {
    SMB("smb", "SMB", SMB_DEFAULT_PORT),
    WEBDAV("webdav", "WebDAV", HTTPS_DEFAULT_PORT),
    HTTP("http", "HTTP", HTTP_DEFAULT_PORT),
    FTP("ftp", "FTP", FTP_DEFAULT_PORT),
    SFTP("sftp", "SFTP", SFTP_DEFAULT_PORT),
    NFS("nfs", "NFS", NFS_DEFAULT_PORT),
    DLNA("dlna", "DLNA", DLNA_DEFAULT_PORT),
    JELLYFIN("jellyfin", "Jellyfin", JELLYFIN_DEFAULT_PORT),
    S3("s3", "S3", HTTPS_DEFAULT_PORT);

    fun supportsFileBrowsing(): Boolean = this != DLNA && this != JELLYFIN

    companion object {
        fun fromWireValue(value: String?): NetworkProtocol =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: SMB
    }
}

data class NetworkServer(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: NetworkProtocol,
    val host: String,
    val port: Int? = null,
    val share: String = "",
    val basePath: String = "",
    val username: String = "",
    val password: String = "",
    val domain: String = "",
    val guest: Boolean = true,
    val useHttps: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastUsedAtMs: Long = createdAtMs,
    val credentialUnavailable: Boolean = false,
) {
    fun effectivePort(): Int = port?.takeIf { it in 1..MAX_VALID_PORT } ?: when (protocol) {
        NetworkProtocol.SMB -> SMB_DEFAULT_PORT
        NetworkProtocol.WEBDAV,
        NetworkProtocol.HTTP,
        NetworkProtocol.S3,
        -> if (useHttps) HTTPS_DEFAULT_PORT else HTTP_DEFAULT_PORT
        NetworkProtocol.FTP -> FTP_DEFAULT_PORT
        NetworkProtocol.SFTP -> SFTP_DEFAULT_PORT
        NetworkProtocol.NFS -> NFS_DEFAULT_PORT
        NetworkProtocol.DLNA -> DLNA_DEFAULT_PORT
        NetworkProtocol.JELLYFIN -> if (useHttps) JELLYFIN_HTTPS_PORT else JELLYFIN_DEFAULT_PORT
    }

    fun hasSameConnection(other: NetworkServer): Boolean =
        protocol == other.protocol &&
            host == other.host &&
            effectivePort() == other.effectivePort() &&
            share == other.share &&
            basePath == other.basePath &&
            username == other.username &&
            password == other.password &&
            domain == other.domain &&
            guest == other.guest &&
            useHttps == other.useHttps

    override fun toString(): String =
        "NetworkServer(id=$id, name=$name, protocol=$protocol, host=$host, port=$port, " +
            "share=$share, basePath=$basePath, guest=$guest, useHttps=$useHttps)"

    fun displayTitle(): String = name.trim().ifEmpty {
        when (protocol) {
            NetworkProtocol.SMB -> if (share.isNotBlank()) "$host/$share" else host
            NetworkProtocol.NFS -> if (share.isNotBlank()) "$host:$share" else host
            NetworkProtocol.S3 -> if (share.isNotBlank()) "$host/$share" else host
            NetworkProtocol.WEBDAV,
            NetworkProtocol.HTTP,
            NetworkProtocol.FTP,
            NetworkProtocol.SFTP,
            NetworkProtocol.DLNA,
            NetworkProtocol.JELLYFIN,
            -> host
        }
    }

    fun subtitleSummary(): String = when (protocol) {
        NetworkProtocol.SMB -> buildPrefixedSummary("smb", SMB_DEFAULT_PORT, includeShare = true)
        NetworkProtocol.FTP -> buildPrefixedSummary(if (useHttps) "ftps" else "ftp", FTP_DEFAULT_PORT, false)
        NetworkProtocol.SFTP -> buildPrefixedSummary("sftp", SFTP_DEFAULT_PORT, false)
        NetworkProtocol.NFS -> buildPrefixedSummary("nfs", NFS_DEFAULT_PORT, includeShare = true)
        NetworkProtocol.S3 -> buildPrefixedSummary(
            if (useHttps) "https" else "http",
            if (useHttps) HTTPS_DEFAULT_PORT else HTTP_DEFAULT_PORT,
            includeShare = true,
        )
        NetworkProtocol.WEBDAV,
        NetworkProtocol.HTTP,
        NetworkProtocol.DLNA,
        NetworkProtocol.JELLYFIN,
        -> buildHttpBaseUrl()
    }

    private fun buildPrefixedSummary(scheme: String, defaultPort: Int, includeShare: Boolean): String = buildString {
        append(scheme).append("://")
        append(formatUriHost(host))
        val resolvedPort = effectivePort()
        if (resolvedPort != defaultPort) append(":$resolvedPort")
        if (includeShare && share.isNotBlank()) {
            val cleanShare = share.trim().trimStart('/')
            if (cleanShare.isNotEmpty()) append("/$cleanShare")
        }
        val normalizedPath = normalizeRelativePath(basePath)
        if (normalizedPath.isNotEmpty()) append("/$normalizedPath")
    }

    fun buildHttpBaseUrl(): String {
        val scheme = if (useHttps) "https" else "http"
        val resolvedPort = effectivePort()
        val defaultPort = if (useHttps) HTTPS_DEFAULT_PORT else HTTP_DEFAULT_PORT
        val hostPart = formatUriHost(host)
        val portPart = if (resolvedPort != defaultPort) ":$resolvedPort" else ""
        val normalizedPath = normalizeRelativePath(basePath)
        return if (normalizedPath.isEmpty()) {
            "$scheme://$hostPart$portPart/"
        } else {
            "$scheme://$hostPart$portPart/${encodePathSegments(normalizedPath)}/"
        }
    }

    private fun formatUriHost(rawHost: String): String {
        val trimmed = rawHost.trim()
        val isIpv6 = trimmed.count { it == ':' } >= 2
        if (!isIpv6) return trimmed
        val bare = trimmed.removePrefix("[").removeSuffix("]")
        val escapedZone = bare.replace("%", "%25")
        return "[$escapedZone]"
    }
}

data class NetworkEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = -1L,
    val modifiedAtMs: Long = 0L,
    val isShareRoot: Boolean = false,
    val directStreamUrl: String? = null,
    val played: Boolean = false,
    val resumePositionMs: Long = 0L,
    val durationMs: Long = 0L,
) {
    fun extensionLower(): String {
        val nameExt = extractFileExtension(name)
        if (nameExt in Utils.MEDIA_EXTENSIONS || nameExt in NETWORK_SUBTITLE_EXTENSIONS) return nameExt
        val pathExt = extractFileExtension(path.substringAfterLast('/'))
        return pathExt.ifEmpty { nameExt }
    }
}

private fun extractFileExtension(rawName: String): String {
    val clean = rawName.trimEnd('/')
    return if ('.' in clean) clean.substringAfterLast('.').lowercase(Locale.ROOT) else ""
}

data class DiscoveredLanServer(
    val serviceName: String,
    val protocol: NetworkProtocol,
    val host: String,
    val port: Int,
    val useHttps: Boolean = false,
    val basePath: String = "",
) {
    val stableKey: String
        get() = "${protocol.wireValue}|$host|$port"
}

data class NetworkTestResult(
    val success: Boolean,
    val message: String,
)

data class NetworkTargetRef(
    val serverId: String,
    val path: String,
)

object NetworkModels {
    fun normalizeRelativePath(raw: String): String {
        val segments = raw.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." }
        val resolved = ArrayDeque<String>()
        segments.forEach { seg ->
            if (seg == "..") {
                resolved.removeLastOrNull()
            } else {
                resolved.addLast(seg)
            }
        }
        return resolved.joinToString("/")
    }

    fun joinRelativePath(base: String, child: String): String {
        val cleanBase = normalizeRelativePath(base)
        val cleanChild = normalizeRelativePath(child)
        return when {
            cleanBase.isEmpty() -> cleanChild
            cleanChild.isEmpty() -> cleanBase
            else -> "$cleanBase/$cleanChild"
        }
    }

    fun parentRelativePath(path: String): String {
        val clean = normalizeRelativePath(path)
        val idx = clean.lastIndexOf('/')
        return if (idx <= 0) "" else clean.substring(0, idx)
    }

    fun encodePathSegments(relativePath: String): String {
        val clean = normalizeRelativePath(relativePath)
        if (clean.isEmpty()) return ""
        return clean.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { percentEncodeSegment(it) }
    }

    fun percentEncodeSegment(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        return buildString(bytes.size) {
            bytes.forEach { raw ->
                val b = raw.toInt() and BYTE_MASK
                val ch = b.toChar()
                if (isUnreservedUriChar(ch)) {
                    append(ch)
                } else {
                    append('%')
                    append(HEX_CHARS[b ushr HIGH_NIBBLE_SHIFT].uppercaseChar())
                    append(HEX_CHARS[b and LOW_NIBBLE_MASK].uppercaseChar())
                }
            }
        }
    }

    fun percentDecodeSegment(segment: String): String {
        if ('%' !in segment) return segment
        val out = ByteArrayOutputStream(segment.length)
        var i = 0
        while (i < segment.length) {
            val ch = segment[i]
            if (ch == '%' && i + 2 < segment.length) {
                val hi = Character.digit(segment[i + 1], HEX_RADIX)
                val lo = Character.digit(segment[i + 2], HEX_RADIX)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl HIGH_NIBBLE_SHIFT) or lo)
                    i += PERCENT_SEQ_LEN
                    continue
                }
            }
            if (ch.code < ASCII_LIMIT) {
                out.write(ch.code)
                i++
            } else if (Character.isHighSurrogate(ch) && i + 1 < segment.length &&
                Character.isLowSurrogate(segment[i + 1])
            ) {
                out.write(segment.substring(i, i + 2).toByteArray(Charsets.UTF_8))
                i += 2
            } else {
                out.write(ch.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun isUnreservedUriChar(ch: Char): Boolean =
        (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
            ch == '-' || ch == '.' || ch == '_' || ch == '~'

    fun encodeNetworkRef(serverId: String, relativePath: String): String {
        val encodedPath = encodePathSegments(relativePath)
        return "$NETWORK_REF_SCHEME://${percentEncodeSegment(serverId)}/$encodedPath"
    }

    fun isNetworkRef(target: String?): Boolean =
        target?.startsWith("$NETWORK_REF_SCHEME://", ignoreCase = true) == true

    fun parseNetworkRef(target: String?): NetworkTargetRef? {
        if (target.isNullOrBlank() || !isNetworkRef(target)) return null
        val uri = runCatching { URI(target) }.getOrNull() ?: return null
        val serverId = uri.rawAuthority?.takeIf { it.isNotBlank() }?.let(::percentDecodeSegment) ?: return null
        val decodedPath = uri.rawPath.orEmpty()
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { percentDecodeSegment(it) }
        return NetworkTargetRef(serverId = serverId, path = normalizeRelativePath(decodedPath))
    }

    private const val HEX_RADIX = 16
    private const val PERCENT_SEQ_LEN = 3
    private const val ASCII_LIMIT = 128

    fun stableStreamHash(serverId: String, relativePath: String): String {
        val normalized = "$serverId\n${normalizeRelativePath(relativePath)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val v = byte.toInt() and BYTE_MASK
                append(HEX_CHARS[v ushr HIGH_NIBBLE_SHIFT])
                append(HEX_CHARS[v and LOW_NIBBLE_MASK])
            }
        }
    }
}

internal fun normalizeRelativePath(raw: String): String = NetworkModels.normalizeRelativePath(raw)

internal fun encodePathSegments(relativePath: String): String = NetworkModels.encodePathSegments(relativePath)
