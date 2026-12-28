package app.mpvnova.player

import android.content.Intent
import android.net.Uri
import app.mpvnova.player.network.NetworkStreamProxy
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

internal const val EXTRA_EXTERNAL_TRACK_TITLE = "track_title"

private const val EXTERNAL_TRACK_ADD_ID_START = 1_000_000_000L
private val externalTrackAddIds = AtomicLong(EXTERNAL_TRACK_ADD_ID_START)
private val pendingExternalTrackAdds = WeakHashMap<MPVActivity, MutableMap<Long, String>>()

private fun MPVActivity.externalTrackAddMap(): MutableMap<Long, String> =
    synchronized(pendingExternalTrackAdds) {
        pendingExternalTrackAdds.getOrPut(this) { HashMap() }
    }

/** Forward an Activity result from a file picker into mpv. */
internal fun MPVActivity.addExternalThing(cmd: String, result: Int, data: Intent?) {
    if (result != RESULT_OK) return
    val path = data?.getStringExtra("path") ?: return
    val trackTitle = data.getStringExtra(EXTRA_EXTERNAL_TRACK_TITLE)
        ?.filterNot { it.isISOControl() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val resolvedPath = if (path.startsWith("content://"))
        translateContentUri(Uri.parse(path))
    else
        path
    val command = if (trackTitle != null) {
        arrayOf(cmd, resolvedPath, "cached", trackTitle)
    } else {
        arrayOf(cmd, resolvedPath, "cached")
    }
    if (NetworkStreamProxy.isProxyUrl(resolvedPath)) {
        val requestId = externalTrackAddIds.getAndIncrement()
        synchronized(pendingExternalTrackAdds) {
            externalTrackAddMap()[requestId] = cmd
        }
        val status = mpvCommandAsync(requestId, command)
        if (status < 0) completeExternalTrackAdd(requestId, status.toLong())
        return
    }
    mpvCommand(command)
    if (cmd == "sub-add") {
        maybeAutoSyncExternalSubtitleAfterAdd()
    }
}

internal fun MPVActivity.completeExternalTrackAdd(requestId: Long, status: Long) {
    val cmd = synchronized(pendingExternalTrackAdds) {
        pendingExternalTrackAdds[this]?.remove(requestId)
    } ?: return
    if (status < 0L) {
        if (!isFinishing && !isDestroyed) {
            val messageRes = if (cmd == "sub-add") {
                R.string.os_downloads_load_failed
            } else {
                R.string.network_error_title
            }
            showToast(getString(messageRes))
        }
        return
    }
    if (cmd == "sub-add") {
        maybeAutoSyncExternalSubtitleAfterAdd()
    }
}
