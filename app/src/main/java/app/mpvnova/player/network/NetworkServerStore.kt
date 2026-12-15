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
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-network-store").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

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

    fun upsert(context: Context, server: NetworkServer): List<NetworkServer> = synchronized(lock) {
        migrateLegacyLocked(context)
        upsertLocked(context.noBackupFilesDir, server)
    }

    fun upsert(filesDir: File, server: NetworkServer): List<NetworkServer> = synchronized(lock) {
        upsertLocked(filesDir, server)
    }

    private fun upsertLocked(filesDir: File, server: NetworkServer): List<NetworkServer> {
        val current = readLockedOrNull(filesDir) ?: return emptyList()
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
        writeLocked(filesDir, updated)
        return updated
    }

    fun upsertAsync(
        context: Context,
        server: NetworkServer,
        onResult: (List<NetworkServer>) -> Unit = {},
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

    fun remove(context: Context, serverId: String): List<NetworkServer> = synchronized(lock) {
        migrateLegacyLocked(context)
        removeLocked(context.noBackupFilesDir, serverId)
    }

    fun remove(filesDir: File, serverId: String): List<NetworkServer> = synchronized(lock) {
        removeLocked(filesDir, serverId)
    }

    private fun removeLocked(filesDir: File, serverId: String): List<NetworkServer> {
        val current = readLockedOrNull(filesDir) ?: return emptyList()
        val remaining = current.filterNot { it.id == serverId }
        writeLocked(filesDir, remaining)
        return remaining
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
        onResult: (List<NetworkServer>) -> Unit = {},
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val remaining = remove(appContext, serverId)
            mainHandler.post { onResult(remaining) }
        }
    }

    private fun readLocked(filesDir: File): List<NetworkServer> =
        readLockedOrNull(filesDir) ?: emptyList()

    private fun readLockedOrNull(filesDir: File): List<NetworkServer>? {
        val file = File(filesDir, SERVERS_FILE_NAME)
        if (!file.isFile) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            val decoded = decodeServers(raw)
            if (decoded.needsCredentialMigration && NetworkCredentialCipher.isAvailable()) {
                writeLocked(filesDir, decoded.servers)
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

    private fun writeLocked(filesDir: File, servers: List<NetworkServer>) {
        try {
            if (!filesDir.exists()) filesDir.mkdirs()
            val target = File(filesDir, SERVERS_FILE_NAME)
            val tmp = File(filesDir, "$SERVERS_FILE_NAME.tmp")
            tmp.writeText(encodeServers(servers), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(encodeServers(servers), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: IOException) {
            Log.w(STORE_TAG, "Failed writing network servers store", e)
        }
    }

    private fun encodeServers(servers: List<NetworkServer>): String {
        val array = JSONArray()
        servers.forEach { server ->
            val obj = JSONObject().apply {
                put("id", server.id)
                put("name", server.name)
                put("protocol", server.protocol.wireValue)
                put("host", server.host)
                if (server.port != null) put("port", server.port)
                put("share", server.share)
                put("basePath", server.basePath)
                put("username", server.username)
                put("password", NetworkCredentialCipher.encrypt(server.password))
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

    private data class DecodedServerList(
        val servers: List<NetworkServer>,
        val needsCredentialMigration: Boolean,
    )

    private fun decodeServers(raw: String): DecodedServerList {
        val root = JSONObject(raw)
        val array = root.optJSONArray("servers") ?: return DecodedServerList(emptyList(), false)
        val result = ArrayList<NetworkServer>(array.length())
        var needsMigration = false
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(::decodeServerObject)?.let { (server, migrated) ->
                result.add(server)
                if (migrated) needsMigration = true
            }
        }
        return DecodedServerList(result, needsMigration)
    }

    private fun decodeServerObject(obj: JSONObject): Pair<NetworkServer, Boolean>? {
        val host = obj.optString("host").trim()
        val id = obj.optString("id").takeIf { it.isNotBlank() }
        if (host.isEmpty() || id == null) return null
        val portVal = if (obj.has("port") && !obj.isNull("port")) {
            obj.optInt("port", 0).takeIf { it in 1..MAX_PORT }
        } else {
            null
        }
        val decrypted = NetworkCredentialCipher.decrypt(obj.optString("password"))
        val server = NetworkServer(
            id = id,
            name = obj.optString("name"),
            protocol = NetworkProtocol.fromWireValue(obj.optString("protocol")),
            host = host,
            port = portVal,
            share = obj.optString("share"),
            basePath = obj.optString("basePath"),
            username = obj.optString("username"),
            password = decrypted.plaintext,
            domain = obj.optString("domain"),
            guest = obj.optBoolean("guest", true),
            useHttps = obj.optBoolean("useHttps", false),
            createdAtMs = obj.optLong("createdAtMs", 0L),
            lastUsedAtMs = obj.optLong("lastUsedAtMs", 0L),
        )
        return server to decrypted.needsReEncryption
    }
}
