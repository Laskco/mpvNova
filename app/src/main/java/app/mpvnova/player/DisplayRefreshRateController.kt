package app.mpvnova.player

import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.annotation.StringRes
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val PREF_AUTO_REFRESH_RATE_MODE = "auto_refresh_rate_mode"
internal const val PREF_AUTO_REFRESH_RATE_DELAY_MS = "auto_refresh_rate_delay_ms"
internal const val DEFAULT_AUTO_REFRESH_RATE_DELAY_MS = 2000

private const val AFR_LOG_TAG = "mpv-afr"
private const val MIN_VALID_VIDEO_FPS = 15.0
private const val MAX_VALID_VIDEO_FPS = 120.5
// Strict tolerance separates 23.976 from 24.000 (delta = 0.024 Hz) and 59.94 from 60.00 (delta = 0.06 Hz).
private const val STRICT_FPS_TOLERANCE_HZ = 0.008
private const val RELAXED_FPS_TOLERANCE_HZ = 0.06
private const val TIE_EPSILON_HZ = 0.001
private const val MAX_INTEGER_MULTIPLE = 5
private const val MILLIS_PER_SECOND = 1000

internal enum class AutoRefreshRateMode(
    val prefValue: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val compactLabelRes: Int,
    @param:StringRes val detailRes: Int,
) {
    OFF(
        prefValue = "off",
        titleRes = R.string.status_off,
        compactLabelRes = R.string.status_off,
        detailRes = R.string.afr_mode_off_detail,
    ),
    SEAMLESS(
        prefValue = "seamless",
        titleRes = R.string.afr_mode_seamless_title,
        compactLabelRes = R.string.afr_mode_seamless_compact,
        detailRes = R.string.afr_mode_seamless_detail,
    ),
    ALWAYS(
        prefValue = "always",
        titleRes = R.string.afr_mode_always_title,
        compactLabelRes = R.string.afr_mode_always_compact,
        detailRes = R.string.afr_mode_always_detail,
    );

    companion object {
        fun fromPref(value: String?): AutoRefreshRateMode =
            entries.firstOrNull { it.prefValue == value } ?: OFF
    }
}

internal val AUTO_REFRESH_RATE_DELAY_OPTIONS_MS = intArrayOf(0, 1000, 2000, 3000, 4000)

internal fun isSeamlessRefreshRateSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal fun SharedPreferences.autoRefreshRateMode(): AutoRefreshRateMode {
    val parsed = AutoRefreshRateMode.fromPref(getString(PREF_AUTO_REFRESH_RATE_MODE, AutoRefreshRateMode.OFF.prefValue))
    return if (parsed == AutoRefreshRateMode.SEAMLESS && !isSeamlessRefreshRateSupported()) {
        AutoRefreshRateMode.OFF
    } else {
        parsed
    }
}

internal fun SharedPreferences.autoRefreshRateDelayMs(): Int {
    val saved = getInt(PREF_AUTO_REFRESH_RATE_DELAY_MS, DEFAULT_AUTO_REFRESH_RATE_DELAY_MS)
    return if (saved in AUTO_REFRESH_RATE_DELAY_OPTIONS_MS) saved else DEFAULT_AUTO_REFRESH_RATE_DELAY_MS
}

internal fun formatRefreshRateDelayLabel(context: Context, delayMs: Int): String = when {
    delayMs <= 0 -> context.getString(R.string.afr_delay_off)
    delayMs % MILLIS_PER_SECOND == 0 -> context.getString(R.string.afr_delay_seconds_whole, delayMs / MILLIS_PER_SECOND)
    else -> context.getString(R.string.afr_delay_seconds_decimal, delayMs / MILLIS_PER_SECOND.toDouble())
}

internal fun selectBestDisplayMode(
    currentMode: Display.Mode,
    supportedModes: Array<Display.Mode>,
    contentFps: Double,
): Display.Mode? {
    if (!contentFps.isFinite() || contentFps !in MIN_VALID_VIDEO_FPS..MAX_VALID_VIDEO_FPS) return null
    val sameResModes = supportedModes.filter { mode ->
        mode.physicalWidth == currentMode.physicalWidth &&
            mode.physicalHeight == currentMode.physicalHeight
    }
    if (sameResModes.isEmpty()) return null

    // If the display is already at a strict 1x or exact integer multiple (e.g. 59.94 Hz for 29.97 fps
    // or 119.88 Hz for 23.976 fps), keep it to avoid an unnecessary HDMI mode switch.
    if (isExactCadenceMatch(currentMode.refreshRate.toDouble(), contentFps, STRICT_FPS_TOLERANCE_HZ)) {
        return currentMode
    }

    // Pass 1: Strict cadence match (1x or exact 2x..5x multiple within 0.008 Hz per frame).
    // Exact 2x (59.94 Hz for 29.97 fps) beats sloppy 1x (30.00 Hz).
    findBestCadenceMode(sameResModes, currentMode.modeId, contentFps, STRICT_FPS_TOLERANCE_HZ)?.let {
        return it
    }

    // Pass 2: Relaxed fallback (e.g. 24.00 Hz for 23.976 fps on a TV that lacks 23.976 Hz).
    return findBestCadenceMode(sameResModes, currentMode.modeId, contentFps, RELAXED_FPS_TOLERANCE_HZ)
}

private fun isExactCadenceMatch(displayHz: Double, contentFps: Double, tolerancePerFrame: Double): Boolean {
    if (displayHz + tolerancePerFrame < contentFps) return false
    val ratio = displayHz / contentFps
    val nearestInt = ratio.roundToInt()
    if (nearestInt !in 1..MAX_INTEGER_MULTIPLE) return false
    return abs(displayHz / nearestInt - contentFps) <= tolerancePerFrame
}

private fun findBestCadenceMode(
    sameResModes: List<Display.Mode>,
    currentModeId: Int,
    contentFps: Double,
    tolerancePerFrame: Double,
): Display.Mode? {
    var bestMode: Display.Mode? = null
    var bestError = Double.MAX_VALUE
    var bestMultiplier = Int.MAX_VALUE
    for (mode in sameResModes) {
        val hz = mode.refreshRate.toDouble()
        for (multiplier in 1..MAX_INTEGER_MULTIPLE) {
            val perFrameError = abs(hz / multiplier - contentFps)
            if (perFrameError > tolerancePerFrame) continue
            val isBetter = perFrameError < bestError - TIE_EPSILON_HZ ||
                (abs(perFrameError - bestError) <= TIE_EPSILON_HZ &&
                    (multiplier < bestMultiplier ||
                        (multiplier == bestMultiplier && mode.modeId == currentModeId)))
            if (isBetter) {
                bestError = perFrameError
                bestMultiplier = multiplier
                bestMode = mode
            }
        }
    }
    return bestMode
}

internal class DisplayRefreshRateController(
    context: Context,
    private val onDisplayRateChanged: (Float) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private var listenerRegistered = false
    private var watchedDisplayId = Display.DEFAULT_DISPLAY
    private var surfaceFrameRateApplied = false
    @Volatile
    var isModeSwitched: Boolean = false
    @Volatile
    var switchToastPending: Boolean = false
    @Volatile
    private var pausedForModeSwitch = false
    @Volatile
    private var lastAppliedFps = 0.0
    @Volatile
    private var lastAppliedVid = Int.MIN_VALUE
    @Volatile
    private var lastAppliedFromContainerFps = false
    @Volatile
    private var lastReportedDisplayHz = 0f
    @Volatile
    private var lastAppliedMpvDisplayFps = 0f
    private var pendingSwitchRunnable: Runnable? = null
    private var pendingResumeRunnable: Runnable? = null
    private var pendingSyncRateRunnable: Runnable? = null

    val isPausedForModeSwitch: Boolean
        get() = pausedForModeSwitch

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != watchedDisplayId) return
            val display = displayManager?.getDisplay(displayId) ?: return
            val hz = display.mode.refreshRate
            if (hz > 0f && abs(hz - lastReportedDisplayHz) > TIE_EPSILON_HZ) {
                lastReportedDisplayHz = hz
                Log.v(AFR_LOG_TAG, "Display $displayId changed refresh rate to $hz Hz")
                onDisplayRateChanged(hz)
            }
        }
    }

    fun registerListener(displayId: Int, currentHz: Float = 0f) {
        watchedDisplayId = displayId
        if (listenerRegistered) return
        if (currentHz > 0f) {
            lastReportedDisplayHz = currentHz
        }
        displayManager?.registerDisplayListener(displayListener, handler)
        listenerRegistered = true
    }

    fun unregisterListener() {
        if (!listenerRegistered) return
        try {
            displayManager?.unregisterDisplayListener(displayListener)
        } catch (error: IllegalArgumentException) {
            Log.w(AFR_LOG_TAG, "Failed to unregister display listener", error)
        }
        listenerRegistered = false
        lastReportedDisplayHz = 0f
        lastAppliedMpvDisplayFps = 0f
    }

    @Synchronized
    fun scheduleApply(delayMs: Long, action: () -> Unit) {
        pendingSwitchRunnable?.let(handler::removeCallbacks)
        val task = Runnable {
            synchronized(this) { pendingSwitchRunnable = null }
            action()
        }
        pendingSwitchRunnable = task
        if (delayMs <= 0L) handler.post(task) else handler.postDelayed(task, delayMs)
    }

    @Synchronized
    fun scheduleSyncActualDisplayRate(delayMs: Long, action: () -> Unit) {
        pendingSyncRateRunnable?.let(handler::removeCallbacks)
        val task = Runnable {
            synchronized(this) { pendingSyncRateRunnable = null }
            action()
        }
        pendingSyncRateRunnable = task
        handler.postDelayed(task, delayMs)
    }

    @Synchronized
    fun cancelSyncActualDisplayRate() {
        pendingSyncRateRunnable?.let(handler::removeCallbacks)
        pendingSyncRateRunnable = null
    }

    @Synchronized
    fun cancelPendingWork(resumeIfPaused: (() -> Unit)? = null) {
        pendingSwitchRunnable?.let(handler::removeCallbacks)
        pendingSwitchRunnable = null
        pendingResumeRunnable?.let(handler::removeCallbacks)
        pendingResumeRunnable = null
        pendingSyncRateRunnable?.let(handler::removeCallbacks)
        pendingSyncRateRunnable = null
        switchToastPending = false
        val wasPaused = pausedForModeSwitch
        pausedForModeSwitch = false
        if (wasPaused) {
            resumeIfPaused?.invoke()
        }
    }

    @Synchronized
    fun isStableForVideo(vid: Int): Boolean =
        lastAppliedFromContainerFps && lastAppliedFps > 0.0 && lastAppliedVid == vid

    @Synchronized
    fun shouldSkipRedundantFps(fps: Double, vid: Int, fromContainerFps: Boolean = false): Boolean {
        val matches = lastAppliedFps > 0.0 &&
            lastAppliedVid == vid &&
            abs(lastAppliedFps - fps) < STRICT_FPS_TOLERANCE_HZ
        if (matches && fromContainerFps && !lastAppliedFromContainerFps) {
            lastAppliedFromContainerFps = true
        }
        return matches
    }

    @Synchronized
    fun recordAppliedFps(fps: Double, vid: Int, fromContainerFps: Boolean) {
        lastAppliedFps = fps
        lastAppliedVid = vid
        lastAppliedFromContainerFps = fromContainerFps
    }

    @Synchronized
    fun clearAppliedFps() {
        lastAppliedFps = 0.0
        lastAppliedVid = Int.MIN_VALUE
        lastAppliedFromContainerFps = false
    }

    @Synchronized
    fun shouldUpdateMpvDisplayFps(hz: Float): Boolean {
        if (hz <= 0f) return false
        if (lastAppliedMpvDisplayFps > 0f && abs(lastAppliedMpvDisplayFps - hz) <= TIE_EPSILON_HZ) {
            return false
        }
        lastAppliedMpvDisplayFps = hz
        return true
    }

    fun applySeamlessSurfaceFrameRate(surface: Surface?, fps: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (surface == null || !surface.isValid) return false
        return try {
            surface.setFrameRate(
                fps,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
            )
            surfaceFrameRateApplied = fps > 0f
            surfaceFrameRateApplied
        } catch (error: IllegalArgumentException) {
            Log.w(AFR_LOG_TAG, "Surface.setFrameRate($fps) rejected", error)
            false
        } catch (error: IllegalStateException) {
            Log.w(AFR_LOG_TAG, "Surface.setFrameRate($fps) invalid state", error)
            false
        }
    }

    fun clearSurfaceFrameRate(surface: Surface?): Boolean {
        if (!surfaceFrameRateApplied || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        surfaceFrameRateApplied = false
        if (surface == null || !surface.isValid) return true
        try {
            surface.setFrameRate(
                0f,
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
            )
        } catch (error: IllegalArgumentException) {
            Log.w(AFR_LOG_TAG, "Failed to clear Surface frame rate", error)
        } catch (error: IllegalStateException) {
            Log.w(AFR_LOG_TAG, "Surface invalid while clearing frame rate", error)
        }
        return true
    }

    @Synchronized
    fun schedulePauseResumeForSwitch(
        delayMs: Int,
        pauseNow: () -> Unit,
        resumeAfterDelay: () -> Unit,
    ) {
        pendingResumeRunnable?.let(handler::removeCallbacks)
        pendingResumeRunnable = null
        if (delayMs <= 0) return
        pausedForModeSwitch = true
        pauseNow()
        val task = Runnable {
            val shouldResume = synchronized(this) {
                pendingResumeRunnable = null
                val wasPaused = pausedForModeSwitch
                pausedForModeSwitch = false
                wasPaused
            }
            if (shouldResume) {
                resumeAfterDelay()
            }
        }
        pendingResumeRunnable = task
        handler.postDelayed(task, delayMs.toLong())
    }

    @Synchronized
    fun cancelAutoResume() {
        if (!pausedForModeSwitch) return
        pausedForModeSwitch = false
        pendingResumeRunnable?.let(handler::removeCallbacks)
        pendingResumeRunnable = null
    }
}
