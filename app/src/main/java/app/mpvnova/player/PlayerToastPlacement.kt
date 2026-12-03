package app.mpvnova.player

import kotlin.math.abs

internal object PlayerToastPlacement {
    private const val UPPER_BAND_MAX_FRACTION = 0.52f
    private const val SIDE_POCKET_TOP_FRACTION = 0.12f
    private const val SNUG_EDGE_DIVISOR = 2
    private const val TIGHT_EDGE_DIVISOR = 4
    private const val MAX_EDGE_DIVISOR = 4

    fun solve(request: ToastPlacementRequest): ToastPlacement {
        val normalized = request.copy(
            viewportWidth = request.viewportWidth.coerceAtLeast(1),
            viewportHeight = request.viewportHeight.coerceAtLeast(1),
            toastWidth = request.toastWidth.coerceAtLeast(1),
            toastHeight = request.toastHeight.coerceAtLeast(1),
            edgeMarginPx = request.edgeMarginPx.coerceAtLeast(0),
            preferredClearancePx = request.preferredClearancePx.coerceAtLeast(0),
            snugClearancePx = request.snugClearancePx.coerceAtLeast(0),
        )
        val validObstacles = normalized.obstacles.filterNot(ToastRect::isEmpty)
        val snugEdge = maxOf(normalized.snugClearancePx, normalized.edgeMarginPx / SNUG_EDGE_DIVISOR)
        val tightEdge = maxOf(0, normalized.edgeMarginPx / TIGHT_EDGE_DIVISOR)

        // Try horizontally centered passes first (preferred -> snug -> tight zero-overlap),
        // falling back to off-center open spans ONLY when no unobstructed centered slot exists.
        val pref = normalized.preferredClearancePx
        val snug = normalized.snugClearancePx
        val edge = normalized.edgeMarginPx
        return findCenteredCleanSlot(normalized, validObstacles, edge, pref)
            ?: findCenteredCleanSlot(normalized, validObstacles, snugEdge, snug)
            ?: findCenteredCleanSlot(normalized, validObstacles, tightEdge, 0)
            ?: findOffCenterCleanSlot(normalized, validObstacles, edge, pref)
            ?: findOffCenterCleanSlot(normalized, validObstacles, snugEdge, snug)
            ?: findOffCenterCleanSlot(normalized, validObstacles, tightEdge, 0)
            ?: findMinimumOverlapFallback(normalized, validObstacles, tightEdge)
    }

    private fun findCenteredCleanSlot(
        request: ToastPlacementRequest,
        obstacles: List<ToastRect>,
        edgeMargin: Int,
        clearance: Int,
    ): ToastPlacement? {
        val bounds = computeBounds(request, edgeMargin)
        val candidates = buildCenteredCandidates(request, bounds, obstacles, clearance)
        for ((x, y) in candidates) {
            if (isValidCleanCandidate(x, y, bounds, obstacles, clearance)) {
                return ToastPlacement(x, y, collided = false)
            }
        }
        return null
    }

    private fun findOffCenterCleanSlot(
        request: ToastPlacementRequest,
        obstacles: List<ToastRect>,
        edgeMargin: Int,
        clearance: Int,
    ): ToastPlacement? {
        val bounds = computeBounds(request, edgeMargin)
        val candidates = buildOffCenterCandidates(request, bounds, obstacles, clearance)
        for ((x, y) in candidates) {
            if (isValidCleanCandidate(x, y, bounds, obstacles, clearance)) {
                return ToastPlacement(x, y, collided = false)
            }
        }
        return null
    }

    private fun buildCenteredCandidates(
        request: ToastPlacementRequest,
        bounds: PlacementBounds,
        obstacles: List<ToastRect>,
        clearance: Int,
    ): List<Pair<Int, Int>> = buildList {
        val centerColumnObstacles = obstacles.filter { obs ->
            obs.left - clearance < bounds.centerX + bounds.toastW && obs.right + clearance > bounds.centerX
        }
        val topBlocking = centerColumnObstacles.filter { it.top < request.viewportHeight / 2 }
        val bottomBlocking = centerColumnObstacles.filter { it.bottom > request.viewportHeight / 2 }
        val upperBandLimit = (request.viewportHeight * UPPER_BAND_MAX_FRACTION).toInt()
        val bottomY = (bounds.safeBottom - bounds.toastH).coerceAtLeast(bounds.safeTop)

        // 1. Classic Top-Center.
        add(bounds.centerX to bounds.safeTop)

        // 2. Centered neatly below top-center obstacles (kept in upper half).
        belowObstacleYs(topBlocking, clearance)
            .filter { y -> y + bounds.toastH <= upperBandLimit }
            .forEach { y -> add(bounds.centerX to y) }

        // 3. Centered vertically in a clear gap between stacked center obstacles.
        verticalGapMidpoints(centerColumnObstacles, bounds.toastH, clearance)
            .forEach { y -> add(bounds.centerX to y) }

        // 4. Classic Bottom-Center (e.g. Lua stats overlay occupying top-left).
        add(bounds.centerX to bottomY)

        // 5. Centered neatly above bottom obstacles.
        aboveObstacleYs(bottomBlocking, bounds.toastH, clearance)
            .forEach { y -> add(bounds.centerX to y) }

        // 6. Centered below deeper top obstacles if still unobstructed.
        belowObstacleYs(topBlocking, clearance)
            .filter { y -> y + bounds.toastH > upperBandLimit }
            .forEach { y -> add(bounds.centerX to y) }
    }

    private fun buildOffCenterCandidates(
        request: ToastPlacementRequest,
        bounds: PlacementBounds,
        obstacles: List<ToastRect>,
        clearance: Int,
    ): List<Pair<Int, Int>> = buildList {
        val bottomY = (bounds.safeBottom - bounds.toastH).coerceAtLeast(bounds.safeTop)
        val spanOrder = compareByDescending<IntRange> { it.last - it.first }
            .thenBy { abs(centeredInSpan(it, bounds.toastW) - bounds.centerX) }

        // 1. Widest unobstructed top span (e.g. open left video area beside right-docked Drawer).
        freeHorizontalSpans(obstacles, bounds.safeTop, bounds.safeTop + bounds.toastH, bounds, clearance)
            .sortedWith(spanOrder)
            .forEach { span -> add(centeredInSpan(span, bounds.toastW) to bounds.safeTop) }

        // 2. Widest unobstructed bottom span.
        freeHorizontalSpans(obstacles, bottomY, bounds.safeBottom, bounds, clearance)
            .sortedWith(spanOrder)
            .forEach { span -> add(centeredInSpan(span, bounds.toastW) to bottomY) }

        // 3. Side pocket near top if corners are blocked.
        val sideY = minOf(
            bounds.safeTop + (request.viewportHeight * SIDE_POCKET_TOP_FRACTION).toInt(),
            bottomY,
        ).coerceAtLeast(bounds.safeTop)
        freeHorizontalSpans(obstacles, sideY, sideY + bounds.toastH, bounds, clearance)
            .sortedWith(spanOrder)
            .forEach { span -> add(centeredInSpan(span, bounds.toastW) to sideY) }
    }

    private fun findMinimumOverlapFallback(
        request: ToastPlacementRequest,
        obstacles: List<ToastRect>,
        edgeMargin: Int,
    ): ToastPlacement {
        val bounds = computeBounds(request, edgeMargin)
        val maxX = (request.viewportWidth - bounds.toastW).coerceAtLeast(0)
        val maxY = (request.viewportHeight - bounds.toastH).coerceAtLeast(0)
        val clampedX = bounds.centerX.coerceIn(0, maxX)
        val topY = bounds.safeTop.coerceIn(0, maxY)
        val bottomY = (bounds.safeBottom - bounds.toastH).coerceIn(topY, maxY)
        val centerColumnObstacles = obstacles.filter { obs ->
            obs.left < clampedX + bounds.toastW && obs.right > clampedX
        }
        val fallbacks = buildList {
            largestVerticalGapMidpoint(centerColumnObstacles, bounds.toastH)?.let { y ->
                add(clampedX to y.coerceIn(topY, bottomY))
            }
            add(clampedX to topY)
            add(clampedX to bottomY)
        }
        var best = fallbacks.first()
        var bestOverlap = Long.MAX_VALUE
        for ((x, y) in fallbacks) {
            val rect = ToastRect(x, y, x + bounds.toastW, y + bounds.toastH)
            val overlap = obstacles.sumOf { rect.overlapArea(it) }
            if (overlap < bestOverlap) {
                bestOverlap = overlap
                best = x to y
            }
        }
        return ToastPlacement(best.first, best.second, collided = bestOverlap > 0L)
    }

    private fun computeBounds(request: ToastPlacementRequest, edgeMargin: Int): PlacementBounds {
        val maxEdge = minOf(request.viewportWidth, request.viewportHeight) / MAX_EDGE_DIVISOR
        val clampedEdge = edgeMargin.coerceIn(0, maxEdge)
        val safeLeft = clampedEdge
        val safeTop = clampedEdge
        val safeRight = (request.viewportWidth - clampedEdge).coerceAtLeast(safeLeft)
        val safeBottom = (request.viewportHeight - clampedEdge).coerceAtLeast(safeTop)
        val toastW = request.toastWidth
        val toastH = request.toastHeight
        val centerX = ((request.viewportWidth - toastW) / 2)
            .coerceIn(0, (request.viewportWidth - toastW).coerceAtLeast(0))
        return PlacementBounds(safeLeft, safeTop, safeRight, safeBottom, toastW, toastH, centerX)
    }

    private fun isValidCleanCandidate(
        x: Int,
        y: Int,
        bounds: PlacementBounds,
        obstacles: List<ToastRect>,
        clearance: Int,
    ): Boolean {
        if (x < bounds.safeLeft || x + bounds.toastW > bounds.safeRight) return false
        if (y < bounds.safeTop || y + bounds.toastH > bounds.safeBottom) return false
        val rect = ToastRect(x, y, x + bounds.toastW, y + bounds.toastH)
        return obstacles.none { rect.intersects(it.inflated(clearance)) }
    }

    private fun freeHorizontalSpans(
        obstacles: List<ToastRect>,
        bandTop: Int,
        bandBottom: Int,
        bounds: PlacementBounds,
        clearance: Int,
    ): List<IntRange> {
        val blocked = obstacles.mapNotNull { obs ->
            if (obs.bottom + clearance <= bandTop || obs.top - clearance >= bandBottom) {
                null
            } else {
                val start = (obs.left - clearance).coerceIn(bounds.safeLeft, bounds.safeRight)
                val end = (obs.right + clearance).coerceIn(bounds.safeLeft, bounds.safeRight)
                if (start < end) start..end else null
            }
        }.sortedBy(IntRange::first)

        val merged = mutableListOf<IntRange>()
        for (interval in blocked) {
            val prev = merged.lastOrNull()
            if (prev == null || interval.first > prev.last) {
                merged += interval
            } else if (interval.last > prev.last) {
                merged[merged.lastIndex] = prev.first..interval.last
            }
        }

        val free = mutableListOf<IntRange>()
        var cursor = bounds.safeLeft
        for (interval in merged) {
            if (interval.first - cursor >= bounds.toastW) {
                free += cursor..interval.first
            }
            cursor = maxOf(cursor, interval.last)
        }
        if (bounds.safeRight - cursor >= bounds.toastW) {
            free += cursor..bounds.safeRight
        }
        return free
    }

    private fun belowObstacleYs(topBlocking: List<ToastRect>, clearance: Int): List<Int> =
        topBlocking.map { it.bottom + clearance }.distinct().sorted()

    private fun aboveObstacleYs(bottomBlocking: List<ToastRect>, toastH: Int, clearance: Int): List<Int> =
        bottomBlocking.map { it.top - clearance - toastH }.distinct().sortedDescending()

    private fun verticalGapMidpoints(
        centerObstacles: List<ToastRect>,
        toastH: Int,
        clearance: Int,
    ): List<Int> {
        if (centerObstacles.size < 2) return emptyList()
        val sorted = centerObstacles.sortedBy(ToastRect::top)
        return buildList {
            var runningBottom = sorted.first().bottom
            for (index in 1 until sorted.size) {
                val next = sorted[index]
                val gap = next.top - runningBottom
                if (gap >= toastH + clearance * 2) {
                    add((runningBottom + next.top - toastH) / 2)
                }
                runningBottom = maxOf(runningBottom, next.bottom)
            }
        }
    }

    private fun largestVerticalGapMidpoint(centerObstacles: List<ToastRect>, toastH: Int): Int? {
        if (centerObstacles.size < 2) return null
        val sorted = centerObstacles.sortedBy(ToastRect::top)
        var bestGap = 0
        var bestMid: Int? = null
        var runningBottom = sorted.first().bottom
        for (index in 1 until sorted.size) {
            val next = sorted[index]
            val gap = next.top - runningBottom
            if (gap > bestGap) {
                bestGap = gap
                bestMid = (runningBottom + next.top - toastH) / 2
            }
            runningBottom = maxOf(runningBottom, next.bottom)
        }
        return bestMid
    }

    private fun centeredInSpan(span: IntRange, toastW: Int): Int =
        ((span.first + span.last - toastW) / 2).coerceIn(span.first, (span.last - toastW).coerceAtLeast(span.first))

    private data class PlacementBounds(
        val safeLeft: Int,
        val safeTop: Int,
        val safeRight: Int,
        val safeBottom: Int,
        val toastW: Int,
        val toastH: Int,
        val centerX: Int,
    )
}

internal data class ToastRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val isEmpty: Boolean get() = left >= right || top >= bottom

    fun inflated(padding: Int): ToastRect = ToastRect(
        left = left - padding,
        top = top - padding,
        right = right + padding,
        bottom = bottom + padding,
    )

    fun intersects(other: ToastRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun overlapArea(other: ToastRect): Long {
        val overlapW = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0)
        val overlapH = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0)
        return overlapW.toLong() * overlapH.toLong()
    }
}

internal data class ToastPlacement(
    val x: Int,
    val y: Int,
    val collided: Boolean,
)

internal data class ToastPlacementRequest(
    val viewportWidth: Int,
    val viewportHeight: Int,
    val toastWidth: Int,
    val toastHeight: Int,
    val obstacles: List<ToastRect>,
    val edgeMarginPx: Int,
    val preferredClearancePx: Int,
    val snugClearancePx: Int,
)
