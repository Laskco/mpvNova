package app.mpvnova.player.autosync

import kotlin.math.abs
import kotlin.math.roundToLong

internal object SubtitleTimelineAligner {
    fun align(
        referenceCues: List<SubtitleCue>,
        externalCues: List<SubtitleCue>,
    ): AlignmentOutcome {
        if (referenceCues.size < MIN_CUES_REQUIRED || externalCues.size < MIN_CUES_REQUIRED) {
            return AlignmentOutcome.NoFit("Not enough dialogue cues to align")
        }
        val ref = referenceCues.sortedBy { it.startMs }
        val ext = externalCues.sortedBy { it.startMs }
        val constantFit = evaluateScale(ref, ext, scale = 1.0)
        val bestLinear = findBestLinearFit(ref, ext)

        val linearBeatsConstant = bestLinear != null &&
            isSignificantDrift(bestLinear.scale) &&
            bestLinear.isReliable &&
            (
                !constantFit.isReliable ||
                    bestLinear.confidence - constantFit.confidence >= LINEAR_CONFIDENCE_GAIN ||
                    bestLinear.matchedCount - constantFit.matchedCount >=
                    maxOf(MIN_LINEAR_EXTRA_MATCHES, (minOf(ref.size, ext.size) * LINEAR_MATCH_GAIN_RATIO).toInt())
                )

        if (linearBeatsConstant) {
            val linear = requireNotNull(bestLinear)
            return AlignmentOutcome.LinearRetime(
                scale = linear.scale,
                offsetMs = linear.offsetMs,
                confidence = linear.confidence,
                matchedCount = linear.matchedCount,
            )
        }
        if (constantFit.isReliable) {
            return AlignmentOutcome.ConstantOffset(
                offsetMs = constantFit.offsetMs,
                confidence = constantFit.confidence,
                matchedCount = constantFit.matchedCount,
            )
        }
        return AlignmentOutcome.NoFit("No reliable timeline alignment found")
    }

    private fun findBestLinearFit(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
    ): FitCandidate? {
        var best: FitCandidate? = null
        for (scale in KNOWN_FPS_SCALES) {
            val fit = evaluateScale(ref, ext, scale = scale)
            if (fit.isReliable && (best == null || fit.score > best.score)) {
                best = fit
            }
        }
        return best
    }

    private fun evaluateScale(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        scale: Double,
    ): FitCandidate {
        val refSample = downsample(ref, MAX_VOTE_CUES)
        val extSample = downsample(ext, MAX_VOTE_CUES)
        val candidates = collectOffsetCandidates(refSample, extSample, scale)
        var best: EvaluatedOffset? = null
        var runnerUpConfidence = 0.0
        for (coarseOffset in candidates) {
            val refined = refineAndScoreOffset(ref, ext, scale, coarseOffset)
            if (best == null || refined.score > best.score) {
                if (best != null && abs(best.offsetMs - refined.offsetMs) >= DISTINCT_OFFSET_MS) {
                    runnerUpConfidence = maxOf(runnerUpConfidence, best.confidence)
                }
                best = refined
            } else if (abs(best.offsetMs - refined.offsetMs) >= DISTINCT_OFFSET_MS) {
                runnerUpConfidence = maxOf(runnerUpConfidence, refined.confidence)
            }
        }
        val winner = best ?: return FitCandidate.empty(scale)
        val finalFit = if (scale != 1.0 && winner.matchedCount >= MIN_MATCHED_CUES) {
            refineScaleAndOffset(ref, ext, winner.scale, winner.offsetMs)
        } else {
            winner
        }
        val marginOk = finalFit.confidence >= runnerUpConfidence * RUNNER_UP_RATIO ||
            finalFit.confidence - runnerUpConfidence >= RUNNER_UP_DIFF
        val reliable = finalFit.matchedCount >= MIN_MATCHED_CUES &&
            finalFit.confidence >= MIN_CONFIDENCE &&
            marginOk &&
            finalFit.spanCoverage >= MIN_SPAN_COVERAGE
        return FitCandidate(
            scale = finalFit.scale,
            offsetMs = finalFit.offsetMs,
            confidence = finalFit.confidence,
            score = finalFit.score,
            matchedCount = finalFit.matchedCount,
            isReliable = reliable,
        )
    }

    private fun collectOffsetCandidates(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        scale: Double,
    ): List<Long> {
        val bins = HashMap<Long, Int>()
        for (r in ref) {
            for (e in ext) {
                val diff = r.startMs - (e.startMs * scale).roundToLong()
                if (abs(diff) > MAX_OFFSET_MS) continue
                val bin = floorDiv(diff, HISTOGRAM_BIN_MS)
                bins[bin] = (bins[bin] ?: 0) + CENTER_BIN_WEIGHT
                bins[bin - 1L] = (bins[bin - 1L] ?: 0) + NEIGHBOR_BIN_WEIGHT
                bins[bin + 1L] = (bins[bin + 1L] ?: 0) + NEIGHBOR_BIN_WEIGHT
            }
        }
        val ranked = bins.entries.sortedByDescending { it.value }
        val picked = mutableListOf<Long>()
        for (entry in ranked) {
            val offsetMs = entry.key * HISTOGRAM_BIN_MS + (HISTOGRAM_BIN_MS / 2L)
            if (picked.none { abs(it - offsetMs) < DISTINCT_OFFSET_MS }) {
                picked += offsetMs
                if (picked.size >= MAX_OFFSET_CANDIDATES) break
            }
        }
        if (scale == 1.0 && picked.none { abs(it) < DISTINCT_OFFSET_MS }) {
            picked += 0L
        }
        return picked
    }

    private fun refineAndScoreOffset(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        scale: Double,
        coarseOffsetMs: Long,
    ): EvaluatedOffset {
        val coarseResiduals = collectResiduals(ref, ext, scale, coarseOffsetMs, COARSE_TOLERANCE_MS)
        val refinedOffset = if (coarseResiduals.isNotEmpty()) {
            medianLong(coarseResiduals)
        } else {
            coarseOffsetMs
        }
        return scoreTransform(ref, ext, scale, refinedOffset)
    }

    private fun refineScaleAndOffset(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        initialScale: Double,
        initialOffsetMs: Long,
    ): EvaluatedOffset {
        val pairs = collectMatchedPairs(ref, ext, initialScale, initialOffsetMs, COARSE_TOLERANCE_MS)
        if (pairs.size < MIN_MATCHED_CUES) return scoreTransform(ref, ext, initialScale, initialOffsetMs)
        val sorted = pairs.sortedBy { it.extMs }
        val half = sorted.size / 2
        val slopes = mutableListOf<Double>()
        for (i in 0 until half) {
            val early = sorted[i]
            val late = sorted[i + half]
            val dx = late.extMs - early.extMs
            if (dx >= MIN_SLOPE_SPAN_MS) {
                val slope = (late.refMs - early.refMs).toDouble() / dx.toDouble()
                if (slope in MIN_VALID_SCALE..MAX_VALID_SCALE) slopes += slope
            }
        }
        val refinedScale = if (slopes.isNotEmpty()) medianDouble(slopes) else initialScale
        val offsets = sorted.map { it.refMs - (it.extMs * refinedScale).roundToLong() }
        val refinedOffset = medianLong(offsets)
        val refinedEval = scoreTransform(ref, ext, refinedScale, refinedOffset)
        val initialEval = scoreTransform(ref, ext, initialScale, initialOffsetMs)
        return if (refinedEval.score >= initialEval.score) refinedEval else initialEval
    }

    private fun scoreTransform(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        scale: Double,
        offsetMs: Long,
    ): EvaluatedOffset {
        val queryIsRef = ref.size <= ext.size
        val queries = if (queryIsRef) ref else ext
        val targets = if (queryIsRef) ext else ref
        val targetMappedStarts = LongArray(targets.size) { idx ->
            if (queryIsRef) {
                (targets[idx].startMs * scale).roundToLong() + offsetMs
            } else {
                targets[idx].startMs
            }
        }
        var matched = 0
        var weightedScore = 0.0
        var firstMatchMs = Long.MAX_VALUE
        var lastMatchMs = Long.MIN_VALUE
        for (q in queries) {
            val qTime = if (queryIsRef) q.startMs else (q.startMs * scale).roundToLong() + offsetMs
            val nearestIdx = nearestIndex(targetMappedStarts, qTime)
            val err = abs(targetMappedStarts[nearestIdx] - qTime)
            if (err <= INLIER_TOLERANCE_MS) {
                matched++
                val timeQuality = 1.0 - (err.toDouble() / (INLIER_TOLERANCE_MS.toDouble() * 2.0))
                val durDiff = abs((q.endMs - q.startMs) - (targets[nearestIdx].endMs - targets[nearestIdx].startMs))
                val durBonus = if (durDiff <= DURATION_MATCH_TOLERANCE_MS) DURATION_BONUS else 0.0
                weightedScore += timeQuality + durBonus
                firstMatchMs = minOf(firstMatchMs, qTime)
                lastMatchMs = maxOf(lastMatchMs, qTime)
            }
        }
        val confidence = matched.toDouble() / queries.size.toDouble()
        val totalSpan = (queries.last().startMs - queries.first().startMs).coerceAtLeast(1L)
        val matchedSpan = if (matched >= 2) (lastMatchMs - firstMatchMs).coerceAtLeast(0L) else 0L
        val spanCoverage = if (totalSpan < SHORT_CLIP_SPAN_MS) {
            1.0
        } else {
            (matchedSpan.toDouble() / totalSpan.toDouble()).coerceIn(0.0, 1.0)
        }
        return EvaluatedOffset(
            scale = scale,
            offsetMs = offsetMs,
            matchedCount = matched,
            confidence = confidence,
            score = weightedScore / queries.size.toDouble(),
            spanCoverage = spanCoverage,
        )
    }

    private fun collectResiduals(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        scale: Double,
        offsetMs: Long,
        toleranceMs: Long,
    ): List<Long> {
        return collectMatchedPairs(ref, ext, scale, offsetMs, toleranceMs).map { pair ->
            pair.refMs - (pair.extMs * scale).roundToLong()
        }
    }

    private fun collectMatchedPairs(
        ref: List<SubtitleCue>,
        ext: List<SubtitleCue>,
        scale: Double,
        offsetMs: Long,
        toleranceMs: Long,
    ): List<TimePair> {
        val queryIsRef = ref.size <= ext.size
        val queries = if (queryIsRef) ref else ext
        val targets = if (queryIsRef) ext else ref
        val targetMappedStarts = LongArray(targets.size) { idx ->
            if (queryIsRef) {
                (targets[idx].startMs * scale).roundToLong() + offsetMs
            } else {
                targets[idx].startMs
            }
        }
        val out = mutableListOf<TimePair>()
        for (q in queries) {
            val qTime = if (queryIsRef) q.startMs else (q.startMs * scale).roundToLong() + offsetMs
            val idx = nearestIndex(targetMappedStarts, qTime)
            if (abs(targetMappedStarts[idx] - qTime) <= toleranceMs) {
                val pair = if (queryIsRef) {
                    TimePair(refMs = q.startMs, extMs = targets[idx].startMs)
                } else {
                    TimePair(refMs = targets[idx].startMs, extMs = q.startMs)
                }
                out += pair
            }
        }
        return out
    }

    private fun nearestIndex(sorted: LongArray, value: Long): Int {
        var lo = 0
        var hi = sorted.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < value) lo = mid + 1 else hi = mid
        }
        if (lo > 0 && abs(sorted[lo - 1] - value) < abs(sorted[lo] - value)) {
            return lo - 1
        }
        return lo
    }

    private fun downsample(cues: List<SubtitleCue>, maxSize: Int): List<SubtitleCue> {
        if (cues.size <= maxSize) return cues
        val out = ArrayList<SubtitleCue>(maxSize)
        for (i in 0 until maxSize) {
            val idx = ((i.toLong() * (cues.size - 1).toLong()) / (maxSize - 1).toLong()).toInt()
            out += cues[idx]
        }
        return out
    }

    private fun isSignificantDrift(scale: Double): Boolean = abs(scale - 1.0) >= MIN_DRIFT_SCALE_DELTA

    private fun floorDiv(a: Long, b: Long): Long {
        var q = a / b
        if ((a xor b) < 0L && q * b != a) q--
        return q
    }

    private fun medianLong(values: List<Long>): Long {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
    }

    private fun medianDouble(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private data class TimePair(val refMs: Long, val extMs: Long)
    private data class EvaluatedOffset(
        val scale: Double,
        val offsetMs: Long,
        val matchedCount: Int,
        val confidence: Double,
        val score: Double,
        val spanCoverage: Double,
    )
    private data class FitCandidate(
        val scale: Double,
        val offsetMs: Long,
        val confidence: Double,
        val score: Double,
        val matchedCount: Int,
        val isReliable: Boolean,
    ) {
        companion object {
            fun empty(scale: Double): FitCandidate = FitCandidate(scale, 0L, 0.0, 0.0, 0, false)
        }
    }
}

private val KNOWN_FPS_SCALES = doubleArrayOf(
    24000.0 / 25025.0,
    25025.0 / 24000.0,
    24.0 / 25.0,
    25.0 / 24.0,
    1000.0 / 1001.0,
    1001.0 / 1000.0,
)
private const val MIN_CUES_REQUIRED = 8
private const val MIN_MATCHED_CUES = 6
private const val MAX_VOTE_CUES = 450
private const val MAX_OFFSET_MS = 600_000L
private const val HISTOGRAM_BIN_MS = 200L
private const val CENTER_BIN_WEIGHT = 2
private const val NEIGHBOR_BIN_WEIGHT = 1
private const val DISTINCT_OFFSET_MS = 1000L
private const val MAX_OFFSET_CANDIDATES = 6
private const val COARSE_TOLERANCE_MS = 1000L
private const val INLIER_TOLERANCE_MS = 450L
private const val DURATION_MATCH_TOLERANCE_MS = 600L
private const val DURATION_BONUS = 0.25
private const val MIN_CONFIDENCE = 0.35
private const val RUNNER_UP_RATIO = 1.35
private const val RUNNER_UP_DIFF = 0.15
private const val SHORT_CLIP_SPAN_MS = 90_000L
private const val MIN_SPAN_COVERAGE = 0.35
private const val MIN_DRIFT_SCALE_DELTA = 0.0004
private const val LINEAR_CONFIDENCE_GAIN = 0.08
private const val LINEAR_MATCH_GAIN_RATIO = 0.08
private const val MIN_LINEAR_EXTRA_MATCHES = 3
private const val MIN_SLOPE_SPAN_MS = 15_000L
private const val MIN_VALID_SCALE = 0.90
private const val MAX_VALID_SCALE = 1.11
