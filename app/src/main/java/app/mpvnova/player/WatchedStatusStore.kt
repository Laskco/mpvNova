package app.mpvnova.player

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkStreamProxy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

private const val WATCHED_STORE_VERSION = 1
private const val WATCHED_STORE_FILE = "watched_status.json"
private const val MAX_WATCHED_ENTRIES = 2_000
private const val WATCHED_THRESHOLD_PERCENT = 90
private const val PERCENT_MAX = 100
private const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

internal data class WatchedStatus(
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val updatedAtMs: Long,
) {
    fun progressPercent(): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs * PERCENT_MAX.toLong()) / durationMs).toInt().coerceIn(0, PERCENT_MAX)
    }

    fun isWatched(): Boolean = completed || (durationMs > 0L && progressPercent() >= WATCHED_THRESHOLD_PERCENT)

    fun isInProgress(): Boolean =
        !isWatched() && durationMs > 0L && positionMs >= RecentHistoryStore.MIN_RESUME_POSITION_MS
}

internal object WatchedStatusStore {
    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-watched-status").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val primaryStorageRoot by lazy {
        runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault("/storage/emulated/0")
    }

    @Volatile
    private var snapshot: Map<String, WatchedStatus> = emptyMap()

    @Volatile
    private var loadedOnce: Boolean = false

    @Volatile
    private var seededFromRecent: Boolean = false

    fun keyForLocalPath(rawPath: String?): String? {
        val raw = rawPath?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val path = if (raw.startsWith("file://", ignoreCase = true)) {
            raw.removePrefix("file://").removePrefix("FILE://")
        } else {
            raw
        }
        val normalized = path.replace('\\', '/').trimEnd('/')
        return if (normalized.isEmpty()) null else "file:$normalized"
    }

    fun keyForDocumentUri(rawUri: String?): String? {
        val raw = rawUri?.trim().orEmpty()
        return if (raw.startsWith("content://", ignoreCase = true)) "uri:$raw" else null
    }

    fun keyForNetworkRef(networkRef: String?): String? {
        val parsed = NetworkModels.parseNetworkRef(networkRef) ?: return null
        val canonical = NetworkModels.encodeNetworkRef(parsed.serverId, parsed.path)
        return "net:$canonical"
    }

    fun keyForNetworkFile(serverId: String, relativePath: String): String =
        "net:${NetworkModels.encodeNetworkRef(serverId, relativePath)}"

    fun keyForRecentItem(item: RecentHistoryItem): String? {
        val target = item.launchTarget.ifBlank { item.id }
        return when {
            NetworkModels.isNetworkRef(target) -> keyForNetworkRef(target)
            item.origin == RecentOrigin.OPEN_URL -> null
            target.startsWith("/") || target.startsWith("file://", ignoreCase = true) ->
                keyForLocalPath(target)
            target.startsWith("content://", ignoreCase = true) ->
                keyForDocumentUri(target)
            else -> null
        }
    }

    private fun keysForRecentItem(item: RecentHistoryItem): List<String> {
        val primary = keyForRecentItem(item) ?: return emptyList()
        val target = item.launchTarget.ifBlank { item.id }
        val localMirror = if (target.startsWith("content://", ignoreCase = true)) {
            runCatching { Uri.parse(target) }.getOrNull()
                ?.let(::resolveExternalStoragePath)
                ?.let(::keyForLocalPath)
        } else {
            null
        }
        return if (localMirror != null && localMirror != primary) {
            listOf(primary, localMirror)
        } else {
            listOf(primary)
        }
    }

    @JvmStatic
    fun lookupLocalFile(file: File?): WatchedStatus? {
        if (file == null) return null
        val key = keyForLocalPath(file.path) ?: return null
        return snapshot[key]
    }

    @JvmStatic
    fun lookupDocumentUri(uri: Uri?): WatchedStatus? {
        if (uri == null) return null
        val uriStatus = keyForDocumentUri(uri.toString())?.let { snapshot[it] }
        val fileStatus = resolveExternalStoragePath(uri)?.let(::keyForLocalPath)?.let { snapshot[it] }
        return when {
            uriStatus == null -> fileStatus
            fileStatus == null -> uriStatus
            fileStatus.updatedAtMs > uriStatus.updatedAtMs -> fileStatus
            else -> uriStatus
        }
    }

    fun lookupNetworkFile(serverId: String, relativePath: String): WatchedStatus? =
        snapshot[keyForNetworkFile(serverId, relativePath)]

    fun lookupNetworkRef(networkRef: String?): WatchedStatus? {
        val key = keyForNetworkRef(networkRef) ?: return null
        return snapshot[key]
    }

    fun lookupPlaybackTarget(filename: String?): WatchedStatus? {
        val raw = filename?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val proxyMeta = NetworkStreamProxy.lookupMetadataForProxyUrl(raw)
        return when {
            proxyMeta != null -> lookupNetworkRef(proxyMeta.networkRef)
            NetworkModels.isNetworkRef(raw) -> lookupNetworkRef(raw)
            raw.startsWith("content://", ignoreCase = true) ->
                runCatching { Uri.parse(raw) }.getOrNull()?.let(::lookupDocumentUri)
            raw.startsWith("/") || raw.startsWith("file://", ignoreCase = true) ->
                keyForLocalPath(raw)?.let { snapshot[it] }
            else -> null
        }
    }

    private fun resolveExternalStoragePath(uri: Uri): String? {
        val docId = uri.takeIf { it.authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY }
            ?.let { runCatching { DocumentsContract.getDocumentId(it) }.getOrNull() }
            ?.takeIf { ':' in it }
        val volume = docId?.substringBefore(':').orEmpty()
        val relPath = docId?.substringAfter(':')?.trim('/').orEmpty()
        val validVolume = volume.isNotEmpty() && volume != "." && volume != ".." && '/' !in volume
        val validRel = relPath.isNotEmpty() &&
            relPath.splitToSequence('/').none { it.isEmpty() || it == "." || it == ".." }
        return if (validVolume && validRel) {
            val root = if (volume == "primary") primaryStorageRoot else "/storage/$volume"
            "$root/$relPath"
        } else {
            null
        }
    }

    fun ensureLoadedAsync(context: Context, forceReload: Boolean = false, onReady: (() -> Unit)? = null) {
        if (loadedOnce && seededFromRecent && !forceReload) {
            onReady?.invoke()
            return
        }
        val appContext = context.applicationContext
        ioExecutor.execute {
            loadBlocking(appContext)
            if (onReady != null) {
                mainHandler.post { onReady() }
            }
        }
    }

    fun recordProgressAsync(
        context: Context,
        item: RecentHistoryItem,
        completed: Boolean,
    ) {
        val keys = keysForRecentItem(item)
        if (keys.isEmpty()) return
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val entry = WatchedStatus(
            positionMs = if (completed) 0L else item.positionMs.coerceAtLeast(0L),
            durationMs = item.durationMs.coerceAtLeast(0L),
            completed = completed,
            updatedAtMs = now,
        )
        ioExecutor.execute {
            recordKeysLocked(appContext.filesDir, keys, entry)
        }
    }

    internal fun recordForTest(filesDir: File, key: String, status: WatchedStatus) {
        recordKeysLocked(filesDir, listOf(key), status)
    }

    internal fun loadFromDirForTest(filesDir: File): Map<String, WatchedStatus> = synchronized(lock) {
        val map = readEntriesLocked(filesDir)
        snapshot = map
        loadedOnce = true
        map
    }

    private fun loadBlocking(context: Context) {
        val filesDir = context.filesDir
        val recent = runCatching { RecentHistoryStore.loadAll(context, reconcileWatchLater = false) }
            .getOrDefault(emptyList())
        synchronized(lock) {
            val map = LinkedHashMap(readEntriesLocked(filesDir))
            var seeded = false
            recent.forEach { item ->
                val keys = keysForRecentItem(item)
                if (keys.isNotEmpty() &&
                    item.durationMs > 0L &&
                    item.positionMs >= RecentHistoryStore.MIN_RESUME_POSITION_MS
                ) {
                    val seededEntry = WatchedStatus(
                        positionMs = item.positionMs,
                        durationMs = item.durationMs,
                        completed = false,
                        updatedAtMs = item.lastPlayedAtMs,
                    )
                    keys.forEach { key ->
                        if (key !in map) {
                            map[key] = seededEntry
                            seeded = true
                        }
                    }
                }
            }
            if (seeded) {
                writeEntriesLocked(filesDir, trimMap(map))
            }
            snapshot = HashMap(map)
            loadedOnce = true
            seededFromRecent = true
        }
    }

    private fun recordKeysLocked(
        filesDir: File,
        keys: List<String>,
        status: WatchedStatus,
    ) = synchronized(lock) {
        val current = LinkedHashMap(if (loadedOnce) snapshot else readEntriesLocked(filesDir))
        val statusWatched = status.isWatched()
        var changed = false
        for (key in keys) {
            val existing = current[key]
            if (!statusWatched && status.positionMs < RecentHistoryStore.MIN_RESUME_POSITION_MS) {
                if (existing == null || existing.isWatched()) continue
            }
            val merged = if (statusWatched) {
                status.copy(
                    completed = true,
                    durationMs = if (status.durationMs > 0L) status.durationMs else existing?.durationMs ?: 0L,
                )
            } else {
                status
            }
            current[key] = merged
            changed = true
        }
        val finalMap = if (changed) {
            val trimmed = trimMap(current)
            writeEntriesLocked(filesDir, trimmed)
            trimmed
        } else {
            current
        }
        snapshot = HashMap(finalMap)
        loadedOnce = true
    }

    private fun trimMap(map: Map<String, WatchedStatus>): Map<String, WatchedStatus> {
        if (map.size <= MAX_WATCHED_ENTRIES) return map
        return map.entries
            .sortedByDescending { it.value.updatedAtMs }
            .take(MAX_WATCHED_ENTRIES)
            .associate { it.key to it.value }
    }

    private fun readEntriesLocked(filesDir: File): Map<String, WatchedStatus> {
        val file = File(filesDir, WATCHED_STORE_FILE)
        if (!file.isFile) return emptyMap()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("entries") ?: return@runCatching emptyMap()
            val result = LinkedHashMap<String, WatchedStatus>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                val key = obj?.optString("key", "")?.trim().orEmpty()
                if (obj != null && key.isNotEmpty()) {
                    result[key] = WatchedStatus(
                        positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                        durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                        completed = obj.optBoolean("completed", false),
                        updatedAtMs = obj.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
                    )
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun writeEntriesLocked(filesDir: File, map: Map<String, WatchedStatus>) {
        val target = File(filesDir, WATCHED_STORE_FILE)
        val tmp = File(filesDir, "$WATCHED_STORE_FILE.tmp")
        val arr = JSONArray()
        map.forEach { (key, status) ->
            arr.put(
                JSONObject().apply {
                    put("key", key)
                    put("positionMs", status.positionMs)
                    put("durationMs", status.durationMs)
                    put("completed", status.completed)
                    put("updatedAtMs", status.updatedAtMs)
                },
            )
        }
        val payload = JSONObject().apply {
            put("version", WATCHED_STORE_VERSION)
            put("entries", arr)
        }.toString()
        try {
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: IOException) {
            tmp.delete()
        }
    }
}
