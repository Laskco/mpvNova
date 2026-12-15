package app.mpvnova.player

import android.os.Bundle
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import kotlin.math.roundToLong

// Stop skipping a hair before the segment end so playback lands cleanly past it.
private const val SKIP_SEGMENT_END_GUARD_SEC = 1.0
private const val SKIP_SEGMENT_REWIND_MIN_DELTA_SEC = 1.0

/**
 * Reads the `skip_segments` launch extra (a JSON array of `{type,start,end}`, seconds) set by the
 * launching app and stores it for auto-skipping. Tolerant of missing/garbage data.
 */
internal fun MPVActivity.parseSkipSegments(extras: Bundle?) {
    skipSegments.resetForNewFile()
    hideSkipButton()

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
    val target = seg.seekTarget(psc.duration / MPV_MILLIS_PER_SECOND_DOUBLE)
    mpvCommandFireAndForget("no-osd", "seek", target.toString(), "absolute+exact")
    synchronizeSegmentSeek((target * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong())
    val detail = getString(R.string.toast_skip_segment_detail, Utils.prettyTime(target.toInt()))
    eventUiHandler.post { showToast(skipSegmentLabel(seg.type), detail, cancel = false) }
    Log.d(MPV_ACTIVITY_TAG, "Skipped ${seg.key()} -> $target")
}

internal fun MPVActivity.skipSegmentLabel(type: String): String = when (type.lowercase()) {
    "end-credits" -> getString(R.string.skip_segment_movie_credits)
    "post-credits" -> getString(R.string.skip_segment_post_credits)
    "recap" -> getString(R.string.skip_segment_recap)
    "ed", "mixed-ed", "outro", "credits", "ending" -> getString(R.string.skip_segment_outro)
    else -> getString(R.string.skip_segment_intro)
}
