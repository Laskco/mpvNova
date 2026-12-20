package app.mpvnova.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.preference.PreferenceManager
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkServerStore
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

const val EXTRA_RECENT_ORIGIN = "app.mpvnova.player.extra.RECENT_ORIGIN"
const val EXTRA_RECENT_SOURCE_LABEL = "app.mpvnova.player.extra.RECENT_SOURCE_LABEL"
const val EXTRA_RECENT_DISPLAY_TITLE = "app.mpvnova.player.extra.RECENT_DISPLAY_TITLE"
const val EXTRA_RECENT_LAUNCH_TARGET = "app.mpvnova.player.extra.RECENT_LAUNCH_TARGET"

private const val RECENT_HISTORY_VERSION = 1
private const val RECENT_HISTORY_FILE = "recent_history.json"
private const val WATCH_LATER_DIR = "watch_later"
private const val PREF_SAVE_POSITION = "save_position"
private const val PERCENT_MAX = 100
private const val MILLIS_PER_SEC_LONG = 1_000L
private const val MILLIS_PER_SEC_DOUBLE = 1_000.0
private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private const val HEX_CHARS = "0123456789abcdef"
private const val MAX_WATCH_LATER_BYTES = 1024L * 1024L
private const val WATCH_LATER_CACHE_CAP = 128
private const val SCHEME_DELIMITER = "://"
private val WATCH_LATER_KEY_REGEX = Regex("[0-9a-f]{32}")
private val NETWORK_SCHEMES = setOf(
    "http", "https", "rtsp", "rtmp", "rtmps", "rtp", "mms", "mmst", "mmsh", "tcp", "udp", "ftp", "smb",
)
private val KNOWN_MEDIA_EXTENSIONS = setOf(
    "mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "flv", "wmv", "mpg", "mpeg",
    "mp3", "flac", "aac", "ogg", "opus", "wav", "m4a",
)

object RecentHistoryStore {
    const val MAX_RECENT_ENTRIES = 50
    const val MIN_RESUME_POSITION_MS = 5_000L
    const val UNKNOWN_TIME_TEXT = "--:--"

    private val lock = Any()
    private var cachedDir: File? = null
    private var cachedFileMtime: Long = -1L
    private var cachedFileLength: Long = -1L
    private var cachedEntries: List<RecentHistoryItem>? = null
    private val watchLaterStartCache = LinkedHashMap<String, CachedWatchLaterStart>(
        WATCH_LATER_CACHE_CAP,
        0.75f,
        true,
    )
    internal val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-recent-history").apply { isDaemon = true }
    }
    internal val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private data class CachedWatchLaterStart(
        val lastModified: Long,
        val length: Long,
        val startSeconds: Double?,
    )

    fun loadAll(context: Context, reconcileWatchLater: Boolean = true): List<RecentHistoryItem> {
        val savePositionEnabled = reconcileWatchLater &&
            PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_SAVE_POSITION, true)
        return loadAll(context.filesDir, savePositionEnabled)
    }

    fun loadAll(filesDir: File, savePositionEnabled: Boolean = true): List<RecentHistoryItem> = synchronized(lock) {
        val entries = readEntriesLocked(filesDir)
        if (!savePositionEnabled) return@synchronized entries
        entries.map { item ->
            reconcileWatchLaterPosition(filesDir, item, true)
        }
    }

    fun loadAllAsync(
        context: Context,
        reconcileWatchLater: Boolean = true,
        onResult: (List<RecentHistoryItem>) -> Unit,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val items = loadAll(appContext, reconcileWatchLater)
            mainHandler.post { onResult(items) }
        }
    }

    fun upsert(
        context: Context,
        item: RecentHistoryItem,
        preserveExistingPositionIfZero: Boolean = false,
    ) {
        upsert(context.filesDir, item, preserveExistingPositionIfZero)
    }

    fun upsert(
        filesDir: File,
        item: RecentHistoryItem,
        preserveExistingPositionIfZero: Boolean = false,
    ): Unit = synchronized(lock) {
        val current = readEntriesLocked(filesDir)
        val existing = current.firstOrNull { it.id == item.id }
        val resolvedPositionMs = if (preserveExistingPositionIfZero && item.positionMs <= 0L && existing != null) {
            existing.positionMs
        } else {
            item.positionMs.coerceAtLeast(0L)
        }
        val normalized = item.copy(
            positionMs = resolvedPositionMs,
            durationMs = item.durationMs.coerceAtLeast(0L),
        )
        val updated = buildList {
            add(normalized)
            current.filterTo(this) { it.id != normalized.id }
        }
            .sortedByDescending { it.lastPlayedAtMs }
            .take(MAX_RECENT_ENTRIES)
        writeEntriesLocked(filesDir, updated)
    }

    fun upsertAsync(
        context: Context,
        item: RecentHistoryItem,
        preserveExistingPositionIfZero: Boolean = false,
        onComplete: (() -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            upsert(appContext, item, preserveExistingPositionIfZero)
            if (onComplete != null) {
                mainHandler.post { onComplete() }
            }
        }
    }

    fun remove(context: Context, id: String): List<RecentHistoryItem> {
        val (removed, remaining) = removeWithRemovedLocked(context.filesDir, id)
        clearNetworkResumeKeys(context, removed)
        return remaining
    }

    fun remove(filesDir: File, id: String): List<RecentHistoryItem> =
        removeWithRemovedLocked(filesDir, id).second

    private fun removeWithRemovedLocked(
        filesDir: File,
        id: String,
    ): Pair<List<RecentHistoryItem>, List<RecentHistoryItem>> = synchronized(lock) {
        val current = readEntriesLocked(filesDir)
        val removed = current.filter { it.id == id }
        val remaining = current.filterNot { it.id == id }
        writeEntriesLocked(filesDir, remaining)
        removed.forEach { deleteWatchLaterFile(filesDir, it.watchLaterKey) }
        removed to remaining
    }

    fun removeAsync(
        context: Context,
        id: String,
        clearWatchProgress: Boolean = false,
        onResult: ((List<RecentHistoryItem>) -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val (removed, remaining) = removeWithRemovedLocked(appContext.filesDir, id)
            clearNetworkResumeKeys(appContext, removed)
            if (clearWatchProgress && removed.isNotEmpty()) {
                WatchedStatusStore.clearInProgressAsync(appContext, removed)
            }
            if (onResult != null) {
                mainHandler.post { onResult(remaining) }
            }
        }
    }

    fun clearAll(context: Context) {
        val removed = clearAllReturningRemovedLocked(context.filesDir)
        clearNetworkResumeKeys(context, removed)
    }

    fun clearAll(filesDir: File) {
        clearAllReturningRemovedLocked(filesDir)
    }

    private fun clearAllReturningRemovedLocked(filesDir: File): List<RecentHistoryItem> = synchronized(lock) {
        val current = readEntriesLocked(filesDir)
        current.forEach { deleteWatchLaterFile(filesDir, it.watchLaterKey) }
        writeEntriesLocked(filesDir, emptyList())
        current
    }

    internal object LocalProgress {
        fun reset(context: Context, file: File) {
            val paths = buildSet {
                add(file.path)
                add(file.absolutePath)
                runCatching { file.canonicalPath }.getOrNull()?.let(::add)
            }
            val keys = paths.mapNotNull(WatchedStatusStore::keyForLocalPath).toSet()
            val filesDir = context.filesDir
            synchronized(lock) {
                if (keys.isNotEmpty()) {
                    val items = readEntriesLocked(filesDir)
                    val matches = items.filter { WatchedStatusStore.keyForRecentItem(it) in keys }
                    if (matches.isNotEmpty()) {
                        val updated = items.map {
                            if (it in matches) it.copy(positionMs = 0L, watchLaterKey = null) else it
                        }
                        writeEntriesLocked(filesDir, updated)
                        matches.forEach { deleteWatchLaterFile(filesDir, it.watchLaterKey) }
                    }
                }
                // A watch-later file can outlive an item evicted from Recents.
                paths.forEach { path -> deleteWatchLaterFile(filesDir, watchLaterKeyForPath(path)) }
            }
        }
    }

    internal object NetworkProgress {
        fun reset(context: Context, serverId: String, path: String) {
            val key = WatchedStatusStore.keyForNetworkFile(serverId, path)
            synchronized(lock) {
                val filesDir = context.filesDir
                val items = readEntriesLocked(filesDir)
                val matches = items.filter { WatchedStatusStore.keyForRecentItem(it) == key }
                if (matches.isNotEmpty()) {
                    val updated = items.map {
                        if (it in matches) it.copy(positionMs = 0L, watchLaterKey = null) else it
                    }
                    writeEntriesLocked(filesDir, updated)
                    matches.forEach { deleteWatchLaterFile(filesDir, it.watchLaterKey) }
                }
            }
            // A resume key can outlive an item evicted from Recents.
            clearResumeHashes(context, setOf(NetworkModels.stableStreamHash(serverId, path)))
        }

        fun clearResumeHashes(context: Context, hashes: Set<String>) {
            if (hashes.isEmpty()) return
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val matchingKeys = prefs.all.keys.filter { key ->
                if (!key.startsWith("resume:")) return@filter false
                val hashPart = key.removePrefix("resume:").substringBefore(':')
                hashPart in hashes
            }
            if (matchingKeys.isEmpty()) return
            val editor = prefs.edit()
            matchingKeys.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private fun clearNetworkResumeKeys(context: Context, items: List<RecentHistoryItem>) {
        val hashes = items.mapNotNull { item ->
            if (item.origin != RecentOrigin.NETWORK && !NetworkModels.isNetworkRef(item.launchTarget)) {
                return@mapNotNull null
            }
            val ref = NetworkModels.parseNetworkRef(item.launchTarget) ?: return@mapNotNull null
            NetworkModels.stableStreamHash(ref.serverId, ref.path)
        }.toSet()
        NetworkProgress.clearResumeHashes(context, hashes)
    }

    fun clearAllAsync(
        context: Context,
        clearWatchProgress: Boolean = false,
        onComplete: (() -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val removed = clearAllReturningRemovedLocked(appContext.filesDir)
            clearNetworkResumeKeys(appContext, removed)
            if (clearWatchProgress && removed.isNotEmpty()) {
                WatchedStatusStore.clearInProgressAsync(appContext, removed)
            }
            if (onComplete != null) {
                mainHandler.post { onComplete() }
            }
        }
    }

    fun verifyTargetPlayable(context: Context, item: RecentHistoryItem): Boolean {
        if (item.origin == RecentOrigin.OPEN_URL) return true
        val target = item.launchTarget.trim()
        if (target.isEmpty()) return false
        if (item.origin == RecentOrigin.NETWORK || NetworkModels.isNetworkRef(target)) {
            val ref = NetworkModels.parseNetworkRef(target) ?: return false
            return NetworkServerStore.findById(context, ref.serverId) != null
        }
        return when {
            target.startsWith("content://") -> isContentUriReadable(context, Uri.parse(target))
            target.startsWith("file://") -> isLocalFileReadable(Uri.parse(target).path)
            SCHEME_DELIMITER in target -> true
            else -> isLocalFileReadable(target)
        }
    }

    fun watchLaterKeyForPath(mpvPath: String?): String? {
        val raw = mpvPath?.takeIf { it.isNotEmpty() } ?: return null
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and BYTE_MASK
                append(HEX_CHARS[value ushr HIGH_NIBBLE_SHIFT])
                append(HEX_CHARS[value and LOW_NIBBLE_MASK])
            }
        }
    }

    fun progressPercent(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L || positionMs <= 0L) return 0
        return ((positionMs * PERCENT_MAX) / durationMs).toInt().coerceIn(1, PERCENT_MAX)
    }

    fun formatTimeRange(positionMs: Long, durationMs: Long): String {
        if (durationMs <= 0L) return UNKNOWN_TIME_TEXT
        val safePosSec = (positionMs.coerceAtLeast(0L) / MILLIS_PER_SEC_LONG).toInt()
        val safeDurSec = (durationMs / MILLIS_PER_SEC_LONG).toInt()
        return "${Utils.prettyTime(safePosSec)} / ${Utils.prettyTime(safeDurSec)}"
    }

    private fun readEntriesLocked(filesDir: File): List<RecentHistoryItem> {
        val file = File(filesDir, RECENT_HISTORY_FILE)
        if (!file.isFile) {
            updateEntriesCacheLocked(filesDir, exists = false, mtime = 0L, length = 0L, entries = emptyList())
            return emptyList()
        }
        val mtime = file.lastModified()
        val length = file.length()
        val cached = cachedEntries
        if (cached != null && cachedDir == filesDir && cachedFileMtime == mtime && cachedFileLength == length) {
            return cached
        }
        val loaded = runCatching {
            val content = file.readText(Charsets.UTF_8)
            RecentHistoryJsonCodec.decode(content)
                .distinctBy { it.id }
                .sortedByDescending { it.lastPlayedAtMs }
                .take(MAX_RECENT_ENTRIES)
        }.getOrDefault(emptyList())
        updateEntriesCacheLocked(filesDir, exists = true, mtime = mtime, length = length, entries = loaded)
        return loaded
    }

    private fun writeEntriesLocked(filesDir: File, items: List<RecentHistoryItem>) {
        if (!filesDir.exists() && !filesDir.mkdirs()) {
            throw IOException("Could not create files directory ${filesDir.path}")
        }
        val target = File(filesDir, RECENT_HISTORY_FILE)
        val temporary = File.createTempFile(".recent_history-", ".tmp", filesDir)
        try {
            temporary.writeText(RecentHistoryJsonCodec.encode(items), Charsets.UTF_8)
            replaceFileAtomically(temporary, target)
            updateEntriesCacheLocked(
                filesDir = filesDir,
                exists = target.isFile,
                mtime = target.lastModified(),
                length = target.length(),
                entries = items,
            )
        } finally {
            temporary.delete()
        }
    }

    private fun updateEntriesCacheLocked(
        filesDir: File,
        exists: Boolean,
        mtime: Long,
        length: Long,
        entries: List<RecentHistoryItem>,
    ) {
        cachedDir = filesDir
        cachedFileMtime = if (exists) mtime else -1L
        cachedFileLength = if (exists) length else -1L
        cachedEntries = entries
    }

    private fun replaceFileAtomically(temporary: File, target: File) {
        if (temporary.renameTo(target)) return
        if (target.exists() && !target.delete()) {
            throw IOException("Could not replace ${target.path}")
        }
        if (!temporary.renameTo(target)) {
            throw IOException("Could not move ${temporary.path} to ${target.path}")
        }
    }

    private fun reconcileWatchLaterPosition(
        filesDir: File,
        item: RecentHistoryItem,
        savePositionEnabled: Boolean,
    ): RecentHistoryItem {
        if (!savePositionEnabled || item.positionMs <= 0L) return item
        val watchLaterFile = watchLaterFile(filesDir, item.watchLaterKey) ?: return item
        if (!watchLaterFile.isFile) {
            watchLaterStartCache.remove(watchLaterFile.path)
            return item
        }
        val fileLength = watchLaterFile.length()
        if (fileLength > MAX_WATCH_LATER_BYTES) return item
        val mtime = watchLaterFile.lastModified()
        val cached = watchLaterStartCache[watchLaterFile.path]
        val startSec = if (cached != null && cached.lastModified == mtime && cached.length == fileLength) {
            cached.startSeconds
        } else {
            val parsed = runCatching { parseWatchLaterStartSeconds(watchLaterFile) }.getOrNull()
            if (watchLaterStartCache.size >= WATCH_LATER_CACHE_CAP) {
                watchLaterStartCache.keys.firstOrNull()?.let(watchLaterStartCache::remove)
            }
            watchLaterStartCache[watchLaterFile.path] = CachedWatchLaterStart(mtime, fileLength, parsed)
            parsed
        } ?: return item
        val startMs = (startSec * MILLIS_PER_SEC_DOUBLE).toLong().coerceAtLeast(0L)
        if (startMs <= 0L) return item
        val boundedMs = if (item.durationMs > 0L) startMs.coerceAtMost(item.durationMs) else startMs
        return item.copy(positionMs = boundedMs)
    }

    private fun parseWatchLaterStartSeconds(file: File): Double? {
        file.bufferedReader(Charsets.ISO_8859_1).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val trimmed = line.trim().removePrefix("--")
                if (trimmed.startsWith("start=")) {
                    val value = trimmed.substringAfter('=').trim().toDoubleOrNull()
                    if (value != null && value.isFinite() && value >= 0.0) {
                        return value
                    }
                }
                line = reader.readLine()
            }
        }
        return null
    }

    private fun deleteWatchLaterFile(filesDir: File, watchLaterKey: String?) {
        watchLaterFile(filesDir, watchLaterKey)?.let { file ->
            watchLaterStartCache.remove(file.path)
            if (file.isFile) file.delete()
        }
    }

    private fun watchLaterFile(filesDir: File, watchLaterKey: String?): File? {
        val key = watchLaterKey?.lowercase(Locale.ROOT) ?: return null
        if (!WATCH_LATER_KEY_REGEX.matches(key)) return null
        return File(File(filesDir, WATCH_LATER_DIR), key)
    }

    private fun isLocalFileReadable(path: String?): Boolean {
        val targetPath = path?.takeIf { it.isNotBlank() } ?: return false
        return File(targetPath).exists()
    }

    private fun isContentUriReadable(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
    } catch (_: FileNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

enum class RecentOrigin(val wireValue: String) {
    STORAGE("storage"),
    NETWORK("network"),
    OPEN_URL("open_url");

    companion object {
        fun fromWireValue(value: String?): RecentOrigin? =
            entries.firstOrNull { it.wireValue == value }
    }
}

data class RecentHistoryItem(
    val id: String,
    val origin: RecentOrigin,
    val launchTarget: String,
    val title: String,
    val sourceLabel: String,
    val containerTag: String,
    val positionMs: Long,
    val durationMs: Long,
    val lastPlayedAtMs: Long,
    val watchLaterKey: String?,
)

internal fun verifyRecentTargetPlayableAsync(
    context: Context,
    item: RecentHistoryItem,
    onResult: (Boolean) -> Unit,
) {
    val appContext = context.applicationContext
    RecentHistoryStore.ioExecutor.execute {
        val playable = RecentHistoryStore.verifyTargetPlayable(appContext, item)
        RecentHistoryStore.mainHandler.post { onResult(playable) }
    }
}

internal fun recentContainerTag(origin: RecentOrigin, target: String): String {
    val cleanTarget = target.substringBefore('?').substringBefore('#')
    val ext = cleanTarget.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when {
        ext == "m3u8" || ext == "m3u" -> "HLS"
        ext == "mpd" -> "DASH"
        ext in KNOWN_MEDIA_EXTENSIONS -> ext.uppercase(Locale.ROOT)
        origin == RecentOrigin.OPEN_URL || isNetworkTarget(target) -> "STREAM"
        else -> "MEDIA"
    }
}

internal fun recentDefaultSourceLabel(origin: RecentOrigin, target: String): String = when (origin) {
    RecentOrigin.STORAGE -> File(target).parentFile?.name?.takeIf { it.isNotBlank() } ?: "Storage"
    RecentOrigin.NETWORK -> "Network"
    RecentOrigin.OPEN_URL -> runCatching { Uri.parse(target).host }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: "Open URL"
}

private fun isNetworkTarget(target: String): Boolean {
    val scheme = target.substringBefore(SCHEME_DELIMITER, "").lowercase(Locale.ROOT)
    return scheme in NETWORK_SCHEMES
}

private object RecentHistoryJsonCodec {
    private const val UNICODE_ESCAPE_LEN = 4
    private const val HEX_RADIX = 16
    private const val CONTROL_CHAR_LIMIT = 0x20

    fun encode(items: List<RecentHistoryItem>): String = buildString {
        append("{\"version\":")
        append(RECENT_HISTORY_VERSION)
        append(",\"items\":[")
        items.forEachIndexed { index, item ->
            if (index > 0) append(',')
            appendItem(item)
        }
        append("]}")
    }

    fun decode(raw: String): List<RecentHistoryItem> {
        val root = JsonParser(raw).parseObject()
        val version = root.longValue("version")?.toInt()
        require(version == RECENT_HISTORY_VERSION) { "Unsupported recent history version" }
        val rawItems = root["items"] as? List<*> ?: return emptyList()
        return rawItems.mapNotNull { entry ->
            val obj = entry as? Map<*, *> ?: return@mapNotNull null
            itemFromMap(obj)
        }
    }

    private fun itemFromMap(obj: Map<*, *>): RecentHistoryItem? {
        val id = obj.stringValue("id")?.takeIf { it.isNotBlank() } ?: return null
        val origin = RecentOrigin.fromWireValue(obj.stringValue("origin")) ?: return null
        val launchTarget = obj.stringValue("launchTarget")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.stringValue("title")?.takeIf { it.isNotBlank() } ?: return null
        val sourceLabel = obj.stringValue("sourceLabel").orEmpty()
        val containerTag = obj.stringValue("containerTag").orEmpty()
        val positionMs = (obj.longValue("positionMs") ?: 0L).coerceAtLeast(0L)
        val durationMs = (obj.longValue("durationMs") ?: 0L).coerceAtLeast(0L)
        val lastPlayedAtMs = obj.longValue("lastPlayedAtMs") ?: 0L
        return RecentHistoryItem(
            id = id,
            origin = origin,
            launchTarget = launchTarget,
            title = title,
            sourceLabel = sourceLabel,
            containerTag = containerTag,
            positionMs = positionMs,
            durationMs = durationMs,
            lastPlayedAtMs = lastPlayedAtMs,
            watchLaterKey = obj.stringValue("watchLaterKey"),
        )
    }

    private fun StringBuilder.appendItem(item: RecentHistoryItem) {
        append('{')
        appendField("id", item.id, first = true)
        appendField("origin", item.origin.wireValue)
        appendField("launchTarget", item.launchTarget)
        appendField("title", item.title)
        appendField("sourceLabel", item.sourceLabel)
        appendField("containerTag", item.containerTag)
        appendLongField("positionMs", item.positionMs)
        appendLongField("durationMs", item.durationMs)
        appendLongField("lastPlayedAtMs", item.lastPlayedAtMs)
        appendOptionalField("watchLaterKey", item.watchLaterKey)
        append('}')
    }

    private fun StringBuilder.appendField(key: String, value: String, first: Boolean = false) {
        if (!first) append(',')
        appendJsonString(key)
        append(':')
        appendJsonString(value)
    }

    private fun StringBuilder.appendOptionalField(key: String, value: String?) {
        append(',')
        appendJsonString(key)
        append(':')
        if (value == null) append("null") else appendJsonString(value)
    }

    private fun StringBuilder.appendLongField(key: String, value: Long) {
        append(',')
        appendJsonString(key)
        append(':')
        append(value)
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < CONTROL_CHAR_LIMIT) {
                    append("\\u")
                    append(ch.code.toString(HEX_RADIX).padStart(UNICODE_ESCAPE_LEN, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun Map<*, *>.stringValue(key: String): String? = this[key] as? String

    private fun Map<*, *>.longValue(key: String): Long? = (this[key] as? Number)?.toLong()

    private class JsonParser(private val source: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?> {
            skipWhitespace()
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                map[key] = parseValue()
                skipWhitespace()
                when (nextChar()) {
                    ',' -> Unit
                    '}' -> return map
                    else -> throw IllegalArgumentException("Expected ',' or '}' in JSON object")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (nextChar()) {
                    ',' -> Unit
                    ']' -> return list
                    else -> throw IllegalArgumentException("Expected ',' or ']' in JSON array")
                }
            }
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            return when (val ch = peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseLong()
                else -> throw IllegalArgumentException("Unexpected JSON char '$ch' at $pos")
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < source.length) {
                val ch = source[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') sb.append(parseEscape()) else sb.append(ch)
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseEscape(): Char {
            if (pos >= source.length) throw IllegalArgumentException("Unterminated escape")
            return when (val esc = source[pos++]) {
                '"', '\\', '/' -> esc
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> parseUnicodeEscape()
                else -> throw IllegalArgumentException("Invalid JSON escape '\\$esc'")
            }
        }

        private fun parseUnicodeEscape(): Char {
            if (pos + UNICODE_ESCAPE_LEN > source.length) {
                throw IllegalArgumentException("Truncated unicode escape")
            }
            val hex = source.substring(pos, pos + UNICODE_ESCAPE_LEN)
            pos += UNICODE_ESCAPE_LEN
            return hex.toInt(HEX_RADIX).toChar()
        }

        private fun parseLong(): Long {
            val start = pos
            if (source[pos] == '-') pos++
            while (pos < source.length && source[pos].isDigit()) pos++
            return source.substring(start, pos).toLong()
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!source.startsWith(literal, pos)) {
                throw IllegalArgumentException("Expected $literal at $pos")
            }
            pos += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < source.length && source[pos].isWhitespace()) pos++
        }

        private fun peek(): Char {
            if (pos >= source.length) throw IllegalArgumentException("Unexpected end of JSON")
            return source[pos]
        }

        private fun nextChar(): Char {
            if (pos >= source.length) throw IllegalArgumentException("Unexpected end of JSON")
            return source[pos++]
        }

        private fun expect(expected: Char) {
            if (nextChar() != expected) throw IllegalArgumentException("Expected '$expected'")
        }
    }
}
