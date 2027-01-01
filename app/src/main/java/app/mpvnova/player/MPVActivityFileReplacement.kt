package app.mpvnova.player

import android.content.Intent

internal fun MPVActivity.applyNewIntentReplacement(
    intent: Intent,
    filepath: String,
    nextResumeSource: String?,
) = synchronized(playbackSession.fileReplacementLock) {
    // Do not save the same outgoing snapshot under an unplayed intermediate intent.
    val replacementWasPending = playbackSession.suppressEndFileFinishForReplace
    if (!replacementWasPending) saveResumePosition()
    playbackSession.fileReplacementGeneration++
    playbackSession.suppressEndFileFinishForReplace = true
    playbackSession.pendingReplacementEntryId = null
    playbackSession.currentResumeSource = nextResumeSource
    prepareMediaTitleFromIntent(intent, filepath)
    parseIntentExtras(intent.extras)
}

internal fun MPVActivity.loadReplacementFile(sourceIntent: Intent, filepath: String) =
    synchronized(playbackSession.fileReplacementLock) {
        player.clearPendingPlayFile()
        prepareLocalAutoNext(filepath)
        applyPreLoadResumePlaybackPolicy()
        val effectivePath = resolvePlaybackPathWithHttpAccelerator(sourceIntent, filepath)
        // Read the command result atomically, before redirects can change the playlist.
        playbackSession.pendingReplacementEntryId = mpvLoadReplacementFile(effectivePath)
        appendNetworkAutoNextQueue(sourceIntent)
    }

internal fun MPVActivity.shouldHandleMpvStartFile(entryId: Long?): Boolean =
    synchronized(playbackSession.fileReplacementLock) {
        if (!playbackSession.suppressEndFileFinishForReplace) return@synchronized true
        val expectedEntry = playbackSession.pendingReplacementEntryId ?: return@synchronized false
        val matches = expectedEntry < 0L || entryId == null || entryId == expectedEntry
        if (matches) {
            playbackSession.pendingReplacementEntryId = null
            playbackSession.suppressEndFileFinishForReplace = false
        }
        matches
    }

internal fun MPVActivity.handleMpvFileEvent(
    eventId: Int,
    entryId: Long?,
    endFileReason: Long? = null,
) = synchronized(playbackSession.fileReplacementLock) {
    if (eventId == MpvEvent.MPV_EVENT_START_FILE && !shouldHandleMpvStartFile(entryId))
        return@synchronized
    // An intermediate file may finish loading while a newer replacement is queued.
    // Its callbacks must not consume the incoming resume state or hide its loader.
    if (playbackSession.suppressEndFileFinishForReplace &&
        (eventId == MpvEvent.MPV_EVENT_FILE_LOADED || eventId == MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
    ) return@synchronized
    handleMpvEvent(eventId, endFileReason)
}
