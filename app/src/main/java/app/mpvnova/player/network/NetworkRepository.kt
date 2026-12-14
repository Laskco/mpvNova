package app.mpvnova.player.network

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import app.mpvnova.player.StorageFilterMode
import app.mpvnova.player.StorageSortMode
import app.mpvnova.player.Utils
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors

private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private const val DEFAULT_SMB_PORT = 445
private const val MAX_VALID_PORT = 65_535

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

    fun findMatchingSidecarSubtitles(
        videoEntry: NetworkEntry,
        directoryEntries: List<NetworkEntry>,
    ): List<NetworkEntry> {
        val videoStem = videoEntry.name.substringBeforeLast('.', videoEntry.name).lowercase(Locale.ROOT)
        if (videoStem.isEmpty()) return emptyList()
        return directoryEntries.filter { candidate ->
            if (candidate.isDirectory || candidate.path == videoEntry.path) return@filter false
            val ext = candidate.extensionLower()
            if (ext !in SIDECAR_SUBTITLE_EXTS) return@filter false
            val candLower = candidate.name.lowercase(Locale.ROOT)
            candLower == "$videoStem.$ext" || candLower.startsWith("$videoStem.")
        }
    }

    fun isPlayableMediaEntry(entry: NetworkEntry): Boolean =
        !entry.isDirectory && entry.extensionLower() in Utils.MEDIA_EXTENSIONS

    fun resolveProxyUrlForRef(context: Context, networkRef: String): ResolvedNetworkPlayback? {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return null
        val server = NetworkServerStore.findById(context, ref.serverId) ?: return null
        val fileName = ref.path.substringAfterLast('/').ifEmpty { server.displayTitle() }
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
        val parsedPort = explicitPort ?: uri?.port?.takeIf { it > 0 }
        val parsedPath = NetworkModels.normalizeRelativePath(uri?.path.orEmpty())
        val resolvedHttps = when (scheme) {
            "https", "davs", "webdavs" -> true
            "http", "dav", "webdav" -> false
            else -> useHttpsToggle
        }
        val cleanPort = when (protocol) {
            NetworkProtocol.SMB -> parsedPort?.takeIf { it != DEFAULT_SMB_PORT }
            NetworkProtocol.WEBDAV, NetworkProtocol.HTTP -> {
                val defaultP = if (resolvedHttps) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
                parsedPort?.takeIf { it != defaultP }
            }
        }
        return if (protocol == NetworkProtocol.SMB && explicitShare.isBlank() && parsedPath.isNotEmpty()) {
            val slash = parsedPath.indexOf('/')
            val sharePart = if (slash < 0) parsedPath else parsedPath.substring(0, slash)
            val restPath = if (slash < 0) "" else parsedPath.substring(slash + 1)
            val combinedPath = NetworkModels.joinRelativePath(restPath, explicitBasePath)
            ParsedServerEndpoint(parsedHost, cleanPort, sharePart, combinedPath, false)
        } else {
            val combinedPath = NetworkModels.joinRelativePath(parsedPath, explicitBasePath)
            ParsedServerEndpoint(
                host = parsedHost,
                port = cleanPort,
                share = explicitShare.trim().trim('/', '\\'),
                basePath = combinedPath,
                useHttps = resolvedHttps,
            )
        }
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
        val cleanPort = when (protocol) {
            NetworkProtocol.SMB -> finalPort?.takeIf { it != DEFAULT_SMB_PORT }
            NetworkProtocol.WEBDAV, NetworkProtocol.HTTP -> {
                val defaultP = if (useHttpsToggle) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
                finalPort?.takeIf { it != defaultP }
            }
        }
        return ParsedServerEndpoint(
            host = parsedHost,
            port = cleanPort,
            share = explicitShare.trim().trim('/', '\\'),
            basePath = NetworkModels.normalizeRelativePath(explicitBasePath),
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
