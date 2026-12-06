package app.mpvnova.player

import android.content.Context
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

internal class PlayerTouchController(
    private val activity: MPVActivity,
) {
    private val audioManager =
        activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var isScrolling = false
    private var scrollMode: ScrollMode = ScrollMode.NONE
    private var scrollAccumX = 0f
    private var scrollAccumY = 0f
    private var seekStartPositionMs: Long = 0L
    private var seekTargetMs: Long = 0L
    private var brightnessStart: Int = DEFAULT_BRIGHTNESS_PERCENT
    private var volumeStart: Int = 0
    private var volumeMax: Int = 1
    private var longPressSpeedActive = false
    private var speedBeforeLongPress: Double = 1.0
    private var ignoreGestureUntilUp = false

    private val gestureDetector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (ignoreGestureUntilUp || isInExcludedArea(e)) return false
            activity.toggleControls()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (ignoreGestureUntilUp || isInExcludedArea(e)) return false
            val width = activity.binding.outside.width.coerceAtLeast(1)
            val third = width / 3f
            when {
                e.x < third -> activity.seekByTouch(-DOUBLE_TAP_SEEK_MS)
                e.x > third * 2f -> activity.seekByTouch(DOUBLE_TAP_SEEK_MS)
                else -> activity.togglePauseFromUser()
            }
            activity.showControls()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (ignoreGestureUntilUp || isScrolling || scaleDetector.isInProgress || isInExcludedArea(e)) return
            if (activity.psc.duration <= 0L) return
            speedBeforeLongPress = activity.player.playbackSpeed ?: 1.0
            if (speedBeforeLongPress < LONG_PRESS_SPEED) {
                activity.player.playbackSpeed = LONG_PRESS_SPEED
                activity.updateSpeedButton()
                longPressSpeedActive = true
                activity.showToast(activity.getString(R.string.ui_speed, LONG_PRESS_SPEED))
            }
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float,
        ): Boolean {
            if (ignoreGestureUntilUp || e1 == null || isInExcludedArea(e1)) return false
            if (longPressSpeedActive || scaleDetector.isInProgress) return false

            val dx = e2.x - e1.x
            val dy = e2.y - e1.y
            if (!isScrolling) {
                val slop = ViewConfiguration.get(activity).scaledTouchSlop
                if (abs(dx) < slop && abs(dy) < slop) return false
                isScrolling = true
                scrollMode = if (abs(dx) > abs(dy)) ScrollMode.SEEK else ScrollMode.BRIGHTNESS_VOLUME
                scrollAccumX = 0f
                scrollAccumY = 0f
                if (scrollMode == ScrollMode.SEEK) {
                    seekStartPositionMs = activity.currentPlaybackPositionForTouch()
                    seekTargetMs = seekStartPositionMs
                } else {
                    brightnessStart = currentBrightnessPercent()
                    volumeMax = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    volumeStart = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
            }

            when (scrollMode) {
                ScrollMode.SEEK -> {
                    scrollAccumX += -distanceX
                    val width = activity.binding.outside.width.coerceAtLeast(1)
                    val deltaMs = (scrollAccumX / width.toFloat() * SEEK_SWIPE_MAX_MS).toLong()
                    val duration = activity.psc.duration.coerceAtLeast(0L)
                    seekTargetMs = (seekStartPositionMs + deltaMs).coerceIn(0L, duration)
                    activity.previewSeekTo(seekTargetMs)
                }
                ScrollMode.BRIGHTNESS_VOLUME -> {
                    scrollAccumY += -distanceY
                    val height = activity.binding.outside.height.coerceAtLeast(1)
                    val leftSide = e1.x < widthHalf()
                    if (leftSide) {
                        val delta = (scrollAccumY / height.toFloat() * BRIGHTNESS_SWIPE_RANGE)
                        val next = (brightnessStart + delta).roundToInt()
                            .coerceIn(MIN_PLAYER_SCREEN_BRIGHTNESS_PERCENT, MAX_PLAYER_SCREEN_BRIGHTNESS_PERCENT)
                        setBrightnessPercent(next)
                    } else {
                        val delta = (scrollAccumY / height.toFloat() * volumeMax.toFloat())
                        val next = (volumeStart + delta).roundToInt().coerceIn(0, volumeMax)
                        if (next != audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                            showVolumeToast(next, volumeMax)
                        }
                    }
                }
                ScrollMode.NONE -> Unit
            }
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(activity,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (ignoreGestureUntilUp || isInExcludedArea(detector.focusX, detector.focusY)) return false
                isScrolling = false
                scrollMode = ScrollMode.NONE
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (!factor.isFinite() || factor <= 0f) return false
                val current = mpvGetPropertyDouble("video-zoom") ?: 0.0
                val next = (current + (factor - 1f) * ZOOM_SENSITIVITY).coerceIn(ZOOM_MIN, ZOOM_MAX)
                mpvSetPropertyDouble("video-zoom", next)
                return true
            }
        }
    )

    fun onTouchEvent(ev: MotionEvent) {
        if (activity.isInPictureInPictureMode || activity.overlayChrome.hasOpenDialog) return
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            ignoreGestureUntilUp = shouldIgnoreGesture(ev)
            isScrolling = false
            scrollMode = ScrollMode.NONE
        }

        if (ignoreGestureUntilUp) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                resetGestureState()
            }
            return
        }

        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (longPressSpeedActive) {
                    activity.player.playbackSpeed = speedBeforeLongPress
                    activity.updateSpeedButton()
                    longPressSpeedActive = false
                    activity.showToast(activity.getString(R.string.ui_speed, speedBeforeLongPress))
                }
                if (scrollMode == ScrollMode.SEEK && isScrolling) {
                    activity.commitTouchSeek(seekTargetMs)
                }
                resetGestureState()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isScrolling && scrollMode == ScrollMode.SEEK) {
                    isScrolling = false
                    scrollMode = ScrollMode.NONE
                }
            }
        }
    }

    fun shouldConsumeTouch(ev: MotionEvent): Boolean = !shouldIgnoreGesture(ev)

    private fun isInExcludedArea(ev: MotionEvent): Boolean = shouldIgnoreGesture(ev)

    private fun isInExcludedArea(x: Float, y: Float): Boolean {
        val rootLoc = IntArray(2)
        activity.binding.outside.getLocationOnScreen(rootLoc)
        val screenX = rootLoc[0] + x
        val screenY = rootLoc[1] + y
        return isPointInsideVisibleView(activity.binding.controls, screenX, screenY) ||
            isPointInsideVisibleView(activity.binding.skipSegmentBtn, screenX, screenY) ||
            isPointInsideVisibleView(activity.binding.timeInfoPanel, screenX, screenY) ||
            isPointInsideVisibleView(activity.binding.playerTitleOverlay, screenX, screenY)
    }

    private fun shouldIgnoreGesture(ev: MotionEvent): Boolean = isInExcludedArea(ev.x, ev.y)

    private fun isPointInsideVisibleView(view: View, screenX: Float, screenY: Float): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val left = location[0].toFloat()
        val top = location[1].toFloat()
        return screenX >= left && screenX <= left + view.width && screenY >= top && screenY <= top + view.height
    }

    private fun widthHalf(): Float = activity.binding.outside.width / 2f

    private fun currentBrightnessPercent(): Int {
        if (activity.videoAdjustments.playerScreenBrightnessActive) {
            return activity.videoAdjustments.playerScreenBrightnessPercent
                .coerceIn(MIN_PLAYER_SCREEN_BRIGHTNESS_PERCENT, MAX_PLAYER_SCREEN_BRIGHTNESS_PERCENT)
        }
        return activity.defaultPlayerScreenBrightnessPercent()
    }

    private fun setBrightnessPercent(percent: Int) {
        activity.videoAdjustments.playerScreenBrightnessActive = true
        activity.videoAdjustments.playerScreenBrightnessPercent =
            percent.coerceIn(MIN_PLAYER_SCREEN_BRIGHTNESS_PERCENT, MAX_PLAYER_SCREEN_BRIGHTNESS_PERCENT)
        activity.applyPlayerScreenBrightnessPreference()
        activity.showToast(
            activity.getString(R.string.pref_player_screen_brightness_title),
            "${activity.videoAdjustments.playerScreenBrightnessPercent}%",
        )
    }

    private fun showVolumeToast(value: Int, max: Int) {
        val pct = ((value.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        activity.showToast(activity.getString(R.string.pref_audio_channels), "$pct%")
    }

    private fun resetGestureState() {
        isScrolling = false
        scrollMode = ScrollMode.NONE
        ignoreGestureUntilUp = false
    }

    private enum class ScrollMode { NONE, SEEK, BRIGHTNESS_VOLUME }

    private companion object {
        const val DOUBLE_TAP_SEEK_MS = 10_000L
        const val SEEK_SWIPE_MAX_MS = 90_000f
        const val BRIGHTNESS_SWIPE_RANGE = 100f
        const val LONG_PRESS_SPEED = 2.0
        const val ZOOM_SENSITIVITY = 0.8
        const val ZOOM_MIN = -1.0
        const val ZOOM_MAX = 3.0
        const val DEFAULT_BRIGHTNESS_PERCENT = 50
    }
}
