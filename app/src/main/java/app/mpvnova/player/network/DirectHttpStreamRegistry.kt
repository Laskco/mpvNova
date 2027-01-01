package app.mpvnova.player.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val MAX_DIRECT_HTTP_STREAMS = 64
private const val DIRECT_HASH_HEX_BYTES = 16
private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private const val HEX_CHARS = "0123456789abcdef"

private val BYPASS_PLAYLIST_EXTENSIONS = listOf(
    ".m3u8",
    ".m3u",
    ".mpd",
    ".ism/manifest",
    ".ismc",
    ".f4m",
    ".pls",
    ".xspf",
    ".asx",
)

private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "0.0.0.0")

internal object DirectHttpStreamRegistry {
    private val lock = Any()

    private val entries = object : LinkedHashMap<String, DirectHttpEntry>(
        MAX_DIRECT_HTTP_STREAMS,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DirectHttpEntry>): Boolean {
            if (size <= MAX_DIRECT_HTTP_STREAMS) return false
            val evicted = eldest.value
            HttpParallelExecutor.pool.execute { evicted.close() }
            return true
        }
    }

    fun isEligibleForHttpAcceleration(url: String?): Boolean {
        val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val isHttp = raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        val parsed = if (isHttp) raw.toHttpUrlOrNull() else null
        return parsed != null && isNonLoopbackProgressiveUrl(parsed)
    }

    private fun isNonLoopbackProgressiveUrl(parsed: okhttp3.HttpUrl): Boolean {
        val host = parsed.host.lowercase(Locale.ROOT)
        if (host in LOOPBACK_HOSTS || host.startsWith("127.")) return false
        val pathLower = parsed.encodedPath.lowercase(Locale.ROOT)
        val isPlaylistPath = BYPASS_PLAYLIST_EXTENSIONS.any { ext ->
            pathLower.endsWith(ext) || pathLower.contains("$ext/")
        }
        val queryLower = parsed.encodedQuery?.lowercase(Locale.ROOT).orEmpty()
        val isPlaylistQuery = queryLower.contains("format=m3u8") || queryLower.contains("format=mpd")
        return !isPlaylistPath && !isPlaylistQuery
    }

    fun register(
        originalUrl: String,
        headers: Map<String, String>,
        fileName: String,
    ): String {
        val hash = computeDirectHash(originalUrl, headers)
        var stale: DirectHttpEntry? = null
        synchronized(lock) {
            val existing = entries[hash]
            if (existing != null &&
                existing.originalUrl == originalUrl &&
                existing.headers == headers &&
                !existing.isClosed
            ) {
                existing.touch()
                entries[hash] = existing
                return hash
            }
            stale = existing
            entries[hash] = DirectHttpEntry(
                originalUrl = originalUrl,
                headers = LinkedHashMap(headers),
                fileName = fileName,
            )
        }
        stale?.let { evicted -> HttpParallelExecutor.pool.execute { evicted.close() } }
        return hash
    }

    fun lookup(hash: String): DirectHttpEntry? = synchronized(lock) { entries[hash] }

    fun prewarm(hash: String) {
        lookup(hash)?.prewarmAsync()
    }

    fun closeIdle(nowMs: Long, minIdleMs: Long) {
        val toClose = ArrayList<DirectHttpEntry>()
        synchronized(lock) {
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                if (entry.isIdleFor(nowMs, minIdleMs)) {
                    toClose.add(entry)
                    iter.remove()
                }
            }
        }
        toClose.forEach { it.close() }
    }

    fun releaseIdleOrAll(onlyIdle: Boolean) {
        val toClose = ArrayList<DirectHttpEntry>()
        synchronized(lock) {
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                if (!onlyIdle || entry.activeReaderCount() <= 0) {
                    toClose.add(entry)
                    iter.remove()
                }
            }
        }
        toClose.forEach { it.close() }
    }

    private fun computeDirectHash(url: String, headers: Map<String, String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(url.toByteArray(Charsets.UTF_8))
        headers.entries.sortedBy { it.key.lowercase(Locale.ROOT) }.forEach { (k, v) ->
            digest.update(0)
            digest.update(k.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(v.toByteArray(Charsets.UTF_8))
        }
        val bytes = digest.digest()
        return buildString(DIRECT_HASH_HEX_BYTES * 2) {
            for (i in 0 until DIRECT_HASH_HEX_BYTES) {
                val v = bytes[i].toInt() and BYTE_MASK
                append(HEX_CHARS[v ushr HIGH_NIBBLE_SHIFT])
                append(HEX_CHARS[v and LOW_NIBBLE_MASK])
            }
        }
    }

    internal class DirectHttpEntry(
        val originalUrl: String,
        val headers: Map<String, String>,
        val fileName: String,
    ) {
        private val activeReaders = AtomicInteger(0)
        private val lastAccessAtMs = AtomicLong(System.currentTimeMillis())
        @Volatile var isClosed: Boolean = false
            private set
        @Volatile var cachedHeaderPrefix: ByteArray? = null
            private set

        private val session = HttpAcceleratedStreamSession(
            initialUrl = originalUrl,
            initialHeaders = headers,
            fileName = fileName,
            onHeaderPrefixCaptured = ::recordPrefixIfLonger,
        )

        fun touch() {
            lastAccessAtMs.set(System.currentTimeMillis())
        }

        fun activeReaderCount(): Int = activeReaders.get()

        fun isIdleFor(nowMs: Long, minIdleMs: Long): Boolean =
            activeReaders.get() <= 0 && (nowMs - lastAccessAtMs.get()) >= minIdleMs

        fun prewarmAsync() {
            if (!isClosed) {
                touch()
                session.prewarmAsync()
            }
        }

        fun serve(
            method: String,
            rangeHeader: String?,
            config: HttpAcceleratorRuntimeConfig,
            output: OutputStream,
        ) {
            activeReaders.incrementAndGet()
            touch()
            try {
                session.serveRequest(method, rangeHeader, config, output)
            } finally {
                touch()
                activeReaders.decrementAndGet()
            }
        }

        fun close() {
            isClosed = true
            session.close()
        }

        private fun recordPrefixIfLonger(bytes: ByteArray) {
            synchronized(this) {
                if (bytes.size > (cachedHeaderPrefix?.size ?: 0)) {
                    cachedHeaderPrefix = bytes
                }
            }
        }
    }
}
