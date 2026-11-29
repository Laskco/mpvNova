package app.mpvnova.player

import java.io.File

internal class OpenSubtitlesSessionState {
    var searchDialog: OpenSubtitlesSearchDialog? = null
    val playbackFiles = mutableSetOf<File>()
    val playbackDownloads = mutableMapOf<Int, Pair<File, OpenSubtitlesResult>>()
    val pendingRemovals = mutableSetOf<File>()
    val pendingAdds = mutableSetOf<File>()
    val pendingCommands = mutableMapOf<Long, File>()
    val pendingRemoveCommands = mutableSetOf<File>()
    var pendingFocus: File? = null

    val hasDownloads: Boolean
        get() = playbackDownloads.isNotEmpty()

    fun downloadedFilesById(): Map<Int, File> = playbackDownloads.mapValues { it.value.first }

    fun recordDownload(subtitle: File, result: OpenSubtitlesResult) {
        playbackFiles += subtitle
        playbackDownloads[result.fileId] = subtitle to result
        pendingFocus = subtitle
    }

    fun clearFileState(file: File) {
        pendingRemovals.remove(file)
        pendingRemoveCommands.remove(file)
        playbackFiles.remove(file)
        playbackDownloads.entries.removeAll { it.value.first == file }
        if (pendingFocus == file) pendingFocus = null
    }

    fun releasePlaybackFiles(
        onRelease: (File) -> Unit,
        onDiscardPendingRemoval: (File) -> Unit,
    ) {
        pendingFocus = null
        playbackFiles.forEach(onRelease)
        playbackFiles.clear()
        playbackDownloads.clear()
        pendingAdds.clear()
        pendingCommands.clear()
        pendingRemoveCommands.clear()
        pendingRemovals.forEach(onDiscardPendingRemoval)
        pendingRemovals.clear()
    }
}
