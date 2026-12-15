package app.mpvnova.player.network

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors

private const val JELLYFIN_SYNC_TAG = "JellyfinPlaybackSync"
private const val TICKS_PER_MS = 10_000L

/**
 * Reports playback start, periodic/pause progress, stop, and completion back to
 * a Jellyfin/Emby server on a single serialized background thread so server state
 * transitions (Playing -> Progress -> Stopped -> Played) always arrive in order.
 */
internal object JellyfinPlaybackReporter {
    private val syncExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-jellyfin-sync").apply { isDaemon = true }
    }

    fun reportStartAsync(
        context: Context,
        networkRef: String?,
        positionMs: Long,
        isPaused: Boolean,
        playSessionId: String,
    ) {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return
        val appContext = context.applicationContext
        syncExecutor.execute {
            val server = resolveJellyfinServer(appContext, ref.serverId) ?: return@execute
            val itemId = JellyfinClient.extractItemId(ref.path)
            if (itemId.isEmpty()) return@execute
            val payload = buildProgressPayload(itemId, playSessionId, positionMs, isPaused)
            runSyncCall("start") {
                val base = server.buildHttpBaseUrl().trimEnd('/')
                JellyfinClient.postNoContentWithRetry(server, payload) { "$base/Sessions/Playing" }
            }
        }
    }

    fun reportProgressAsync(
        context: Context,
        networkRef: String?,
        positionMs: Long,
        isPaused: Boolean,
        playSessionId: String,
    ) {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return
        val appContext = context.applicationContext
        syncExecutor.execute {
            val server = resolveJellyfinServer(appContext, ref.serverId) ?: return@execute
            val itemId = JellyfinClient.extractItemId(ref.path)
            if (itemId.isEmpty()) return@execute
            val payload = buildProgressPayload(itemId, playSessionId, positionMs, isPaused)
            runSyncCall("progress") {
                val base = server.buildHttpBaseUrl().trimEnd('/')
                JellyfinClient.postNoContentWithRetry(server, payload) { "$base/Sessions/Playing/Progress" }
            }
        }
    }

    fun reportStoppedAsync(
        context: Context,
        networkRef: String?,
        positionMs: Long,
        completed: Boolean,
        playSessionId: String,
    ) {
        val ref = NetworkModels.parseNetworkRef(networkRef) ?: return
        val appContext = context.applicationContext
        syncExecutor.execute {
            val server = resolveJellyfinServer(appContext, ref.serverId) ?: return@execute
            val itemId = JellyfinClient.extractItemId(ref.path)
            if (itemId.isEmpty()) return@execute
            val base = server.buildHttpBaseUrl().trimEnd('/')
            val stopPayload = buildStoppedPayload(itemId, playSessionId, positionMs)
            runSyncCall("stopped") {
                JellyfinClient.postNoContentWithRetry(server, stopPayload) { "$base/Sessions/Playing/Stopped" }
            }
            if (completed) {
                val encodedItem = NetworkModels.percentEncodeSegment(itemId)
                runSyncCall("played") {
                    JellyfinClient.postNoContentWithRetry(server, body = null) { userId ->
                        val encodedUser = NetworkModels.percentEncodeSegment(userId)
                        "$base/Users/$encodedUser/PlayedItems/$encodedItem"
                    }
                }
            }
        }
    }

    private fun resolveJellyfinServer(context: Context, serverId: String): NetworkServer? {
        val server = NetworkServerStore.findById(context, serverId) ?: return null
        return server.takeIf { it.protocol == NetworkProtocol.JELLYFIN }
    }

    private fun buildProgressPayload(
        itemId: String,
        playSessionId: String,
        positionMs: Long,
        isPaused: Boolean,
    ): String = JSONObject().apply {
        put("ItemId", itemId)
        put("PlaySessionId", playSessionId)
        put("CanSeek", true)
        put("IsPaused", isPaused)
        put("PositionTicks", positionMs.coerceAtLeast(0L) * TICKS_PER_MS)
        put("PlayMethod", "DirectStream")
    }.toString()

    private fun buildStoppedPayload(
        itemId: String,
        playSessionId: String,
        positionMs: Long,
    ): String = JSONObject().apply {
        put("ItemId", itemId)
        put("PlaySessionId", playSessionId)
        put("PositionTicks", positionMs.coerceAtLeast(0L) * TICKS_PER_MS)
    }.toString()

    private inline fun runSyncCall(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            Log.d(JELLYFIN_SYNC_TAG, "Jellyfin $label sync failed: ${e.javaClass.simpleName}")
        } catch (e: IllegalArgumentException) {
            Log.d(JELLYFIN_SYNC_TAG, "Jellyfin $label sync skipped: ${e.javaClass.simpleName}")
        }
    }
}
