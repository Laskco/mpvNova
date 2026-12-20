package app.mpvnova.player

import androidx.core.content.ContextCompat
import kotlin.math.roundToLong

/**
 * mpv playlist navigation primitives. The dialog that picks a track lives
 * in PlaylistDialog.kt; this file owns the prev/next commands plus the
 * button-tint updater that follows playlist position/count changes.
 */

internal fun MPVActivity.playlistPrev() {
    val hasPrevItem = psc.playlistCount > 1 && psc.playlistPos > 0
    val loopPlaylist = psc.playlistCount > 1 && mpvGetPropertyString("loop-playlist").isEnabledLoopMode()
    when {
        hasPrevItem -> mpvCommandFireAndForget("playlist-prev")
        loopPlaylist -> mpvCommandFireAndForget("playlist-prev", "force")
        else -> {
            mpvCommand(arrayOf("seek", "0", "absolute"))
            updatePlaybackTimeline(0L, forceTextUpdate = true)
            setPlaybackSeekbarProgress(0)
        }
    }
}

internal fun MPVActivity.playlistNext() {
    val hasNextItem = psc.playlistCount > 1 && psc.playlistPos in 0 until psc.playlistCount - 1
    val loopPlaylist = psc.playlistCount > 1 && mpvGetPropertyString("loop-playlist").isEnabledLoopMode()
    when {
        hasNextItem -> mpvCommandFireAndForget("playlist-next")
        loopPlaylist -> mpvCommandFireAndForget("playlist-next", "force")
        isExternalNextCompletionAvailable() -> completeExternalPlaybackForNext()
    }
}

internal fun MPVActivity.updatePlaylistButtons() {
    val plCount = psc.playlistCount
    val plPos = psc.playlistPos
    val disabled = ContextCompat.getColor(this, R.color.tint_disabled)
    val normal = ContextCompat.getColor(this, R.color.tint_normal)
    val hasNextItem = plCount > 1 && plPos in 0 until plCount - 1
    val loopPlaylist = plCount > 1 && mpvGetPropertyString("loop-playlist").isEnabledLoopMode()
    val canAdvanceNext = hasNextItem || loopPlaylist || isExternalNextCompletionAvailable()

    binding.prevBtn.setImageTintColorIfChanged(normal)
    binding.nextBtn.setImageTintColorIfChanged(if (canAdvanceNext) normal else disabled)
    applyPlayerControlOrderAndVisibility()
}

private fun MPVActivity.isExternalNextCompletionAvailable(): Boolean =
    intent.getBooleanExtra(EXTRA_EXTERNAL_PLAYER_RESULT, false)

private fun MPVActivity.completeExternalPlaybackForNext() {
    val durationMs = (
        mpvGetPropertyDouble("duration")
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong() }
            ?: psc.duration
        ).coerceAtLeast(0L)
    playbackSession.outroSkipCompletedFile = true
    playbackSession.outroSkipDurationMs = durationMs
    mpvCommandFireAndForget("quit")
}
