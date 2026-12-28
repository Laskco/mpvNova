package app.mpvnova.player

import android.content.SharedPreferences
import android.view.View
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager.getDefaultSharedPreferences
import app.mpvnova.player.databinding.DialogVideoAdjustmentBinding
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val VIDEO_ZOOM_PROPERTY = "video-zoom"
private const val PREF_REMEMBER_VIDEO_ZOOM = "remember_video_zoom"
private const val PREF_VIDEO_ZOOM_PERCENT = "video_zoom_percent"
private const val VIDEO_ZOOM_MIN_PERCENT = -25
private const val VIDEO_ZOOM_MAX_PERCENT = 50
private const val VIDEO_ZOOM_DEFAULT_PERCENT = 0
private const val PERCENT_SCALE = 100.0
private const val ZOOM_BASE = 2.0
private const val VIDEO_ZOOM_DIALOG_MAX_WIDTH_DP = 520f

internal fun videoZoomPercentToMpv(percent: Int): Double {
    val clamped = percent.coerceIn(VIDEO_ZOOM_MIN_PERCENT, VIDEO_ZOOM_MAX_PERCENT)
    if (clamped == 0) return 0.0
    return ln(1.0 + clamped / PERCENT_SCALE) / ln(ZOOM_BASE)
}

internal fun mpvZoomToPercent(zoom: Double): Int {
    if (!zoom.isFinite()) return VIDEO_ZOOM_DEFAULT_PERCENT
    return ((ZOOM_BASE.pow(zoom) - 1.0) * PERCENT_SCALE)
        .roundToInt()
        .coerceIn(VIDEO_ZOOM_MIN_PERCENT, VIDEO_ZOOM_MAX_PERCENT)
}

private fun MPVActivity.updateCachedVideoZoomPercent(nextPercent: Int) {
    if (cachedVideoZoomPercent == nextPercent) return
    cachedVideoZoomPercent = nextPercent
    if (!activityIsForeground) return
    eventUiHandler.post {
        if (!activityIsForeground || activityIsDestroying) return@post
        refreshAllFilterTintsIfVisible()
        refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
    }
}

internal fun MPVActivity.updateObservedVideoZoom(value: Double?) {
    val nextPercent = if (value != null) mpvZoomToPercent(value) else VIDEO_ZOOM_DEFAULT_PERCENT
    updateCachedVideoZoomPercent(nextPercent)
}

internal fun MPVActivity.isVideoZoomActive(): Boolean =
    cachedVideoZoomPercent != VIDEO_ZOOM_DEFAULT_PERCENT

private fun MPVActivity.formatVideoZoomPercent(percent: Int): String = when {
    percent > 0 -> getString(R.string.video_zoom_value_positive, percent)
    percent < 0 -> getString(R.string.video_zoom_value_negative, percent)
    else -> getString(R.string.video_zoom_value_zero)
}

internal fun MPVActivity.videoZoomDrawerValue(): String =
    formatVideoZoomPercent(cachedVideoZoomPercent)

internal fun MPVActivity.applyRememberedVideoZoom() {
    val prefs = getDefaultSharedPreferences(applicationContext)
    if (!prefs.getBoolean(PREF_REMEMBER_VIDEO_ZOOM, false)) {
        updateObservedVideoZoom(mpvGetPropertyDouble(VIDEO_ZOOM_PROPERTY))
        return
    }
    val percent = prefs.getInt(PREF_VIDEO_ZOOM_PERCENT, VIDEO_ZOOM_DEFAULT_PERCENT)
        .coerceIn(VIDEO_ZOOM_MIN_PERCENT, VIDEO_ZOOM_MAX_PERCENT)
    updateCachedVideoZoomPercent(percent)
    applyVideoZoomPercent(percent)
}

private fun stripVideoZoomFromWatchLater() {
    val resumeOptions = mpvGetPropertyString("options/watch-later-options")?.split(',')
    if (resumeOptions != null && VIDEO_ZOOM_PROPERTY in resumeOptions) {
        val remaining = resumeOptions.filterNot { it == VIDEO_ZOOM_PROPERTY }
        mpvSetPropertyString("file-local-options/watch-later-options", remaining.joinToString(","))
    }
}

private fun applyVideoZoomPercent(percent: Int, stripWatchLater: Boolean = true) {
    applyRawVideoZoom(videoZoomPercentToMpv(percent), stripWatchLater = stripWatchLater)
}

private fun applyRawVideoZoom(rawZoom: Double, stripWatchLater: Boolean) {
    if (stripWatchLater) {
        stripVideoZoomFromWatchLater()
    }
    mpvSetPropertyDouble("file-local-options/$VIDEO_ZOOM_PROPERTY", rawZoom)
}

private fun SharedPreferences.saveVideoZoomChoice(remember: Boolean, percent: Int) {
    edit().apply {
        putBoolean(PREF_REMEMBER_VIDEO_ZOOM, remember)
        if (remember) putInt(PREF_VIDEO_ZOOM_PERCENT, percent)
        else remove(PREF_VIDEO_ZOOM_PERCENT)
    }.apply()
}

internal fun MPVActivity.showVideoZoomDialog() {
    val controls = DialogVideoAdjustmentBinding.inflate(layoutInflater)
    val restore = keepPlaybackForDialog()
    val prefs = getDefaultSharedPreferences(applicationContext)
    val previousRawZoom = mpvGetPropertyDouble(VIDEO_ZOOM_PROPERTY)?.takeIf { it.isFinite() } ?: 0.0
    val previousPercent = mpvZoomToPercent(previousRawZoom)
    var currentPercent = previousPercent
    var remembered = prefs.getBoolean(PREF_REMEMBER_VIDEO_ZOOM, false)
    var touched = false
    var watchLaterStripped = false
    var accepted = false

    controls.adjustmentTitle.setText(R.string.video_zoom_title)
    controls.adjustmentSliderHeader.isVisible = true
    controls.adjustmentSeekBar.isVisible = true
    controls.adjustmentStepControls.isVisible = false
    controls.rememberRow.isVisible = true
    controls.rememberCheck.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    controls.adjustmentSeekBar.max = VIDEO_ZOOM_MAX_PERCENT - VIDEO_ZOOM_MIN_PERCENT

    fun updateValue(percent: Int, preview: Boolean) {
        val clamped = percent.coerceIn(VIDEO_ZOOM_MIN_PERCENT, VIDEO_ZOOM_MAX_PERCENT)
        val changed = clamped != currentPercent
        currentPercent = clamped
        controls.adjustmentValue.setTextIfChanged(formatVideoZoomPercent(currentPercent))
        val progress = currentPercent - VIDEO_ZOOM_MIN_PERCENT
        if (controls.adjustmentSeekBar.progress != progress) {
            controls.adjustmentSeekBar.progress = progress
        }
        if (preview && (changed || !touched)) {
            touched = true
            val shouldStrip = !watchLaterStripped
            watchLaterStripped = true
            cachedVideoZoomPercent = currentPercent
            applyVideoZoomPercent(currentPercent, stripWatchLater = shouldStrip)
        }
    }

    fun refreshRememberState() {
        controls.rememberRow.isActivated = remembered
        controls.rememberCheck.setVisibilityIfChanged(if (remembered) View.VISIBLE else View.INVISIBLE)
        ViewCompat.setStateDescription(
            controls.rememberRow,
            getString(if (remembered) R.string.status_on else R.string.status_off),
        )
    }

    controls.adjustmentSeekBar.setOnSeekBarChangeListener(
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) updateValue(progress + VIDEO_ZOOM_MIN_PERCENT, preview = true)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        },
    )
    controls.resetBtn.setOnClickListener { updateValue(VIDEO_ZOOM_DEFAULT_PERCENT, preview = true) }
    controls.rememberRow.setOnClickListener {
        remembered = !remembered
        refreshRememberState()
    }

    lateinit var dialog: AlertDialog
    dialog = AlertDialog.Builder(this)
        .setView(controls.root)
        .setOnDismissListener {
            if (!accepted && touched) {
                cachedVideoZoomPercent = previousPercent
                applyRawVideoZoom(previousRawZoom, stripWatchLater = false)
            }
            refreshAllFilterTints()
            refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
            restore()
            reopenDrawerIfPending()
        }
        .create()
    controls.cancelBtn.setOnClickListener { dialog.cancel() }
    controls.okBtn.setOnClickListener {
        accepted = true
        cachedVideoZoomPercent = currentPercent
        if (touched || remembered) {
            applyVideoZoomPercent(currentPercent, stripWatchLater = !watchLaterStripped)
            watchLaterStripped = true
        }
        prefs.saveVideoZoomChoice(remembered, currentPercent)
        dialog.dismiss()
    }

    refreshRememberState()
    updateValue(previousPercent, preview = false)
    showWidePlayerDialog(dialog, videoAdjustmentDialogLayout().copy(maxWidthDp = VIDEO_ZOOM_DIALOG_MAX_WIDTH_DP))
    controls.adjustmentSeekBar.post { controls.adjustmentSeekBar.requestFocus() }
}
