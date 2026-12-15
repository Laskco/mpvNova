package app.mpvnova.player

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.SeekBar

internal fun MPVActivity.createSeekBarChangeListener(): SeekBar.OnSeekBarChangeListener =
    object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            if (!fromUser)
                return
            val positionMs = millisFromSeekbarProgress(progress)
            scheduleSeekbarSeek(positionMs)
            updatePlaybackTimeline(positionMs, forceTextUpdate = true)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar) {
            userIsOperatingSeekbar = true
            lastAppliedSeekMs = Long.MIN_VALUE
        }

        override fun onStopTrackingTouch(seekBar: SeekBar) {
            userIsOperatingSeekbar = false
            commitPendingSeekbarSeek()
            showControls() // re-trigger display timeout
        }
    }

internal fun MPVActivity.seekbarProgressFromMillis(positionMs: Long): Int {
    val scaled = positionMs.coerceAtLeast(0L) * SEEK_BAR_PRECISION / MILLIS_PER_SECOND_LONG
    return scaled.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

internal fun MPVActivity.millisFromSeekbarProgress(progress: Int): Long {
    return progress.toLong() * MILLIS_PER_SECOND_LONG / SEEK_BAR_PRECISION
}

internal fun MPVActivity.seekPlaybackFromDpad(deltaMs: Long, baseOnVisibleSeekbar: Boolean = false) {
    val durationMs = psc.duration.coerceAtLeast(0L)
    if (durationMs <= 0L)
        return
    val isNewDpadSeek = pendingDpadSeekPreviewMs == null
    val displayedPositionMs = if (baseOnVisibleSeekbar && binding.playbackSeekbar.max > 0) {
        millisFromSeekbarProgress(binding.playbackSeekbar.progress)
    } else {
        psc.position
    }
    val currentPositionMs = (
        pendingDpadSeekPreviewMs
            ?: pendingSeekbarSeekMs
            ?: displayedPositionMs
    ).coerceAtLeast(0L)
    val newPositionMs = (currentPositionMs + deltaMs).coerceIn(0L, durationMs)
    if (isNewDpadSeek) {
        lastDpadSeekApplyMs = 0L
        lastAppliedSeekMs = Long.MIN_VALUE
    }
    pendingDpadSeekPreviewMs = newPositionMs
    pendingSeekbarSeekMs = newPositionMs
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    eventUiHandler.postDelayed(commitSeekbarSeekRunnable, DPAD_SEEK_DEBOUNCE_MS)
    if (binding.controls.visibility == View.VISIBLE) {
        setPlaybackSeekbarProgress(seekbarProgressFromMillis(newPositionMs))
        updatePlaybackTimeline(newPositionMs, forceTextUpdate = true)
    }

    val now = SystemClock.uptimeMillis()
    val playbackHasSettled = firstPlaybackRestartMs > 0L &&
        now - firstPlaybackRestartMs >= PLAYBACK_START_SEEK_SETTLE_MS
    if (playbackHasSettled && now - lastDpadSeekApplyMs >= DPAD_SEEK_APPLY_INTERVAL_MS) {
        lastDpadSeekApplyMs = now
        if (lastAppliedSeekMs != newPositionMs) {
            lastAppliedSeekMs = newPositionMs
            applyPlaybackSeek(newPositionMs)
        }
    }
}

internal fun MPVActivity.scheduleSeekbarSeek(positionMs: Long) {
    pendingSeekbarSeekMs = positionMs
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    if (userIsOperatingSeekbar) {
        eventUiHandler.postDelayed(commitSeekbarSeekRunnable, SEEKBAR_SEEK_DEBOUNCE_MS)
    } else {
        commitPendingSeekbarSeek()
    }
}

internal fun MPVActivity.commitPendingSeekbarSeek() {
    val positionMs = pendingSeekbarSeekMs ?: return
    pendingSeekbarSeekMs = null
    pendingDpadSeekPreviewMs = null
    eventUiHandler.removeCallbacks(commitSeekbarSeekRunnable)
    lastDpadSeekApplyMs = 0L
    if (lastAppliedSeekMs != positionMs) {
        lastAppliedSeekMs = positionMs
        applyPlaybackSeek(positionMs)
    }
}

internal fun MPVActivity.seekDeltaFromDpadEvent(ev: KeyEvent): Long {
    val direction = if (ev.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1L else -1L
    // Single press = the user-configurable seek step; holding ramps to the fast-scrub tiers.
    val magnitudeMs = when {
        ev.repeatCount >= SEEK_FAST_REPEAT_THRESHOLD -> SEEK_FAST_STEP_MS
        ev.repeatCount >= SEEK_MEDIUM_REPEAT_THRESHOLD -> SEEK_MEDIUM_STEP_MS
        ev.repeatCount >= SEEK_SLOW_REPEAT_THRESHOLD -> SEEK_SLOW_STEP_MS
        else -> seekStepMs
    }
    return direction * magnitudeMs
}

internal fun MPVActivity.setPlaybackSeekbarProgress(progress: Int) {
    if (binding.playbackSeekbar.progress != progress)
        binding.playbackSeekbar.progress = progress
    lastSeekbarProgress = progress
    lastSeekbarUiUpdateMs = SystemClock.uptimeMillis()
}

internal fun MPVActivity.updatePlaybackTimeline(positionMs: Long, forceTextUpdate: Boolean = false) {
    updatePlaybackBuffer()
    if (!userIsOperatingSeekbar) {
        val progress = seekbarProgressFromMillis(positionMs)
        val now = SystemClock.uptimeMillis()
        val shouldUpdateSeekbar = forceTextUpdate ||
                progress == 0 ||
                progress == binding.playbackSeekbar.max ||
                (
                    now - lastSeekbarUiUpdateMs >= PLAYER_SEEKBAR_UI_INTERVAL_MS &&
                        seekbarPixelChanged(binding.playbackSeekbar, lastSeekbarProgress, progress)
                    )
        if (shouldUpdateSeekbar && progress != lastSeekbarProgress)
            setPlaybackSeekbarProgress(progress)
    }
    updatePlaybackText((positionMs / MILLIS_PER_SECOND_LONG).toInt().coerceAtLeast(0), force = forceTextUpdate)
}

internal fun MPVActivity.updatePlaybackBuffer() {
    if (binding.controls.visibility == View.VISIBLE) {
        val next = bufferedSeekbarProgress(psc.bufferedPosition, psc.duration, binding.playbackSeekbar.max)
        if (seekbarPixelChanged(binding.playbackSeekbar, binding.playbackSeekbar.secondaryProgress, next)) {
            binding.playbackSeekbar.secondaryProgress = next
        }
    }
    if (binding.seekOverlay.visibility == View.VISIBLE) {
        val next = bufferedSeekbarProgress(psc.bufferedPosition, psc.duration, binding.seekOverlayBar.max)
        if (seekbarPixelChanged(binding.seekOverlayBar, binding.seekOverlayBar.secondaryProgress, next)) {
            binding.seekOverlayBar.secondaryProgress = next
        }
    }
}

internal fun seekbarPixelChanged(bar: SeekBar, current: Int, next: Int): Boolean {
    if (current == next) return false
    val max = bar.max
    if (max <= 0 || next == 0 || next == max) return true
    if (current == 0 || current == max) return true
    val trackPx = bar.width - bar.paddingLeft - bar.paddingRight
    if (trackPx <= 0) return true
    return (current.toLong() * trackPx) / max != (next.toLong() * trackPx) / max
}

internal fun MPVActivity.updatePlaybackText(position: Int, force: Boolean = false) {
    if (!force && lastDisplayedPlaybackSecond == position)
        return
    lastDisplayedPlaybackSecond = position
    renderPlayerBarTime(position, psc.durationSec)

    // Skip secondary UI work while scrubbing — decoder is busy with the seek.
    // Clock + "Ends at" panel has its own 30s heartbeat.
    if (!userIsOperatingSeekbar && pendingDpadSeekPreviewMs == null)
        updateStats()
}
