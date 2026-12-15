package app.mpvnova.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

private const val SAVED_URL_STORE_VERSION = 1
private const val SAVED_URL_STORE_FILE = "saved_urls.json"
private const val MAX_SAVED_URLS = 100

internal data class SavedStreamUrl(
    val url: String,
    val label: String,
    val savedAtMs: Long,
) {
    fun displayTitle(): String = label.trim().ifEmpty { url }
}

internal object SavedUrlStore {
    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-saved-urls").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun loadAllAsync(context: Context, onResult: (List<SavedStreamUrl>) -> Unit) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val items = synchronized(lock) { readLocked(appContext.filesDir) }
            mainHandler.post { onResult(items) }
        }
    }

    fun saveAsync(
        context: Context,
        url: String,
        defaultLabel: String = "",
        onResult: (List<SavedStreamUrl>) -> Unit,
    ) {
        val cleanUrl = url.trim()
        val cleanLabel = defaultLabel.trim()
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = saveLocked(appContext.filesDir, cleanUrl, cleanLabel)
            mainHandler.post { onResult(updated) }
        }
    }

    fun toggleSavedAsync(
        context: Context,
        url: String,
        defaultLabel: String = "",
        onResult: (saved: Boolean, updated: List<SavedStreamUrl>) -> Unit,
    ) {
        val cleanUrl = url.trim()
        val appContext = context.applicationContext
        ioExecutor.execute {
            val (saved, updated) = toggleSavedLocked(appContext.filesDir, cleanUrl, defaultLabel.trim())
            mainHandler.post { onResult(saved, updated) }
        }
    }

    internal fun saveLocked(
        filesDir: File,
        cleanUrl: String,
        defaultLabel: String,
    ): List<SavedStreamUrl> = synchronized(lock) {
        if (cleanUrl.isEmpty()) return@synchronized readLocked(filesDir)
        val current = readLocked(filesDir)
        val existing = current.firstOrNull { it.url == cleanUrl }
        if (existing != null) {
            if (defaultLabel.isNotEmpty() && existing.label != defaultLabel) {
                val updated = current.map { item ->
                    if (item.url == cleanUrl) item.copy(label = defaultLabel) else item
                }
                writeLocked(filesDir, updated)
                return@synchronized updated
            }
            return@synchronized current
        }
        val entry = SavedStreamUrl(
            url = cleanUrl,
            label = defaultLabel,
            savedAtMs = System.currentTimeMillis(),
        )
        val next = (listOf(entry) + current).take(MAX_SAVED_URLS)
        writeLocked(filesDir, next)
        next
    }

    fun renameAsync(
        context: Context,
        url: String,
        newLabel: String,
        onResult: (List<SavedStreamUrl>) -> Unit,
    ) {
        val cleanUrl = url.trim()
        val cleanLabel = newLabel.trim()
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = synchronized(lock) {
                val current = readLocked(appContext.filesDir)
                val next = current.map { item ->
                    if (item.url == cleanUrl) item.copy(label = cleanLabel) else item
                }
                writeLocked(appContext.filesDir, next)
                next
            }
            mainHandler.post { onResult(updated) }
        }
    }

    fun removeAsync(
        context: Context,
        url: String,
        onResult: (List<SavedStreamUrl>) -> Unit,
    ) {
        val cleanUrl = url.trim()
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = synchronized(lock) {
                val current = readLocked(appContext.filesDir)
                val next = current.filterNot { it.url == cleanUrl }
                writeLocked(appContext.filesDir, next)
                next
            }
            mainHandler.post { onResult(updated) }
        }
    }

    internal fun toggleSavedLocked(
        filesDir: File,
        cleanUrl: String,
        defaultLabel: String,
    ): Pair<Boolean, List<SavedStreamUrl>> = synchronized(lock) {
        if (cleanUrl.isEmpty()) return@synchronized false to readLocked(filesDir)
        val current = readLocked(filesDir)
        val exists = current.any { it.url == cleanUrl }
        val next = if (exists) {
            current.filterNot { it.url == cleanUrl }
        } else {
            val entry = SavedStreamUrl(
                url = cleanUrl,
                label = defaultLabel,
                savedAtMs = System.currentTimeMillis(),
            )
            (listOf(entry) + current).take(MAX_SAVED_URLS)
        }
        writeLocked(filesDir, next)
        (!exists) to next
    }

    internal fun readForTest(filesDir: File): List<SavedStreamUrl> = synchronized(lock) { readLocked(filesDir) }

    private fun readLocked(filesDir: File): List<SavedStreamUrl> {
        val file = File(filesDir, SAVED_URL_STORE_FILE)
        if (!file.isFile) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("entries") ?: return@runCatching emptyList()
            val result = ArrayList<SavedStreamUrl>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                val url = obj?.optString("url", "")?.trim().orEmpty()
                if (obj != null && url.isNotEmpty()) {
                    result.add(
                        SavedStreamUrl(
                            url = url,
                            label = obj.optString("label", "").trim(),
                            savedAtMs = obj.optLong("savedAtMs", 0L),
                        ),
                    )
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun writeLocked(filesDir: File, list: List<SavedStreamUrl>) {
        val target = File(filesDir, SAVED_URL_STORE_FILE)
        val tmp = File(filesDir, "$SAVED_URL_STORE_FILE.tmp")
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("url", item.url)
                    put("label", item.label)
                    put("savedAtMs", item.savedAtMs)
                },
            )
        }
        val payload = JSONObject().apply {
            put("version", SAVED_URL_STORE_VERSION)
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
