package app.mpvnova.player

import androidx.annotation.StringRes
import androidx.preference.PreferenceManager.getDefaultSharedPreferences

internal data class VideoAdjustmentSpec(
    @param:StringRes val titleRes: Int,
    val property: String,
    val rememberKey: String,
    val valueKey: String
)

internal val VIDEO_BRIGHTNESS_ADJUSTMENT = VideoAdjustmentSpec(
    titleRes = R.string.video_brightness,
    property = "brightness",
    rememberKey = "remember_video_brightness",
    valueKey = "video_brightness"
)

internal val VIDEO_CONTRAST_ADJUSTMENT = VideoAdjustmentSpec(
    titleRes = R.string.contrast,
    property = "contrast",
    rememberKey = "remember_video_contrast",
    valueKey = "video_contrast"
)

internal val VIDEO_GAMMA_ADJUSTMENT = VideoAdjustmentSpec(
    titleRes = R.string.gamma,
    property = "gamma",
    rememberKey = "remember_video_gamma",
    valueKey = "video_gamma"
)

internal val VIDEO_SATURATION_ADJUSTMENT = VideoAdjustmentSpec(
    titleRes = R.string.saturation,
    property = "saturation",
    rememberKey = "remember_video_saturation",
    valueKey = "video_saturation"
)

internal val VIDEO_HUE_ADJUSTMENT = VideoAdjustmentSpec(
    titleRes = R.string.video_hue,
    property = "hue",
    rememberKey = "remember_video_hue",
    valueKey = "video_hue"
)

internal val VIDEO_FILTER_ADJUSTMENTS = arrayOf(
    VIDEO_BRIGHTNESS_ADJUSTMENT,
    VIDEO_CONTRAST_ADJUSTMENT,
    VIDEO_GAMMA_ADJUSTMENT,
    VIDEO_SATURATION_ADJUSTMENT,
    VIDEO_HUE_ADJUSTMENT,
)

internal fun MPVActivity.applyRememberedVideoAdjustments() {
    for (spec in VIDEO_FILTER_ADJUSTMENTS) {
        mpvSetPropertyInt(spec.property, videoAdjustments.effectiveValue(spec))
    }
}

internal fun MPVActivity.saveVideoAdjustmentChoice(
    spec: VideoAdjustmentSpec,
    value: Int,
    remember: Boolean
) {
    val normalizedValue = value.coerceIn(VIDEO_ADJUSTMENT_MIN_INT, VIDEO_ADJUSTMENT_MAX_INT)
    videoAdjustments.setRemembered(spec, remember, normalizedValue)

    videoAdjustments.videoFilterPresetId = VIDEO_FILTER_PRESET_CUSTOM
    getDefaultSharedPreferences(applicationContext).edit().apply {
        putBoolean(spec.rememberKey, remember)
        if (remember) {
            putInt(spec.valueKey, normalizedValue)
        } else {
            remove(spec.valueKey)
        }
        putString(PREF_VIDEO_FILTER_PRESET, VIDEO_FILTER_PRESET_CUSTOM)
    }.apply()
}
