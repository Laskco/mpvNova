package app.mpvnova.player

import java.util.Locale

internal const val AB_LOOP_A_PROPERTY = "ab-loop-a"
internal const val AB_LOOP_B_PROPERTY = "ab-loop-b"
private const val AB_LOOP_CHOICE_SET_A = "set_a"
private const val AB_LOOP_CHOICE_SET_B = "set_b"
private const val AB_LOOP_CHOICE_CLEAR = "clear"
private const val AB_LOOP_MIN_SPAN_SEC = 0.25
private const val FRAME_STEP_TOAST_DURATION_MS = 900L
private const val SECONDS_PER_HOUR = 3600
private const val SECONDS_PER_MINUTE = 60

internal class AbLoopState {
    @Volatile
    var pointASec: Double? = null
    @Volatile
    var pointBSec: Double? = null

    val isActive: Boolean
        get() = pointASec != null || pointBSec != null

    fun clear() {
        pointASec = null
        pointBSec = null
    }
}

internal fun MPVActivity.isAbLoopActive(): Boolean = abLoopState.isActive

internal fun MPVActivity.updateObservedAbLoopPoint(isPointA: Boolean, value: Double?) {
    val normalized = value?.takeIf { it.isFinite() && it >= 0.0 }
    val changed = if (isPointA) {
        (abLoopState.pointASec != normalized).also { if (it) abLoopState.pointASec = normalized }
    } else {
        (abLoopState.pointBSec != normalized).also { if (it) abLoopState.pointBSec = normalized }
    }
    if (!changed || !activityIsForeground) return
    eventUiHandler.post {
        if (!activityIsForeground || activityIsDestroying) return@post
        refreshAllFilterTintsIfVisible()
        refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    }
}

internal fun MPVActivity.abLoopDrawerValue(): String {
    val a = abLoopState.pointASec
    val b = abLoopState.pointBSec
    return when {
        a != null && b != null -> "${formatAbLoopTimestamp(a)} - ${formatAbLoopTimestamp(b)}"
        a != null -> getString(R.string.ab_loop_point_a_short, formatAbLoopTimestamp(a))
        else -> getString(R.string.status_off)
    }
}

private fun isMpvAbLoopPropertySet(property: String): Boolean {
    val raw = mpvGetPropertyString(property)
    return !raw.isNullOrBlank() && !raw.equals("no", ignoreCase = true)
}

internal fun MPVActivity.resetAbLoopForFileLoad() {
    val hadMpvLoop = abLoopState.isActive ||
        isMpvAbLoopPropertySet(AB_LOOP_A_PROPERTY) ||
        isMpvAbLoopPropertySet(AB_LOOP_B_PROPERTY)
    if (!hadMpvLoop) return
    abLoopState.clear()
    mpvSetPropertyString(AB_LOOP_A_PROPERTY, "no")
    mpvSetPropertyString(AB_LOOP_B_PROPERTY, "no")
    eventUiHandler.post {
        refreshAllFilterTints()
        refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    }
}

internal fun MPVActivity.cycleAbLoopFromButton() {
    val nowSec = currentAbLoopPositionSec() ?: return
    val a = abLoopState.pointASec
    val b = abLoopState.pointBSec
    when {
        a == null -> setAbLoopPointA(nowSec, preserveB = false)
        b == null -> setAbLoopPointB(nowSec)
        else -> clearAbLoop()
    }
}

internal fun MPVActivity.openAbLoopDialog() {
    val a = abLoopState.pointASec
    val b = abLoopState.pointBSec
    val choices = buildList {
        add(
            PlayerPanelChoice(
                value = AB_LOOP_CHOICE_SET_A,
                title = getString(R.string.ab_loop_set_a),
                detail = if (a != null) {
                    getString(R.string.ab_loop_current_point_detail, formatAbLoopTimestamp(a))
                } else {
                    getString(R.string.ab_loop_set_a_detail)
                },
            ),
        )
        add(
            PlayerPanelChoice(
                value = AB_LOOP_CHOICE_SET_B,
                title = getString(R.string.ab_loop_set_b),
                detail = if (b != null) {
                    getString(R.string.ab_loop_current_point_detail, formatAbLoopTimestamp(b))
                } else {
                    getString(R.string.ab_loop_set_b_detail)
                },
            ),
        )
        if (abLoopState.isActive) {
            add(
                PlayerPanelChoice(
                    value = AB_LOOP_CHOICE_CLEAR,
                    title = getString(R.string.ab_loop_clear),
                    detail = abLoopDrawerValue(),
                ),
            )
        }
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_playback,
        titleRes = R.string.ab_loop_title,
        summaryRes = R.string.ab_loop_summary,
        choices = choices,
        selectedValue = "",
        dismissOnSelection = true,
    ) { value ->
        when (value) {
            AB_LOOP_CHOICE_SET_A -> currentAbLoopPositionSec()?.let { setAbLoopPointA(it, preserveB = true) }
            AB_LOOP_CHOICE_SET_B -> currentAbLoopPositionSec()?.let(::setAbLoopPointB)
            AB_LOOP_CHOICE_CLEAR -> clearAbLoop()
        }
    }
}

private fun MPVActivity.currentAbLoopPositionSec(): Double? =
    (mpvGetPropertyDouble("time-pos/full") ?: mpvGetPropertyDouble("time-pos"))
        ?.takeIf { it.isFinite() && it >= 0.0 }

private fun MPVActivity.setAbLoopPointA(posSec: Double, preserveB: Boolean) {
    val existingB = if (preserveB) abLoopState.pointBSec else null
    if (existingB != null && kotlin.math.abs(existingB - posSec) >= AB_LOOP_MIN_SPAN_SEC) {
        applyAbLoopRange(minOf(posSec, existingB), maxOf(posSec, existingB))
        return
    }
    abLoopState.pointASec = posSec
    abLoopState.pointBSec = null
    mpvSetPropertyDouble(AB_LOOP_A_PROPERTY, posSec)
    mpvSetPropertyString(AB_LOOP_B_PROPERTY, "no")
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    showToast(
        getString(R.string.ab_loop_title),
        getString(R.string.ab_loop_toast_a_set, formatAbLoopTimestamp(posSec)),
    )
}

private fun MPVActivity.setAbLoopPointB(posSec: Double) {
    val existingA = abLoopState.pointASec
    if (existingA == null) {
        setAbLoopPointA(posSec, preserveB = false)
        return
    }
    if (kotlin.math.abs(posSec - existingA) < AB_LOOP_MIN_SPAN_SEC) {
        showToast(getString(R.string.ab_loop_title), getString(R.string.ab_loop_toast_too_short))
        return
    }
    applyAbLoopRange(minOf(existingA, posSec), maxOf(existingA, posSec))
}

private fun MPVActivity.applyAbLoopRange(startSec: Double, endSec: Double) {
    abLoopState.pointASec = startSec
    abLoopState.pointBSec = endSec
    mpvSetPropertyDouble(AB_LOOP_A_PROPERTY, startSec)
    mpvSetPropertyDouble(AB_LOOP_B_PROPERTY, endSec)
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    showToast(
        getString(R.string.ab_loop_title),
        "${formatAbLoopTimestamp(startSec)} - ${formatAbLoopTimestamp(endSec)}",
    )
}

private fun MPVActivity.clearAbLoop() {
    abLoopState.clear()
    mpvSetPropertyString(AB_LOOP_A_PROPERTY, "no")
    mpvSetPropertyString(AB_LOOP_B_PROPERTY, "no")
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.PLAYBACK)
    showToast(getString(R.string.ab_loop_title), getString(R.string.status_off))
}

internal fun MPVActivity.stepVideoFrame(forward: Boolean) {
    if (psc.vid == -1 || isPlayingAudioOnly()) return
    cancelRefreshRateAutoResume()
    mpvCommandFireAndForget(if (forward) "frame-step" else "frame-back-step")
    showToast(
        getString(if (forward) R.string.btn_frame_step_forward else R.string.btn_frame_step_back),
        cancel = true,
        durationMs = FRAME_STEP_TOAST_DURATION_MS,
    )
}

private fun formatAbLoopTimestamp(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val hrs = total / SECONDS_PER_HOUR
    val mins = (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val secs = total % SECONDS_PER_MINUTE
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
