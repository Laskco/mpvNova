package app.mpvnova.player.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

private const val STORE_TAG = "NetworkServerStore"
private const val SERVERS_FILE_NAME = "network_servers.json"
private const val SERVERS_SCHEMA_VERSION = 1
private const val MAX_PORT = 65_535

object NetworkServerStore {
    private val lock = Any()
    private var legacyMigrated = false
    private var cachedDir: File? = null
    private var cachedFileMtime: Long = -1L
    private var cachedFileLength: Long = -1L
    private var cachedServers: List<NetworkServer>? = null
    // Maps serverId -> (plaintextPassword to encryptedToken) so metadata-only writes skip re-encryption.
    private val cachedPasswordTokens = HashMap<String, Pair<String, String>>()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-network-store").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun invalidateCache() = synchronized(lock) {
        cachedDir = null
        cachedFileMtime = -1L
        cachedFileLength = -1L
        cachedServers = null
        cachedPasswordTokens.clear()
    }

    fun loadAll(context: Context): List<NetworkServer> = synchronized(lock) {
        SshHostKeyStore.init(context)
        migrateLegacyLocked(context)
        readLocked(context.noBackupFilesDir)
    }

    fun loadAll(filesDir: File): List<NetworkServer> = synchronized(lock) {
        readLocked(filesDir)
    }

    fun findById(context: Context, id: String): NetworkServer? = synchronized(lock) {
        SshHostKeyStore.init(context)
        migrateLegacyLocked(context)
        readLocked(context.noBackupFilesDir).firstOrNull { it.id == id }
    }

    fun loadAllAsync(context: Context, onResult: (List<NetworkServer>) -> Unit) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val servers = loadAll(appContext)
            mainHandler.post { onResult(servers) }
        }
    }

    fun upsert(context: Context, server: NetworkServer): List<NetworkServer>? = synchronized(lock) {
        migrateLegacyLocked(context)
        upsertLocked(context.noBackupFilesDir, server)
    }

    fun upsert(filesDir: File, server: NetworkServer): List<NetworkServer>? = synchronized(lock) {
        upsertLocked(filesDir, server)
    }

    private fun upsertLocked(filesDir: File, server: NetworkServer): List<NetworkServer>? {
        val current = readLockedOrNull(filesDir) ?: return null
        val updated = buildList {
            var replaced = false
            current.forEach { existing ->
                if (existing.id == server.id) {
                    add(server)
                    replaced = true
                } else {
                    add(existing)
                }
            }
            if (!replaced) add(server)
        }
        return if (writeLocked(filesDir, updated)) updated else null
    }

    fun upsertAsync(
        context: Context,
        server: NetworkServer,
        onResult: (List<NetworkServer>?) -> Unit = {},
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = upsert(appContext, server)
            mainHandler.post { onResult(updated) }
        }
    }

    fun touchLastUsedAsync(context: Context, serverId: String) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            synchronized(lock) {
                migrateLegacyLocked(appContext)
                val targetDir = appContext.noBackupFilesDir
                val current = readLocked(targetDir)
                val now = System.currentTimeMillis()
                var changed = false
                val updated = current.map { server ->
                    if (server.id == serverId) {
                        changed = true
                        server.copy(lastUsedAtMs = now)
                    } else {
                        server
                    }
                }
                if (changed) writeLocked(targetDir, updated)
            }
        }
    }

    fun remove(context: Context, serverId: String): List<NetworkServer>? = synchronized(lock) {
        migrateLegacyLocked(context)
        removeLocked(context.noBackupFilesDir, serverId)
    }

    fun remove(filesDir: File, serverId: String): List<NetworkServer>? = synchronized(lock) {
        removeLocked(filesDir, serverId)
    }

    private fun removeLocked(filesDir: File, serverId: String): List<NetworkServer>? {
        val current = readLockedOrNull(filesDir) ?: return null
        val remaining = current.filterNot { it.id == serverId }
        return if (writeLocked(filesDir, remaining)) remaining else null
    }

    private fun migrateLegacyLocked(context: Context) {
        if (legacyMigrated) return
        val targetDir = context.noBackupFilesDir
        val targetFile = File(targetDir, SERVERS_FILE_NAME)
        val legacyFile = File(context.filesDir, SERVERS_FILE_NAME)
        if (targetFile.isFile || !legacyFile.isFile) {
            legacyMigrated = true
            return
        }
        try {
            if (!targetDir.exists()) targetDir.mkdirs()
            if (legacyFile.renameTo(targetFile)) {
                legacyMigrated = true
                return
            }
            val tmp = File(targetDir, "$SERVERS_FILE_NAME.migrate.tmp")
            tmp.writeBytes(legacyFile.readBytes())
            if (tmp.renameTo(targetFile)) {
                legacyFile.delete()
                legacyMigrated = true
            } else {
                tmp.delete()
            }
        } catch (e: IOException) {
            Log.w(STORE_TAG, "Failed migrating network servers to no-backup storage", e)
        }
    }

    fun removeAsync(
        context: Context,
        serverId: String,
        onResult: (List<NetworkServer>?) -> Unit = {},
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val remaining = remove(appContext, serverId)
            mainHandler.post { onResult(remaining) }
        }
    }

    fun reorder(context: Context, orderedIds: List<String>): List<NetworkServer>? = synchronized(lock) {
        migrateLegacyLocked(context)
        reorderLocked(context.noBackupFilesDir, orderedIds)
    }

    fun reorder(filesDir: File, orderedIds: List<String>): List<NetworkServer>? = synchronized(lock) {
        reorderLocked(filesDir, orderedIds)
    }

    private fun reorderLocked(filesDir: File, orderedIds: List<String>): List<NetworkServer>? {
        val current = readLockedOrNull(filesDir) ?: return null
        val byId = current.associateBy { it.id }
        val seen = HashSet<String>(current.size)
        val reordered = ArrayList<NetworkServer>(current.size)
        orderedIds.forEach { id ->
            val server = byId[id]
            if (server != null && seen.add(id)) {
                reordered.add(server)
            }
        }
        current.forEach { server ->
            if (seen.add(server.id)) {
                reordered.add(server)
            }
        }
        if (reordered == current) return current
        return if (writeLocked(filesDir, reordered)) reordered else null
    }

    fun reorderAsync(
        context: Context,
        orderedIds: List<String>,
        onResult: (List<NetworkServer>?) -> Unit = {},
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val updated = reorder(appContext, orderedIds)
            mainHandler.post { onResult(updated) }
        }
    }

    private fun readLocked(filesDir: File): List<NetworkServer> =
        readLockedOrNull(filesDir) ?: emptyList()

    private fun readLockedOrNull(filesDir: File): List<NetworkServer>? {
        val file = File(filesDir, SERVERS_FILE_NAME)
        if (!file.isFile) {
            updateCacheLocked(filesDir, exists = false, mtime = 0L, length = 0L, servers = emptyList())
            return emptyList()
        }
        val mtime = file.lastModified()
        val length = file.length()
        val cached = cachedServers
        if (cached != null && cachedDir == filesDir && cachedFileMtime == mtime && cachedFileLength == length) {
            return cached
        }
        return try {
            val raw = file.readText(Charsets.UTF_8)
            val decoded = decodeServers(raw)
            cachedPasswordTokens.clear()
            cachedPasswordTokens.putAll(decoded.passwordTokens)
            if (decoded.needsCredentialMigration) {
                writeLocked(filesDir, decoded.servers)
            } else {
                updateCacheLocked(filesDir, exists = true, mtime = mtime, length = length, servers = decoded.servers)
            }
            decoded.servers
        } catch (e: IOException) {
            Log.w(STORE_TAG, "Failed reading network servers store", e)
            null
        } catch (e: JSONException) {
            Log.w(STORE_TAG, "Failed parsing network servers store", e)
            null
        }
    }

    private fun writeLocked(filesDir: File, servers: List<NetworkServer>): Boolean {
        try {
            if (!filesDir.exists()) filesDir.mkdirs()
            val target = File(filesDir, SERVERS_FILE_NAME)
            val tmp = File(filesDir, "$SERVERS_FILE_NAME.tmp")
            val encoded = encodeServers(servers)
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IOException("Could not replace network server store")
            }
            updateCacheLocked(
                filesDir = filesDir,
                exists = target.isFile,
                mtime = target.lastModified(),
                length = target.length(),
                servers = servers,
            )
            return true
        } catch (e: IOException) {
            invalidateCache()
            Log.w(STORE_TAG, "Failed writing network servers store", e)
            return false
        }
    }

    private fun updateCacheLocked(
        filesDir: File,
        exists: Boolean,
        mtime: Long,
        length: Long,
        servers: List<NetworkServer>,
    ) {
        cachedDir = filesDir
        cachedFileMtime = if (exists) mtime else -1L
        cachedFileLength = if (exists) length else -1L
        // Retry transient Keystore failures on the next read, even if the file is unchanged.
        cachedServers = servers.takeUnless { list -> list.any { it.credentialUnavailable } }
        val activeIds = servers.mapTo(HashSet(servers.size)) { it.id }
        cachedPasswordTokens.keys.retainAll(activeIds)
    }

    private fun encodeServers(servers: List<NetworkServer>): String {
        val array = JSONArray()
        servers.forEach { server ->
            val storedPassword = resolveStoredPasswordLocked(server)
            val obj = JSONObject().apply {
                put("id", server.id)
                put("name", server.name)
                put("protocol", server.protocol.wireValue)
                put("host", server.host)
                if (server.port != null) put("port", server.port)
                put("share", server.share)
                put("basePath", server.basePath)
                put("username", server.username)
                put("password", storedPassword)
                put("domain", server.domain)
                put("guest", server.guest)
                put("useHttps", server.useHttps)
                put("createdAtMs", server.createdAtMs)
                put("lastUsedAtMs", server.lastUsedAtMs)
            }
            array.put(obj)
        }
        return JSONObject()
            .put("version", SERVERS_SCHEMA_VERSION)
            .put("servers", array)
            .toString()
    }

    private fun resolveStoredPasswordLocked(server: NetworkServer): String {
        if (server.credentialUnavailable && server.password.isEmpty()) {
            return cachedPasswordTokens[server.id]?.second
                ?: throw IOException("Cannot preserve unavailable network credential")
        }
        if (server.password.isEmpty()) {
            cachedPasswordTokens.remove(server.id)
            return ""
        }
        val cached = cachedPasswordTokens[server.id]
        if (cached != null && cached.first == server.password && NetworkCredentialCipher.isEncrypted(cached.second)) {
            return cached.second
        }
        val encrypted = NetworkCredentialCipher.encrypt(server.password)
            ?: throw IOException("Cannot securely store network credential")
        cachedPasswordTokens[server.id] = server.password to encrypted
        return encrypted
    }

    private data class DecodedServerList(
        val servers: List<NetworkServer>,
        val needsCredentialMigration: Boolean,
        val passwordTokens: Map<String, Pair<String, String>>,
    )

    private fun decodeServers(raw: String): DecodedServerList {
        val root = JSONObject(raw)
        val array = root.optJSONArray("servers") ?: return DecodedServerList(emptyList(), false, emptyMap())
        val result = ArrayList<NetworkServer>(array.length())
        val tokens = HashMap<String, Pair<String, String>>(array.length())
        var needsMigration = false
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(::decodeServerObject)?.let { decoded ->
                result.add(decoded.server)
                if (decoded.needsReEncryption) needsMigration = true
                if (decoded.encryptedToken != null) {
                    tokens[decoded.server.id] = decoded.server.password to decoded.encryptedToken
                }
            }
        }
        return DecodedServerList(result, needsMigration, tokens)
    }

    private data class DecodedServerEntry(
        val server: NetworkServer,
        val needsReEncryption: Boolean,
        val encryptedToken: String?,
    )

    private fun decodeServerObject(obj: JSONObject): DecodedServerEntry? {
        val host = obj.optString("host").trim()
        val id = obj.optString("id").takeIf { it.isNotBlank() }
        if (host.isEmpty() || id == null) return null
        val portVal = if (obj.has("port") && !obj.isNull("port")) {
            obj.optInt("port", 0).takeIf { it in 1..MAX_PORT }
        } else {
            null
        }
        val storedPassword = obj.optString("password")
        val decrypted = NetworkCredentialCipher.decrypt(storedPassword)
        val server = NetworkServer(
            id = id,
            name = obj.optString("name"),
            protocol = NetworkProtocol.fromWireValue(obj.optString("protocol")),
            host = host,
            port = portVal,
            share = obj.optString("share"),
            basePath = obj.optString("basePath"),
            username = obj.optString("username"),
            password = decrypted?.plaintext.orEmpty(),
            credentialUnavailable = decrypted == null,
            domain = obj.optString("domain"),
            guest = obj.optBoolean("guest", true),
            useHttps = obj.optBoolean("useHttps", false),
            createdAtMs = obj.optLong("createdAtMs", 0L),
            lastUsedAtMs = obj.optLong("lastUsedAtMs", 0L),
        )
        val reusableToken = storedPassword.takeIf(NetworkCredentialCipher::isEncrypted)
        return DecodedServerEntry(server, decrypted?.needsReEncryption == true, reusableToken)
    }
}
