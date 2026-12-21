package app.mpvnova.player

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale

internal data class UserShader(
    val id: String,
    val displayName: String,
    val fileName: String,
    val enabled: Boolean,
    val standalone: Boolean = false,
)

internal data class ShaderImportRequest(
    val uris: List<Uri>,
    val standalone: Boolean = true,
)

internal data class ShaderImportResult(
    val imported: Int,
    val updated: Int = 0,
    val skipped: Int,
    val errors: List<String>,
) {
    val changed: Boolean get() = imported > 0 || updated > 0
}

internal data class ShaderFolderRefreshResult(
    val imported: Int,
    val updated: Int,
    val removed: Int,
    val skipped: Int,
    val foldersScanned: Int,
    val foldersUnavailable: Int,
    val errors: List<String>,
) {
    val changed: Boolean get() = imported > 0 || updated > 0 || removed > 0
}

@Suppress("TooManyFunctions")
internal object UserShaderManager {
    const val PREF_ENABLED = "shader_manager_enabled"
    const val PREF_ENTRIES = "shader_manager_entries"
    const val PREF_FOLDER_URIS = "shader_manager_folder_uris"
    const val DIRECTORY = "shaders/user"
    const val MAX_SHADER_BYTES = 8L * 1024L * 1024L
    const val MAX_TOTAL_SHADER_BYTES = 32L * 1024L * 1024L
    const val MAX_SHADER_COUNT = 64
    private const val SCHEMA = 1
    private const val REMOTE_CONNECT_TIMEOUT_MS = 10_000
    private const val REMOTE_READ_TIMEOUT_MS = 15_000
    private const val HTTP_SUCCESS_MIN = 200
    private const val HTTP_SUCCESS_MAX = 299
    private val extensions = setOf("glsl", "hook", "comp")
    private val lock = Any()
    private var cachedRaw: String? = null
    private var cachedEntries: List<UserShader> = emptyList()
    private var cacheInitialized = false

    fun isEnabled(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(PREF_ENABLED, enabled)
            .apply()
    }

    fun shaders(context: Context): List<UserShader> = synchronized(lock) {
        load(context)
    }

    fun shaderUrisInDirectory(directory: File): List<Uri> =
        runCatching { scanShaderDirectory(directory) }.getOrDefault(emptyList())

    private fun scanShaderDirectory(directory: File): List<Uri> {
        if (!directory.isDirectory || !directory.canRead()) {
            throw IOException("Could not read shader folder")
        }
        val children = directory.listFiles() ?: throw IOException("Could not read shader folder")
        return children
            .asSequence()
            .filter { file ->
                file.isFile && file.extension.lowercase(Locale.ROOT) in extensions
            }
            .map { file -> file to file.name.lowercase(Locale.ROOT) }
            .sortedBy { it.second }
            .map { (file, _) -> Uri.fromFile(file) }
            .toList()
    }

    fun rememberFolder(context: Context, treeUri: Uri) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val folders = prefs.getStringSet(PREF_FOLDER_URIS, emptySet()).orEmpty().toMutableSet()
        if (folders.add(treeUri.toString())) {
            prefs.edit().putStringSet(PREF_FOLDER_URIS, folders).apply()
        }
    }

    fun hasRememberedFolders(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getStringSet(PREF_FOLDER_URIS, emptySet())
            .orEmpty()
            .isNotEmpty()

    fun refreshFolders(context: Context): ShaderFolderRefreshResult {
        val folders = PreferenceManager.getDefaultSharedPreferences(context)
            .getStringSet(PREF_FOLDER_URIS, emptySet())
            .orEmpty()
            .sorted()
            .mapNotNull { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
        val uris = mutableListOf<Uri>()
        val errors = mutableListOf<String>()
        var scanned = 0
        var unavailable = 0
        folders.forEach { folder ->
            runCatching {
                if (folder.scheme.equals("file", ignoreCase = true)) {
                    val path = requireNotNull(folder.path) { "Shader folder path is unavailable" }
                    scanShaderDirectory(File(path))
                } else {
                    queryShaderUrisInTree(context, folder)
                }
            }
                .onSuccess { found ->
                    scanned++
                    uris += found
                }
                .onFailure { error ->
                    unavailable++
                    errors += error.message ?: folder.toString()
                }
        }
        val synced = UserShaderSync.sync(
            context = context,
            uris = uris,
            standalone = false,
            pruneMissing = scanned > 0 && unavailable == 0,
        )
        return ShaderFolderRefreshResult(
            imported = synced.imported,
            updated = synced.updated,
            removed = synced.removed,
            skipped = synced.skipped,
            foldersScanned = scanned,
            foldersUnavailable = unavailable,
            errors = (errors + synced.errors).distinct(),
        )
    }

    private fun queryShaderUrisInTree(context: Context, treeUri: Uri): List<Uri> {
        val parentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val found = mutableListOf<Pair<String, Uri>>()
        val cursor = context.contentResolver.query(childrenUri, columns, null, null, null)
            ?: throw IOException("Could not read shader folder")
        cursor.use {
            val idColumn = cursor.getColumnIndexOrThrow(columns[0])
            val nameColumn = cursor.getColumnIndexOrThrow(columns[1])
            val mimeColumn = cursor.getColumnIndexOrThrow(columns[2])
            while (cursor.moveToNext()) {
                val mimeType = cursor.getString(mimeColumn)
                val displayName = cursor.getString(nameColumn).orEmpty()
                val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (mimeType != DocumentsContract.Document.MIME_TYPE_DIR && extension in extensions) {
                    found += displayName.lowercase(Locale.ROOT) to
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(idColumn))
                }
            }
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    fun normalize(context: Context) = synchronized(lock) {
        save(context, load(context))
    }

    fun invalidateCache() = synchronized(lock) {
        cacheInitialized = false
        cachedRaw = null
        cachedEntries = emptyList()
    }

    fun metadataFileNames(raw: String?): Set<String>? {
        if (raw == null) return emptySet()
        return runCatching {
            val json = JSONObject(raw)
            if (json.optInt("schema", -1) != SCHEMA) return@runCatching null
            val entries = json.optJSONArray("entries") ?: JSONArray()
            if (entries.length() > MAX_SHADER_COUNT) return@runCatching null
            val ids = HashSet<String>()
            val files = LinkedHashSet<String>()
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: return@runCatching null
                val id = entry.optString("id")
                val fileName = entry.optString("fileName")
                val validId = id.isNotBlank() && ids.add(id)
                val validFile = isSafeFileName(fileName) && files.add(fileName)
                if (!validId || !validFile) {
                    return@runCatching null
                }
            }
            files
        }.getOrNull()
    }

    fun markEntriesStandalone(raw: String): String = runCatching {
        val json = JSONObject(raw)
        if (json.optInt("schema", -1) != SCHEMA) return@runCatching raw
        val entries = json.optJSONArray("entries") ?: return@runCatching raw
        for (index in 0 until entries.length()) {
            entries.optJSONObject(index)?.put("standalone", true)
        }
        json.toString()
    }.getOrDefault(raw)

    fun enabledPaths(context: Context): List<String> = synchronized(lock) {
        if (!isEnabled(context)) return@synchronized emptyList()
        val enabled = load(context).filter { it.enabled }
        if (enabled.isEmpty()) return@synchronized emptyList()
        val root = directory(context)
        enabled.mapNotNull { shader ->
            File(root, shader.fileName).takeIf { it.isFile }?.absolutePath
        }
    }

    fun setShaderEnabled(context: Context, id: String, enabled: Boolean) = synchronized(lock) {
        update(context) { entries ->
            entries.map { shader ->
                if (shader.id == id) shader.copy(enabled = enabled) else shader
            }
        }
    }

    fun move(context: Context, id: String, offset: Int) = synchronized(lock) {
        update(context) { entries ->
            val from = entries.indexOfFirst { it.id == id }
            if (from < 0) return@update entries
            val to = (from + offset).coerceIn(0, entries.lastIndex)
            if (from == to) return@update entries
            entries.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    fun disableAll(context: Context) = synchronized(lock) {
        update(context) { entries -> entries.map { it.copy(enabled = false) } }
    }

    fun remove(context: Context, id: String) = synchronized(lock) {
        val entries = load(context)
        val removed = entries.firstOrNull { it.id == id } ?: return@synchronized
        File(directory(context), removed.fileName).delete()
        save(context, entries.filterNot { it.id == id })
    }

    @Throws(IOException::class)
    fun import(
        context: Context,
        uris: List<Uri>,
        standalone: Boolean = true,
    ): ShaderImportResult {
        val synced = UserShaderSync.sync(
            context = context,
            uris = uris,
            standalone = standalone,
            pruneMissing = false,
        )
        return ShaderImportResult(
            imported = synced.imported,
            updated = synced.updated,
            skipped = synced.skipped,
            errors = synced.errors,
        )
    }

    internal fun <T> withLock(block: () -> T): T = synchronized(lock, block)

    internal fun snapshotExactEntries(
        context: Context,
        includeStandalone: Boolean,
    ): Set<Pair<String, String>> = synchronized(lock) {
        val entries = load(context)
        val root = directory(context)
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        entries.mapNotNullTo(HashSet(entries.size)) { entry ->
            if (!includeStandalone && entry.standalone) return@mapNotNullTo null
            val hash = shaderHash(root, entry, buffer) ?: return@mapNotNullTo null
            entry.displayName.lowercase(Locale.ROOT) to hash
        }
    }

    internal fun loadLocked(context: Context): List<UserShader> = load(context)

    internal fun saveLocked(context: Context, entries: List<UserShader>, sync: Boolean) {
        save(context, entries, sync)
    }

    internal fun isSupportedExtension(extension: String): Boolean = extension in extensions

    internal fun shaderSize(root: File, shader: UserShader): Long =
        File(root, shader.fileName).takeIf { it.isFile }?.length() ?: 0L

    fun validateManagedFile(file: File): Boolean {
        val validFile = file.isFile && file.length() in 1..MAX_SHADER_BYTES
        val validExtension = file.extension.lowercase(Locale.ROOT) in extensions
        return validFile && validExtension &&
            runCatching { validateText(file.readBytes(), file.name) }.isSuccess
    }

    fun directory(context: Context): File = File(context.filesDir, DIRECTORY).apply {
        if (!isDirectory) mkdirs()
    }

    private fun update(context: Context, transform: (List<UserShader>) -> List<UserShader>) {
        save(context, transform(load(context)))
    }

    private fun load(context: Context): List<UserShader> {
        val raw = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(PREF_ENTRIES, null)
        return when {
            cacheInitialized && raw == cachedRaw -> cachedEntries
            raw == null -> emptyList<UserShader>().also { entries ->
                cachedRaw = null
                cachedEntries = entries
                cacheInitialized = true
            }
            else -> {
                val root = directory(context)
                val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: root
                val result = runCatching {
                    val json = JSONObject(raw)
                    if (json.optInt("schema", -1) != SCHEMA) return@runCatching emptyList()
                    val array = json.optJSONArray("entries") ?: JSONArray()
                    buildList {
                        for (index in 0 until array.length()) {
                            parseEntry(root, canonicalRoot, array.optJSONObject(index))?.let(::add)
                        }
                    }
                }.getOrDefault(emptyList())
                result.distinctBy { it.id }.also { entries ->
                    cachedRaw = raw
                    cachedEntries = entries
                    cacheInitialized = true
                }
            }
        }
    }

    private fun save(context: Context, entries: List<UserShader>, sync: Boolean = false) {
        val array = JSONArray()
        entries.forEach { shader ->
            array.put(
                JSONObject()
                    .put("id", shader.id)
                    .put("displayName", shader.displayName)
                    .put("fileName", shader.fileName)
                    .put("enabled", shader.enabled)
                    .apply { if (shader.standalone) put("standalone", true) }
            )
        }
        val raw = JSONObject().put("schema", SCHEMA).put("entries", array).toString()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (raw != prefs.getString(PREF_ENTRIES, null)) {
            val editor = prefs.edit().putString(PREF_ENTRIES, raw)
            if (sync) {
                if (!editor.commit()) {
                    throw IOException("Could not save shader list")
                }
            } else {
                editor.apply()
            }
        }
        cachedRaw = raw
        cachedEntries = entries.toList()
        cacheInitialized = true
    }

    internal fun shaderHash(root: File, shader: UserShader, buffer: ByteArray): String? =
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            File(root, shader.fileName).inputStream().use { input ->
                var read = input.read(buffer)
                while (read >= 0) {
                    digest.update(buffer, 0, read)
                    read = input.read(buffer)
                }
            }
            digest.digest().toHexString()
        }.getOrNull()

    internal fun readShader(context: Context, uri: Uri): ByteArray {
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "file" -> {
                val path = uri.path ?: throw IOException(
                    context.getString(R.string.shader_import_open_failed)
                )
                File(path).inputStream().use { readShader(context, it) }
            }
            "http", "https" -> readRemoteShader(context, uri)
            else -> {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw IOException(context.getString(R.string.shader_import_open_failed))
                stream.use { readShader(context, it) }
            }
        }
    }

    private fun readRemoteShader(context: Context, uri: Uri): ByteArray {
        val connection = URL(uri.toString()).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = REMOTE_CONNECT_TIMEOUT_MS
            connection.readTimeout = REMOTE_READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "mpvNova")
            val responseCode = connection.responseCode
            if (responseCode !in HTTP_SUCCESS_MIN..HTTP_SUCCESS_MAX) {
                throw IOException("HTTP $responseCode")
            }
            connection.inputStream.use { readShader(context, it) }
        } finally {
            connection.disconnect()
        }
    }

    private fun readShader(context: Context, input: InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            requireImportSize(context, total, complete = false)
            output.write(buffer, 0, read)
        }
        requireImportSize(context, total, complete = true)
        return output.toByteArray()
    }

    private fun requireImportSize(context: Context, size: Long, complete: Boolean) {
        if (size > MAX_SHADER_BYTES) {
            throw IOException(context.getString(R.string.shader_import_too_large))
        }
        if (complete && size == 0L) {
            throw IOException(context.getString(R.string.shader_import_empty))
        }
    }

    internal fun validateText(bytes: ByteArray, name: String) {
        if (bytes.any { it == 0.toByte() }) throw IOException("$name is not a text shader")
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
    }

    internal fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, ".${target.name}.import")
        try {
            temporary.outputStream().use { it.write(bytes) }
        } catch (error: IOException) {
            temporary.delete()
            throw error
        }
        if (target.exists()) target.delete()
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("Could not store shader")
        }
    }

    internal fun displayName(context: Context, uri: Uri): String? {
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        return when (scheme) {
            "file" -> uri.path?.let(::File)?.name
            "http", "https" -> uri.lastPathSegment?.let(Uri::decode)?.substringBefore('?')
            else -> contentDisplayName(context, uri) ?: uri.lastPathSegment
        }
    }

    private fun contentDisplayName(context: Context, uri: Uri): String? {
        var name: String? = null
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0)
        }
        return name
    }

    private fun isSafeManagedFile(canonicalRoot: File, file: File, fileName: String): Boolean =
        isSafeFileName(fileName) &&
            file.canonicalFile.parentFile == canonicalRoot

    private fun parseEntry(root: File, canonicalRoot: File, item: JSONObject?): UserShader? {
        return item?.let { entry ->
            val id = entry.optString("id")
            val displayName = entry.optString("displayName")
            val fileName = entry.optString("fileName")
            val file = File(root, fileName)
            if (id.isBlank() || !isSafeManagedFile(canonicalRoot, file, fileName) || !file.isFile) {
                null
            } else {
                UserShader(
                    id = id,
                    displayName = displayName,
                    fileName = fileName,
                    enabled = entry.optBoolean("enabled", false),
                    standalone = entry.optBoolean("standalone", false),
                )
            }
        }
    }

    private fun isSafeFileName(fileName: String): Boolean =
        fileName.isNotBlank() &&
            fileName == File(fileName).name &&
            File(fileName).extension.lowercase(Locale.ROOT) in extensions

    internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).toHexString()

    internal const val MAX_DISPLAY_NAME_LENGTH = 160
}
