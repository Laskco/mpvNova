package app.mpvnova.player

import android.content.Intent
import android.net.Uri
import app.mpvnova.player.network.NetworkStreamProxy

internal const val EXTRA_EXTERNAL_TRACK_TITLE = "track_title"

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
        mpvCommandFireAndForget(*command)
    } else {
        mpvCommand(command)
    }
    if (cmd == "sub-add") {
        maybeAutoSyncExternalSubtitleAfterAdd()
    }
}
