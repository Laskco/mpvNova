package app.mpvnova.player.network

import android.content.Context
import android.util.Base64
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.PublicKey

private const val KNOWN_HOSTS_FILE = "ssh_known_hosts.json"

/**
 * Trust-On-First-Use (TOFU) SSH host key store persisted in no-backup storage.
 * First connection pins the server's SHA-256 public key fingerprint; subsequent connections
 * require an exact match so unexpected host key changes are rejected cleanly.
 */
internal object SshHostKeyStore {
    private val lock = Any()
    @Volatile
    private var storageDir: File? = null

    fun init(context: Context) {
        storageDir = context.applicationContext.noBackupFilesDir
    }

    internal fun initForTest(dir: File) {
        storageDir = dir
    }

    fun clearHostKey(host: String, port: Int) = synchronized(lock) {
        val dir = storageDir ?: return@synchronized
        val map = readMapLocked(dir)
        val key = hostEntryKey(host, port)
        if (map.remove(key) != null) {
            writeMapLocked(dir, map)
        }
    }

    fun createVerifier(): HostKeyVerifier = object : HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
            val fingerprint = computeFingerprint(key)
            return verifyOrPin(hostname, port, fingerprint)
        }

        override fun findExistingAlgorithms(hostname: String, port: Int): MutableList<String> = mutableListOf()
    }

    internal fun verifyOrPin(hostname: String, port: Int, fingerprint: String): Boolean = synchronized(lock) {
        val dir = storageDir ?: return@synchronized false
        val map = readMapLocked(dir)
        val hostKey = hostEntryKey(hostname, port)
        val existing = map[hostKey]
        if (existing == null) {
            map[hostKey] = fingerprint
            writeMapLocked(dir, map)
            true
        } else {
            existing == fingerprint
        }
    }

    private fun hostEntryKey(host: String, port: Int): String = "${host.trim().lowercase()}:$port"

    private fun computeFingerprint(key: PublicKey): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.encoded)
        val b64 = Base64.encodeToString(digest, Base64.NO_WRAP)
        return "SHA256:$b64"
    }

    private fun readMapLocked(dir: File): MutableMap<String, String> {
        val file = File(dir, KNOWN_HOSTS_FILE)
        if (!file.isFile) return LinkedHashMap()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return LinkedHashMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) result[k] = v
            }
            result
        }.getOrDefault(LinkedHashMap())
    }

    private fun writeMapLocked(dir: File, map: Map<String, String>) {
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, KNOWN_HOSTS_FILE)
        val tmp = File(dir, "$KNOWN_HOSTS_FILE.tmp")
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        val payload = obj.toString()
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
