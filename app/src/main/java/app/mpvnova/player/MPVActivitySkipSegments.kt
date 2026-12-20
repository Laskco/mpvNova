package app.mpvnova.player

import android.os.Bundle
import android.util.Log
import androidx.preference.PreferenceManager
import app.mpvnova.player.network.NetworkStreamProxy
import org.json.JSONArray
import org.json.JSONException
import kotlin.math.roundToLong

// Stop skipping a hair before the segment end so playback lands cleanly past it.
private const val SKIP_SEGMENT_END_GUARD_SEC = 1.0
private const val SKIP_SEGMENT_REWIND_MIN_DELTA_SEC = 1.0
// Fallback timeout if an exact seek past EOF stalls on a slow/long-GOP remote stream.
private const val OUTRO_EOF_STALL_WATCHDOG_MS = 1_200L

/**
 * Reads the `skip_segments` launch extra (a JSON array of `{type,start,end}`, seconds) set by the
 * launching app and stores it for auto-skipping. Tolerant of missing/garbage data.
 */
internal fun MPVActivity.parseSkipSegments(extras: Bundle?) {
    skipSegments.cancelOutroEofFinish(eventUiHandler)
    skipSegments.resetForNewFile()
    hideSkipButton()
    skipSegments.hasExternalSegments = extras?.containsKey("skip_segments") == true

    val json = extras?.getString("skip_segments")?.takeIf { it.isNotBlank() } ?: return
    skipSegments.segments = try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val start = o.optDouble("start", Double.NaN)
            val end = o.optDouble("end", Double.NaN)
            SkipSegment(skipSegmentType(o.optString("type", "intro")), start, end)
        }.let(::normalizedSkipSegments)
    } catch (e: JSONException) {
        Log.w(MPV_ACTIVITY_TAG, "Failed to parse skip_segments", e)
        emptyList()
    }

    skipSegments.syncHasActiveSegments()
    if (skipSegments.segments.isNotEmpty())
        Log.d(MPV_ACTIVITY_TAG, "Loaded ${skipSegments.segments.size} skip segment(s)")
}

/**
 * Called on each playback time tick. Depending on the active segment's mode:
 *  - OFF: do nothing.
 *  - AUTO: seek past a new segment once; after rewinding across it, offer the Skip button.
 *  - BUTTON: show the Skip button for a new or rewind-rearmed segment.
 */
internal fun MPVActivity.maybeAutoSkipSegments(posSec: Double) {
    if (!skipSegments.hasActiveSegments) {
        hideSkipButton()
        return
    }
    if (!skipSegments.playbackReady || !posSec.isFinite() || posSec < 0.0) return
    rearmSkippedSegmentsAfterRewind(posSec)
    val seg = skipSegments.segments.firstOrNull { segment ->
        segment.mode(skipSegments.modes) != SkipSegmentsMode.OFF &&
            posSec >= segment.start &&
            posSec < segment.end - SKIP_SEGMENT_END_GUARD_SEC &&
            !skipSegments.isHandledWithoutRewind(segment.key())
    }
    if (seg == null) {
        hideSkipButton() // left the active window (or it was handled)
        return
    }
    when (seg.mode(skipSegments.modes)) {
        SkipSegmentsMode.AUTO -> {
            if (seg.key() in skipSegments.rewoundKeys) {
                showSkipButton(seg)
            } else {
                skipSegments.autoSkippedKeys.add(seg.key()) // each segment is auto-skipped only once
                performSegmentSkip(seg)
            }
        }
        SkipSegmentsMode.BUTTON -> showSkipButton(seg)
        SkipSegmentsMode.OFF -> Unit
    }
}

private fun MPVActivity.rearmSkippedSegmentsAfterRewind(posSec: Double) {
    val previousPosSec = skipSegments.lastPlaybackPositionSec
    skipSegments.lastPlaybackPositionSec = posSec
    if (!previousPosSec.isFinite()) {
        skipSegments.segments
            .filter { segment -> posSec >= segment.end - SKIP_SEGMENT_END_GUARD_SEC }
            .forEach { segment -> skipSegments.autoSkippedKeys.add(segment.key()) }
        return
    }
    if (previousPosSec - posSec < SKIP_SEGMENT_REWIND_MIN_DELTA_SEC) return

    skipSegments.segments.forEach { segment ->
        val key = segment.key()
        if (
            key in skipSegments.autoSkippedKeys &&
            rewoundIntoOrBeforeSkippedSegment(previousPosSec, posSec, segment)
        ) {
            skipSegments.markRewound(key)
            cancelSkipButtonAutoHide()
            Log.d(MPV_ACTIVITY_TAG, "Rearmed skip button for $key after rewind")
        }
    }
}

internal fun rewoundIntoOrBeforeSkippedSegment(
    previousPosSec: Double,
    currentPosSec: Double,
    segment: SkipSegment,
): Boolean {
    val positionsAreFinite = previousPosSec.isFinite() && currentPosSec.isFinite()
    if (!positionsAreFinite) {
        return false
    }

    val rewindDeltaSec = previousPosSec - currentPosSec
    val segmentWindowEndSec = segment.end - SKIP_SEGMENT_END_GUARD_SEC
    val rewoundEnough = rewindDeltaSec >= SKIP_SEGMENT_REWIND_MIN_DELTA_SEC
    val landedBeforeWindowEnd = currentPosSec < segmentWindowEndSec
    val landedInsideSegment = currentPosSec >= segment.start
    val crossedEntireSegment = previousPosSec >= segmentWindowEndSec
    val landedInRearmRange = landedInsideSegment || crossedEntireSegment
    return rewoundEnough && landedBeforeWindowEnd && landedInRearmRange
}

/** Seek past [seg] and flash the chapter-style toast. Shared by auto-skip and the Skip button. */
internal fun MPVActivity.performSegmentSkip(seg: SkipSegment) {
    // Exact seek: lands precisely at the segment end (a keyframe seek overshoots into the
    // episode). The latency here is the network re-buffer of the jump, not the decode.
    val durationSec = psc.duration / MPV_MILLIS_PER_SECOND_DOUBLE
    val target = seg.seekTarget(durationSec)
    val skipsToEof = seg.skipsToEof(durationSec)
    if (skipsToEof) {
        hideSkipButton()
        armOutroEofWatchdog(seg, durationSec)
    }
    mpvCommand(arrayOf("seek", target.toString(), "absolute+exact"))
    synchronizeSegmentSeek((target * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong())
    val detail = getString(R.string.toast_skip_segment_detail, Utils.prettyTime(target.toInt()))
    eventUiHandler.post { showToast(skipSegmentLabel(seg.type), detail, cancel = false) }
    Log.d(MPV_ACTIVITY_TAG, "Skipped ${seg.key()} -> $target")
}

private fun MPVActivity.armOutroEofWatchdog(seg: SkipSegment, durationSec: Double) {
    if (shouldDeferOutroEofFinish()) return
    val durationMs = (durationSec * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong().coerceAtLeast(0L)
    val generation = playbackSession.fileReplacementGeneration
    skipSegments.scheduleOutroEofFinish(
        handler = eventUiHandler,
        segmentKey = seg.key(),
        delayMs = OUTRO_EOF_STALL_WATCHDOG_MS,
    ) {
        if (isFinishing || isDestroyed || activityIsDestroying || playbackSession.playbackEnded) {
            return@scheduleOutroEofFinish
        }
        if (playbackSession.fileReplacementGeneration != generation) return@scheduleOutroEofFinish
        if (shouldDeferOutroEofFinish()) return@scheduleOutroEofFinish

        Log.w(MPV_ACTIVITY_TAG, "Outro EOF seek stalled after ${OUTRO_EOF_STALL_WATCHDOG_MS}ms; finishing item")
        playbackSession.outroSkipCompletedFile = true
        playbackSession.outroSkipDurationMs = durationMs
        val hasNextPlaylistItem = psc.playlistCount > 1 && psc.playlistPos in 0 until psc.playlistCount - 1
        val loopPlaylist = psc.playlistCount > 1 && mpvGetPropertyString("loop-playlist").isEnabledLoopMode()
        when {
            hasNextPlaylistItem -> mpvCommandFireAndForget("playlist-next")
            loopPlaylist -> mpvCommandFireAndForget("playlist-next", "force")
            else -> mpvCommandFireAndForget("quit")
        }
    }
}

private fun MPVActivity.shouldDeferOutroEofFinish(): Boolean {
    val keepOpenActive = overlayChrome.keepOpenDialogDepth > 0 ||
        psc.keepOpen == "yes" ||
        psc.keepOpen == "always"
    return keepOpenActive || mpvGetPropertyString("loop-file").isEnabledLoopMode()
}

internal fun MPVActivity.skipSegmentLabel(type: String): String = when (type.lowercase()) {
    "end-credits" -> getString(R.string.skip_segment_movie_credits)
    "post-credits" -> getString(R.string.skip_segment_post_credits)
    "recap" -> getString(R.string.skip_segment_recap)
    "ed", "mixed-ed", "outro", "credits", "ending" -> getString(R.string.skip_segment_outro)
    else -> getString(R.string.skip_segment_intro)
}

private fun MPVActivity.isIntroDbLookupEligible(): Boolean {
    val active = !isFinishing && !isDestroyed && !activityIsDestroying && !playbackSession.playbackEnded
    val internalOrigin = playbackSession.recentOrigin.let {
        it == RecentOrigin.STORAGE || it == RecentOrigin.NETWORK
    }
    val externalLaunch = intent.getBooleanExtra(EXTRA_EXTERNAL_PLAYER_RESULT, false)
    val anyModeActive = skipSegments.modes.values.any { it != SkipSegmentsMode.OFF }
    return active && !externalLaunch && internalOrigin &&
        !skipSegments.hasExternalSegments && skipSegments.introDbEnabled && anyModeActive
}

internal fun MPVActivity.scheduleIntroDbLookupIfEligible() {
    if (!isIntroDbLookupEligible()) return

    val activeMpvPath = playbackSession.lastStartedMpvPath ?: currentMpvPath()
    val rawPath = if (playbackSession.recentOrigin == RecentOrigin.NETWORK) {
        NetworkStreamProxy.lookupMetadataForProxyUrl(activeMpvPath)?.networkRef ?: activeMpvPath
    } else {
        activeMpvPath
    }
    val displayTitle = currentVideoTitle?.trim().orEmpty()
        .ifEmpty { resolveVideoTitle()?.trim().orEmpty() }
    val fileName = currentFileName?.trim().takeIf { !it.isNullOrEmpty() }
        ?: activeMpvPath?.substringAfterLast('/')
    if (displayTitle.isEmpty() && fileName.isNullOrEmpty()) return

    introDbController.schedule(
        IntroDbLookupRequest(
            displayTitle = displayTitle.ifEmpty { fileName.orEmpty() },
            sourceTitle = currentPlayerTitleSource,
            mediaTitle = psc.meta.mediaTitle,
            fileName = fileName,
            rawPath = rawPath,
            fileGeneration = playbackSession.fileReplacementGeneration,
        ),
    )
}

internal fun MPVActivity.applyIntroDbSegments(
    fileGeneration: Long,
    requestPath: String?,
    resolved: List<SkipSegment>,
) {
    if (isFinishing || isDestroyed || activityIsDestroying || playbackSession.playbackEnded) return
    if (skipSegments.hasExternalSegments || !skipSegments.introDbEnabled) return
    if (fileGeneration != playbackSession.fileReplacementGeneration) return
    val currentPath = playbackSession.lastStartedMpvPath ?: currentMpvPath()
    val currentNetworkRef = if (playbackSession.recentOrigin == RecentOrigin.NETWORK) {
        NetworkStreamProxy.lookupMetadataForProxyUrl(currentPath)?.networkRef
    } else {
        null
    }
    val pathMatches = requestPath == null || requestPath == currentPath || requestPath == currentNetworkRef
    if (!pathMatches) return

    val durationSec = psc.duration / MPV_MILLIS_PER_SECOND_DOUBLE
    val clamped = clampSegmentsToDuration(resolved, durationSec)
    skipSegments.segments = clamped
    skipSegments.syncHasActiveSegments()
    if (clamped.isNotEmpty() && skipSegments.playbackReady) {
        maybeAutoSkipSegments(psc.position / MPV_MILLIS_PER_SECOND_DOUBLE)
    }
}

internal fun MPVActivity.setIntroDbLocalNetworkEnabled(enabled: Boolean) {
    skipSegments.introDbEnabled = enabled
    PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
        .putBoolean(PREF_INTRODB_LOCAL_NETWORK, enabled)
        .apply()
    if (!enabled) {
        introDbController.cancel()
        if (!skipSegments.hasExternalSegments) {
            skipSegments.cancelOutroEofFinish(eventUiHandler)
            skipSegments.resetDynamicSegments()
            hideSkipButton()
        }
    } else {
        scheduleIntroDbLookupIfEligible()
    }
}
