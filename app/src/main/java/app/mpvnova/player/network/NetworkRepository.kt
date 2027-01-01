package app.mpvnova.player.network

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import app.mpvnova.player.NetworkSetting
import app.mpvnova.player.StorageFilterMode
import app.mpvnova.player.StorageSortMode
import app.mpvnova.player.Utils
import app.mpvnova.player.currentHttpAcceleratorConfig
import app.mpvnova.player.matchingSubtitleRank
import app.mpvnova.player.networkOverrides
import app.mpvnova.player.subtitleBaseMatchesVideo
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val DEFAULT_SMB_PORT = 445
private const val DEFAULT_FTP_PORT = 21
private const val DEFAULT_SFTP_PORT = 22
private const val DEFAULT_NFS_PORT = 2049
private const val DEFAULT_DLNA_PORT = 8200
private const val DEFAULT_JELLYFIN_PORT = 8096
private const val DEFAULT_JELLYFIN_HTTPS_PORT = 8920
private const val MAX_VALID_PORT = 65_535
private const val SIDECAR_INITIAL_CAPACITY = 4

internal object NetworkRepository {
    private val ioExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mpvNova-network-io").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val SIDECAR_SUBTITLE_EXTS = setOf(
        "srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi", "lrc", "txt",
    )

    @Suppress("TooGenericExceptionCaught")
    fun listDirectoryAsync(
        server: NetworkServer,
        relativePath: String,
        onSuccess: (List<NetworkEntry>) -> Unit,
        onError: (String) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                val entries = listDirectoryBlocking(server, relativePath)
                mainHandler.post { onSuccess(entries) }
            } catch (e: IOException) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Connection failed"
                mainHandler.post { onError(msg) }
            } catch (e: IllegalArgumentException) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Invalid server configuration"
                mainHandler.post { onError(msg) }
            } catch (e: RuntimeException) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Connection failed"
                mainHandler.post { onError(msg) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun testConnectionAsync(
        server: NetworkServer,
        onResult: (NetworkTestResult) -> Unit,
    ) {
        ioExecutor.execute {
            val result = try {
                when (server.protocol) {
                    NetworkProtocol.SMB -> SmbClientManager.testConnection(server)
                    NetworkProtocol.WEBDAV -> WebDavClient.testConnection(server)
                    NetworkProtocol.HTTP -> HttpDirectoryClient.testConnection(server)
                    NetworkProtocol.FTP -> FtpClientManager.testConnection(server)
                    NetworkProtocol.SFTP -> SftpClientManager.testConnection(server)
                    NetworkProtocol.NFS -> NfsClientManager.testConnection(server)
                    NetworkProtocol.DLNA -> DlnaClient.testConnection(server)
                    NetworkProtocol.JELLYFIN -> JellyfinClient.testConnection(server)
                    NetworkProtocol.S3 -> S3Client.testConnection(server)
                }
            } catch (e: IOException) {
                NetworkTestResult(false, e.message?.takeIf { it.isNotBlank() } ?: "Connection failed")
            } catch (e: IllegalArgumentException) {
                NetworkTestResult(false, e.message?.takeIf { it.isNotBlank() } ?: "Invalid server settings")
            } catch (e: RuntimeException) {
                NetworkTestResult(false, e.message?.takeIf { it.isNotBlank() } ?: "Connection failed")
            }
            mainHandler.post { onResult(result) }
        }
    }

    fun listDirectoryBlocking(server: NetworkServer, relativePath: String): List<NetworkEntry> =
        when (server.protocol) {
            NetworkProtocol.SMB -> SmbClientManager.listDirectory(server, relativePath)
            NetworkProtocol.WEBDAV -> WebDavClient.listDirectory(server, relativePath)
            NetworkProtocol.HTTP -> HttpDirectoryClient.listDirectory(server, relativePath)
            NetworkProtocol.FTP -> FtpClientManager.listDirectory(server, relativePath)
            NetworkProtocol.SFTP -> SftpClientManager.listDirectory(server, relativePath)
            NetworkProtocol.NFS -> NfsClientManager.listDirectory(server, relativePath)
            NetworkProtocol.DLNA -> DlnaClient.listDirectory(server, relativePath)
            NetworkProtocol.JELLYFIN -> JellyfinClient.listDirectory(server, relativePath)
            NetworkProtocol.S3 -> S3Client.listDirectory(server, relativePath)
        }

    fun filterAndSort(
        entries: List<NetworkEntry>,
        filterMode: StorageFilterMode,
        sortMode: StorageSortMode,
    ): List<NetworkEntry> {
        val filtered = entries.filter { entry ->
            entry.isDirectory || filterMode.matchesExtension(entry.extensionLower())
        }
        val comparator = Comparator<NetworkEntry> { a, b ->
            if (a.isDirectory != b.isDirectory) {
                return@Comparator if (a.isDirectory) -1 else 1
            }
            when (sortMode) {
                StorageSortMode.NAME_ASC -> a.name.compareTo(b.name, ignoreCase = true)
                StorageSortMode.DATE_DESC -> {
                    val cmp = b.modifiedAtMs.compareTo(a.modifiedAtMs)
                    if (cmp != 0) cmp else a.name.compareTo(b.name, ignoreCase = true)
                }
                StorageSortMode.SIZE_DESC -> {
                    val cmp = b.sizeBytes.compareTo(a.sizeBytes)
                    if (cmp != 0) cmp else a.name.compareTo(b.name, ignoreCase = true)
                }
            }
        }
        return filtered.sortedWith(comparator)
    }

    enum class PickerFilter {
        SUBTITLES,
        AUDIO,
        ALL,
    }

    fun filterPickerEntries(
        entries: List<NetworkEntry>,
        filter: PickerFilter,
    ): List<NetworkEntry> = entries
        .filter { entry ->
            entry.isDirectory || when (filter) {
                PickerFilter.SUBTITLES -> entry.extensionLower() in NETWORK_SUBTITLE_EXTENSIONS
                PickerFilter.AUDIO -> entry.extensionLower() in Utils.AUDIO_EXTENSIONS
                PickerFilter.ALL -> true
            }
        }
        .sortedWith(
            compareBy<NetworkEntry> { !it.isDirectory }
                .thenBy { it.name.lowercase(Locale.ROOT) },
        )

    fun runBackground(block: () -> Unit) {
        ioExecutor.execute(block)
    }

    fun postMain(block: () -> Unit) {
        mainHandler.post(block)
    }

    internal data class SidecarSubtitleEntry(
        val stem: String,
        val lowerName: String,
        val isLowPriorityExtension: Boolean,
        val entry: NetworkEntry,
    )

    fun buildSidecarSubtitleIndex(directoryEntries: List<NetworkEntry>): List<SidecarSubtitleEntry> =
        directoryEntries.mapNotNull { candidate ->
            val ext = if (candidate.isDirectory) "" else candidate.extensionLower()
            if (ext !in SIDECAR_SUBTITLE_EXTS) {
                null
            } else {
                val stem = sidecarSubtitleStem(candidate)
                if (stem.isEmpty()) {
                    null
                } else {
                    SidecarSubtitleEntry(
                        stem = stem,
                        lowerName = candidate.name.lowercase(Locale.ROOT),
                        isLowPriorityExtension = ext == "txt",
                        entry = candidate,
                    )
                }
            }
        }

    @Suppress("ReturnCount")
    fun findMatchingSidecarSubtitles(
        videoEntry: NetworkEntry,
        directoryEntries: List<NetworkEntry>,
        subtitleIndex: List<SidecarSubtitleEntry> = buildSidecarSubtitleIndex(directoryEntries),
    ): List<NetworkEntry> {
        val videoStem = videoEntryStem(videoEntry)
        if (videoStem.isEmpty() || subtitleIndex.isEmpty()) return emptyList()
        var first: SidecarSubtitleEntry? = null
        var multiple: ArrayList<SidecarSubtitleEntry>? = null
        for (item in subtitleIndex) {
            if (item.entry.path == videoEntry.path || !subtitleBaseMatchesVideo(item.stem, videoStem)) {
                continue
            }
            if (first == null) {
                first = item
            } else {
                val list = multiple ?: ArrayList<SidecarSubtitleEntry>(SIDECAR_INITIAL_CAPACITY).also {
                    it.add(first)
                    multiple = it
                }
                list.add(item)
            }
        }
        val matches = multiple ?: return first?.let { listOf(it.entry) }.orEmpty()
        matches.sortWith(
            compareBy<SidecarSubtitleEntry> { it.isLowPriorityExtension }
                .thenBy { matchingSubtitleRank(videoStem, it.stem) }
                .thenBy { it.lowerName },
        )
        return matches.map { it.entry }
    }

    private fun videoEntryStem(videoEntry: NetworkEntry): String =
        stripKnownExtension(videoEntry.name, Utils.MEDIA_EXTENSIONS)

    private fun sidecarSubtitleStem(candidate: NetworkEntry): String =
        stripKnownExtension(candidate.name, SIDECAR_SUBTITLE_EXTS)

    private fun stripKnownExtension(name: String, extensions: Set<String>): String {
        val dot = name.lastIndexOf('.')
        val hasKnownExt = dot >= 0 && name.substring(dot + 1).lowercase(Locale.ROOT) in extensions
        return if (hasKnownExt) name.substring(0, dot) else name
    }

    fun isPlayableMediaEntry(entry: NetworkEntry): Boolean =
        !entry.isDirectory && (
            entry.extensionLower() in Utils.MEDIA_EXTENSIONS ||
                !entry.directStreamUrl.isNullOrBlank()
            )

    fun fetchJellyfinSubtitlesAsync(
        server: NetworkServer,
        relativePath: String,
        onResult: (List<String>) -> Unit,
    ) {
        ioExecutor.execute {
            val urls = runCatching {
                JellyfinClient.fetchExternalSubtitles(server, relativePath).map { it.url }
            }.getOrDefault(emptyList())
            mainHandler.post { onResult(urls) }
        }
    }

    fun resolveProxyUrlForRef(context: Context, networkRef: String): ResolvedNetworkPlayback? {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return null
        val server = NetworkServerStore.findById(context, ref.serverId) ?: return null
        val fileName = ref.path.substringAfterLast('/').ifEmpty { server.displayTitle() }
        val networkValues = context.networkOverrides()
        NetworkStreamProxy.setStreamTimeoutSeconds(
            networkValues[NetworkSetting.TIMEOUT]?.toIntOrNull(),
        )
        NetworkStreamProxy.setHttpAcceleratorConfig(context.currentHttpAcceleratorConfig(networkValues))
        val proxyUrl = NetworkStreamProxy.registerFile(server, ref.path, fileName)
        return ResolvedNetworkPlayback(
            server = server,
            relativePath = ref.path,
            fileName = fileName,
            proxyUrl = proxyUrl,
            networkRef = networkRef,
        )
    }

    fun resolveProxyUrlForRefAsync(
        context: Context,
        networkRef: String,
        onResult: (ResolvedNetworkPlayback?) -> Unit,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val resolved = runCatching { resolveProxyUrlForRef(appContext, networkRef) }.getOrNull()
            mainHandler.post { onResult(resolved) }
        }
    }

    fun parseUserHostInput(
        protocol: NetworkProtocol,
        rawHostOrUrl: String,
        explicitPort: Int?,
        explicitShare: String,
        explicitBasePath: String,
        useHttpsToggle: Boolean,
    ): ParsedServerEndpoint {
        val trimmed = rawHostOrUrl.trim()
        if (protocol == NetworkProtocol.SMB && (trimmed.startsWith("\\\\") || trimmed.startsWith("//"))) {
            return parseUncSmbInput(trimmed, explicitPort, explicitShare, explicitBasePath)
        }
        if (!trimmed.contains("://")) {
            return parsePlainHostInput(
                protocol = protocol,
                trimmed = trimmed,
                explicitPort = explicitPort,
                explicitShare = explicitShare,
                explicitBasePath = explicitBasePath,
                useHttpsToggle = useHttpsToggle,
            )
        }
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.US).orEmpty()
        val parsedHost = uri?.host?.trim().orEmpty().ifEmpty { trimmed }
        val schemeDefaultPort = when (scheme) {
            "https", "davs", "webdavs" -> DEFAULT_HTTPS_PORT
            "http", "dav", "webdav" -> DEFAULT_HTTP_PORT
            else -> null
        }
        val parsedPort = explicitPort ?: uri?.port?.takeIf { it > 0 } ?: schemeDefaultPort
        val rawUriPath = uri?.path.orEmpty()
        val parsedPath = normalizeBasePathForProtocol(protocol, rawUriPath)
        val resolvedHttps = resolveSchemeTls(scheme, useHttpsToggle)
        val cleanPort = normalizePortForProtocol(protocol, parsedPort, resolvedHttps)
        return assembleParsedUriEndpoint(
            protocol = protocol,
            parsedHost = parsedHost,
            cleanPort = cleanPort,
            parsedPath = parsedPath,
            explicitShare = explicitShare,
            explicitBasePath = explicitBasePath,
            resolvedHttps = resolvedHttps,
        )
    }

    private fun resolveSchemeTls(scheme: String, fallback: Boolean): Boolean = when (scheme) {
        "https", "davs", "webdavs", "ftps" -> true
        "http", "dav", "webdav", "ftp" -> false
        else -> fallback
    }

    private fun normalizePortForProtocol(protocol: NetworkProtocol, port: Int?, useHttps: Boolean): Int? {
        val defaultPort = when (protocol) {
            NetworkProtocol.SMB -> DEFAULT_SMB_PORT
            NetworkProtocol.FTP -> DEFAULT_FTP_PORT
            NetworkProtocol.SFTP -> DEFAULT_SFTP_PORT
            NetworkProtocol.NFS -> DEFAULT_NFS_PORT
            NetworkProtocol.DLNA -> DEFAULT_DLNA_PORT
            NetworkProtocol.JELLYFIN -> if (useHttps) DEFAULT_JELLYFIN_HTTPS_PORT else DEFAULT_JELLYFIN_PORT
            NetworkProtocol.WEBDAV,
            NetworkProtocol.HTTP,
            NetworkProtocol.S3,
            -> if (useHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        }
        return port?.takeIf { it != defaultPort }
    }

    @Suppress("LongParameterList")
    private fun assembleParsedUriEndpoint(
        protocol: NetworkProtocol,
        parsedHost: String,
        cleanPort: Int?,
        parsedPath: String,
        explicitShare: String,
        explicitBasePath: String,
        resolvedHttps: Boolean,
    ): ParsedServerEndpoint = when {
        protocol == NetworkProtocol.SMB && explicitShare.isBlank() && parsedPath.isNotEmpty() -> {
            val slash = parsedPath.indexOf('/')
            val sharePart = if (slash < 0) parsedPath else parsedPath.substring(0, slash)
            val restPath = if (slash < 0) "" else parsedPath.substring(slash + 1)
            val combined = NetworkModels.joinRelativePath(restPath, explicitBasePath)
            ParsedServerEndpoint(parsedHost, cleanPort, sharePart, combined, false)
        }
        protocol == NetworkProtocol.S3 && explicitShare.isBlank() && parsedPath.isNotEmpty() -> {
            val slash = parsedPath.indexOf('/')
            val bucketPart = if (slash < 0) parsedPath else parsedPath.substring(0, slash)
            val restPath = if (slash < 0) "" else parsedPath.substring(slash + 1)
            val combined = NetworkModels.joinRelativePath(restPath, explicitBasePath)
            ParsedServerEndpoint(parsedHost, cleanPort, bucketPart, combined, resolvedHttps)
        }
        protocol == NetworkProtocol.NFS && explicitShare.isBlank() && parsedPath.isNotEmpty() -> ParsedServerEndpoint(
            host = parsedHost,
            port = cleanPort,
            share = "/$parsedPath",
            basePath = NetworkModels.normalizeRelativePath(explicitBasePath),
            useHttps = false,
        )
        protocol == NetworkProtocol.SFTP -> ParsedServerEndpoint(
            host = parsedHost,
            port = cleanPort,
            share = "",
            basePath = joinBasePathForSftp(parsedPath, explicitBasePath),
            useHttps = false,
        )
        else -> ParsedServerEndpoint(
            host = parsedHost,
            port = cleanPort,
            share = sanitizeShareInput(protocol, explicitShare),
            basePath = NetworkModels.joinRelativePath(parsedPath, explicitBasePath),
            useHttps = resolvedHttps,
        )
    }

    private fun normalizeBasePathForProtocol(protocol: NetworkProtocol, rawPath: String): String {
        val trimmed = rawPath.trim().replace('\\', '/')
        val normalized = NetworkModels.normalizeRelativePath(trimmed)
        if (protocol == NetworkProtocol.SFTP && trimmed.startsWith("/")) {
            return if (normalized.isEmpty()) "/" else "/$normalized"
        }
        return normalized
    }

    private fun joinBasePathForSftp(uriPath: String, explicitBasePath: String): String {
        val cleanExplicit = explicitBasePath.trim().replace('\\', '/')
        if (cleanExplicit.startsWith("/")) {
            return normalizeBasePathForProtocol(NetworkProtocol.SFTP, cleanExplicit)
        }
        val combined = NetworkModels.joinRelativePath(uriPath, cleanExplicit)
        val isAbsolute = uriPath.trim().startsWith("/")
        return when {
            isAbsolute -> if (combined.isEmpty()) "/" else "/$combined"
            else -> combined
        }
    }

    private fun sanitizeShareInput(protocol: NetworkProtocol, rawShare: String): String =
        if (protocol == NetworkProtocol.NFS) {
            rawShare.trim().replace('\\', '/')
        } else {
            rawShare.trim().trim('/', '\\')
        }

    private fun parseUncSmbInput(
        trimmed: String,
        explicitPort: Int?,
        explicitShare: String,
        explicitBasePath: String,
    ): ParsedServerEndpoint {
        val parts = trimmed.replace('\\', '/').trimStart('/').split('/').filter { it.isNotEmpty() }
        val hostPart = parts.firstOrNull().orEmpty()
        val parsedShare = explicitShare.trim().trim('/', '\\').ifEmpty { parts.getOrNull(1).orEmpty() }
        val uncRest = if (parts.size > 2) parts.drop(2).joinToString("/") else ""
        return ParsedServerEndpoint(
            host = hostPart,
            port = explicitPort,
            share = parsedShare,
            basePath = NetworkModels.joinRelativePath(uncRest, explicitBasePath),
            useHttps = false,
        )
    }

    private fun parsePlainHostInput(
        protocol: NetworkProtocol,
        trimmed: String,
        explicitPort: Int?,
        explicitShare: String,
        explicitBasePath: String,
        useHttpsToggle: Boolean,
    ): ParsedServerEndpoint {
        val clean = trimmed.trimEnd('/')
        var parsedHost = clean
        var inlinePort: Int? = null
        if (clean.startsWith('[') && "]:" in clean) {
            val closeBracket = clean.indexOf(']')
            val portCandidate = clean.substring(closeBracket + 2).toIntOrNull()
            if (portCandidate != null && portCandidate in 1..MAX_VALID_PORT) {
                parsedHost = clean.substring(1, closeBracket)
                inlinePort = portCandidate
            }
        } else if (clean.count { it == ':' } == 1) {
            val colon = clean.indexOf(':')
            val portCandidate = clean.substring(colon + 1).toIntOrNull()
            if (portCandidate != null && portCandidate in 1..MAX_VALID_PORT) {
                parsedHost = clean.substring(0, colon)
                inlinePort = portCandidate
            }
        }
        val finalPort = explicitPort ?: inlinePort
        val cleanPort = normalizePortForProtocol(protocol, finalPort, useHttpsToggle)
        return ParsedServerEndpoint(
            host = parsedHost,
            port = cleanPort,
            share = if (protocol == NetworkProtocol.NFS) {
                explicitShare.trim().replace('\\', '/')
            } else {
                explicitShare.trim().trim('/', '\\')
            },
            basePath = normalizeBasePathForProtocol(protocol, explicitBasePath),
            useHttps = useHttpsToggle,
        )
    }

    data class ParsedServerEndpoint(
        val host: String,
        val port: Int?,
        val share: String,
        val basePath: String,
        val useHttps: Boolean,
    )

    data class ResolvedNetworkPlayback(
        val server: NetworkServer,
        val relativePath: String,
        val fileName: String,
        val proxyUrl: String,
        val networkRef: String,
    )
}
