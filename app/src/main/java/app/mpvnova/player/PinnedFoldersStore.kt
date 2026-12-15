package app.mpvnova.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.mpvnova.player.network.NetworkModels
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

private const val PINNED_STORE_VERSION = 1
private const val PINNED_STORE_FILE = "pinned_folders.json"
private const val MAX_PINNED_PER_KIND = 24

internal data class PinnedLocalFolder(
    val path: String,
    val label: String,
    val pinnedAtMs: Long,
) {
    val placeId: String
        get() = "pin:$path"
}

internal data class PinnedNetworkFolder(
    val serverId: String,
    val relativePath: String,
    val label: String,
    val pinnedAtMs: Long,
) {
    val stableKey: String
        get() = "$serverId|$relativePath"
}

internal data class PinnedFoldersData(
    val local: List<PinnedLocalFolder> = emptyList(),
    val network: List<PinnedNetworkFolder> = emptyList(),
)

internal object PinnedFoldersStore {
    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-pinned-folders").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun loadLocalAsync(context: Context, onResult: (List<PinnedLocalFolder>) -> Unit) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val items = synchronized(lock) { readLocked(appContext.filesDir).local }
                .filter { File(it.path).isDirectory }
            mainHandler.post { onResult(items) }
        }
    }

    fun loadNetworkAsync(context: Context, onResult: (List<PinnedNetworkFolder>) -> Unit) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val items = synchronized(lock) { readLocked(appContext.filesDir).network }
            mainHandler.post { onResult(items) }
        }
    }

    fun toggleLocalPinAsync(
        context: Context,
        path: String,
        label: String,
        onResult: (pinned: Boolean, updated: List<PinnedLocalFolder>) -> Unit,
    ) {
        val normalized = normalizeLocalDirPath(path)
        val cleanLabel = label.trim().ifEmpty { File(normalized).name.ifEmpty { normalized } }
        val appContext = context.applicationContext
        ioExecutor.execute {
            val (pinned, updated) = toggleLocalPinLocked(appContext.filesDir, normalized, cleanLabel)
            mainHandler.post { onResult(pinned, updated) }
        }
    }

    fun removeLocalPinAsync(
        context: Context,
        path: String,
        onResult: (List<PinnedLocalFolder>) -> Unit,
    ) {
        val normalized = normalizeLocalDirPath(path)
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = synchronized(lock) {
                val data = readLocked(appContext.filesDir)
                val next = data.local.filterNot { it.path == normalized }
                writeLocked(appContext.filesDir, data.copy(local = next))
                next
            }
            mainHandler.post { onResult(updated) }
        }
    }

    fun toggleNetworkPinAsync(
        context: Context,
        serverId: String,
        relativePath: String,
        label: String,
        onResult: (pinned: Boolean, updated: List<PinnedNetworkFolder>) -> Unit,
    ) {
        val cleanPath = NetworkModels.normalizeRelativePath(relativePath)
        val cleanLabel = label.trim().ifEmpty { cleanPath.substringAfterLast('/').ifEmpty { serverId } }
        val appContext = context.applicationContext
        ioExecutor.execute {
            val (pinned, updated) = toggleNetworkPinLocked(appContext.filesDir, serverId, cleanPath, cleanLabel)
            mainHandler.post { onResult(pinned, updated) }
        }
    }

    fun removeNetworkPinAsync(
        context: Context,
        serverId: String,
        relativePath: String,
        onResult: (List<PinnedNetworkFolder>) -> Unit,
    ) {
        val cleanPath = NetworkModels.normalizeRelativePath(relativePath)
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = synchronized(lock) {
                val data = readLocked(appContext.filesDir)
                val next = data.network.filterNot { it.serverId == serverId && it.relativePath == cleanPath }
                writeLocked(appContext.filesDir, data.copy(network = next))
                next
            }
            mainHandler.post { onResult(updated) }
        }
    }

    fun removeNetworkPinsForServerAsync(
        context: Context,
        serverId: String,
        onResult: ((List<PinnedNetworkFolder>) -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = synchronized(lock) {
                val data = readLocked(appContext.filesDir)
                val next = data.network.filterNot { it.serverId == serverId }
                if (next.size != data.network.size) {
                    writeLocked(appContext.filesDir, data.copy(network = next))
                }
                next
            }
            if (onResult != null) {
                mainHandler.post { onResult(updated) }
            }
        }
    }

    internal fun normalizeLocalDirPath(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        return if (trimmed == "/") "/" else trimmed.trimEnd('/')
    }

    internal fun toggleLocalPinLocked(
        filesDir: File,
        normalizedPath: String,
        label: String,
    ): Pair<Boolean, List<PinnedLocalFolder>> = synchronized(lock) {
        val data = readLocked(filesDir)
        val exists = data.local.any { it.path == normalizedPath }
        val next = if (exists) {
            data.local.filterNot { it.path == normalizedPath }
        } else {
            (data.local + PinnedLocalFolder(normalizedPath, label, System.currentTimeMillis()))
                .takeLast(MAX_PINNED_PER_KIND)
        }
        writeLocked(filesDir, data.copy(local = next))
        (!exists) to next
    }

    internal fun toggleNetworkPinLocked(
        filesDir: File,
        serverId: String,
        cleanPath: String,
        label: String,
    ): Pair<Boolean, List<PinnedNetworkFolder>> = synchronized(lock) {
        val data = readLocked(filesDir)
        val exists = data.network.any { it.serverId == serverId && it.relativePath == cleanPath }
        val next = if (exists) {
            data.network.filterNot { it.serverId == serverId && it.relativePath == cleanPath }
        } else {
            (data.network + PinnedNetworkFolder(serverId, cleanPath, label, System.currentTimeMillis()))
                .takeLast(MAX_PINNED_PER_KIND)
        }
        writeLocked(filesDir, data.copy(network = next))
        (!exists) to next
    }

    internal fun readForTest(filesDir: File): PinnedFoldersData = synchronized(lock) { readLocked(filesDir) }

    private fun readLocked(filesDir: File): PinnedFoldersData {
        val file = File(filesDir, PINNED_STORE_FILE)
        if (!file.isFile) return PinnedFoldersData()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return PinnedFoldersData()
        return runCatching {
            val root = JSONObject(raw)
            val localArr = root.optJSONArray("local")
            val networkArr = root.optJSONArray("network")
            PinnedFoldersData(
                local = parseLocalArray(localArr),
                network = parseNetworkArray(networkArr),
            )
        }.getOrDefault(PinnedFoldersData())
    }

    private fun parseLocalArray(arr: JSONArray?): List<PinnedLocalFolder> {
        if (arr == null) return emptyList()
        val list = ArrayList<PinnedLocalFolder>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            val path = obj?.optString("path", "")?.let(::normalizeLocalDirPath).orEmpty()
            if (obj != null && path.isNotEmpty()) {
                val label = obj.optString("label", "").trim().ifEmpty { File(path).name.ifEmpty { path } }
                list.add(PinnedLocalFolder(path, label, obj.optLong("pinnedAtMs", 0L)))
            }
        }
        return list
    }

    private fun parseNetworkArray(arr: JSONArray?): List<PinnedNetworkFolder> {
        if (arr == null) return emptyList()
        val list = ArrayList<PinnedNetworkFolder>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            val serverId = obj?.optString("serverId", "")?.trim().orEmpty()
            if (obj != null && serverId.isNotEmpty()) {
                val relPath = NetworkModels.normalizeRelativePath(obj.optString("relativePath", ""))
                val label = obj.optString("label", "").trim()
                    .ifEmpty { relPath.substringAfterLast('/').ifEmpty { serverId } }
                list.add(PinnedNetworkFolder(serverId, relPath, label, obj.optLong("pinnedAtMs", 0L)))
            }
        }
        return list
    }

    private fun writeLocked(filesDir: File, data: PinnedFoldersData) {
        val target = File(filesDir, PINNED_STORE_FILE)
        val tmp = File(filesDir, "$PINNED_STORE_FILE.tmp")
        val localArr = JSONArray()
        data.local.forEach { item ->
            localArr.put(
                JSONObject().apply {
                    put("path", item.path)
                    put("label", item.label)
                    put("pinnedAtMs", item.pinnedAtMs)
                },
            )
        }
        val netArr = JSONArray()
        data.network.forEach { item ->
            netArr.put(
                JSONObject().apply {
                    put("serverId", item.serverId)
                    put("relativePath", item.relativePath)
                    put("label", item.label)
                    put("pinnedAtMs", item.pinnedAtMs)
                },
            )
        }
        val payload = JSONObject().apply {
            put("version", PINNED_STORE_VERSION)
            put("local", localArr)
            put("network", netArr)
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
