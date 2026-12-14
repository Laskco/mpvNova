package app.mpvnova.player

import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import app.mpvnova.player.databinding.PlayerScreensaverOverlayBinding
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

private const val NANOS_PER_SECOND_FLOAT = 1_000_000_000f

internal class ScreensaverState(
    onStart: () -> Unit,
    onFrame: (Long) -> Unit,
) {
    var timeoutMs = SCREENSAVER_DEFAULT_TIMEOUT_MS
    var mode = ScreensaverMode.DIM
    var active = false
    var waking = false
    var callbackScheduled = false
    var overlayBinding: PlayerScreensaverOverlayBinding? = null

    var dvdX = 0f
    var dvdY = 0f
    var dvdVx = 0f
    var dvdVy = 0f
    var lastFrameNanos = 0L
    var tintIndex = 0
    var tintEnabled = true

    val startRunnable = Runnable { onStart() }
    val frameCallback = Choreographer.FrameCallback { frameTimeNanos -> onFrame(frameTimeNanos) }

    val timeoutSeconds: Int
        get() = (timeoutMs / MILLIS_PER_SECOND_LONG).toInt()

    fun cancelIdleTimer(handler: Handler) {
        if (callbackScheduled) {
            handler.removeCallbacks(startRunnable)
            callbackScheduled = false
        }
    }

    fun scheduleIdleTimer(handler: Handler) {
        cancelIdleTimer(handler)
        handler.postDelayed(startRunnable, timeoutMs)
        callbackScheduled = true
    }

    fun postNextFrame() {
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun removeFrameCallback() {
        if (Looper.myLooper() != null) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    fun resetDvdBounce(x: Float, y: Float, vx: Float, vy: Float) {
        dvdX = x
        dvdY = y
        dvdVx = vx
        dvdVy = vy
        lastFrameNanos = 0L
    }

    fun stepDvdBounce(
        frameTimeNanos: Long,
        maxX: Float,
        maxY: Float,
        maxFrameDeltaSec: Float,
    ): Boolean {
        val last = lastFrameNanos
        lastFrameNanos = frameTimeNanos
        val dt = if (last == 0L) {
            0f
        } else {
            ((frameTimeNanos - last) / NANOS_PER_SECOND_FLOAT).coerceAtMost(maxFrameDeltaSec)
        }
        dvdX += dvdVx * dt
        dvdY += dvdVy * dt

        var bounced = false
        if (dvdX <= 0f) {
            dvdX = 0f
            dvdVx = abs(dvdVx)
            bounced = true
        } else if (dvdX >= maxX) {
            dvdX = maxX
            dvdVx = -abs(dvdVx)
            bounced = true
        }
        if (dvdY <= 0f) {
            dvdY = 0f
            dvdVy = abs(dvdVy)
            bounced = true
        } else if (dvdY >= maxY) {
            dvdY = maxY
            dvdVy = -abs(dvdVy)
            bounced = true
        }
        return bounced
    }

    // 1% chance on a wall bounce: re-aim straight at the corner in the current direction
    // of travel so the logo visibly goes for the satisfying corner hit, keeping its speed.
    fun aimForCorner(maxX: Float, maxY: Float) {
        val speed = hypot(dvdVx.toDouble(), dvdVy.toDouble()).toFloat()
        val targetX = if (dvdVx >= 0f) maxX else 0f
        val targetY = if (dvdVy >= 0f) maxY else 0f
        val dx = targetX - dvdX
        val dy = targetY - dvdY
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        dvdVx = dx / len * speed
        dvdVy = dy / len * speed
    }

    fun nextTintIndex(paletteSize: Int): Int {
        // Always advance to a different colour so a bounce never looks like "no change".
        var next = Random.nextInt(paletteSize)
        if (next == tintIndex) next = (next + 1) % paletteSize
        tintIndex = next
        return next
    }

    fun onDestroy(handler: Handler) {
        handler.removeCallbacks(startRunnable)
        callbackScheduled = false
        waking = false
        active = false
        removeFrameCallback()
    }
}
