package app.mpvnova.player

internal class VideoAdjustmentState {
    var playerScreenBrightnessActive = false
    var rememberPlayerScreenBrightness = false
    var playerScreenBrightnessPercent = DEFAULT_PLAYER_SCREEN_BRIGHTNESS_PERCENT

    var rememberVideoBrightness = false
    var videoBrightnessValue = VIDEO_ADJUSTMENT_DEFAULT_INT
    var rememberVideoContrast = false
    var videoContrastValue = VIDEO_ADJUSTMENT_DEFAULT_INT
    var rememberVideoGamma = false
    var videoGammaValue = VIDEO_ADJUSTMENT_DEFAULT_INT
    var rememberVideoSaturation = false
    var videoSaturationValue = VIDEO_ADJUSTMENT_DEFAULT_INT
    var rememberVideoHue = false
    var videoHueValue = VIDEO_ADJUSTMENT_DEFAULT_INT

    var videoFilterPresetId = VideoFilterPreset.NONE.prefValue

    fun readAdjustments(
        getRemember: (String) -> Boolean,
        getValue: (String) -> Int,
    ) {
        rememberVideoBrightness = getRemember(VIDEO_BRIGHTNESS_ADJUSTMENT.rememberKey)
        videoBrightnessValue = getValue(VIDEO_BRIGHTNESS_ADJUSTMENT.valueKey).coerceVideoAdjustment()
        rememberVideoContrast = getRemember(VIDEO_CONTRAST_ADJUSTMENT.rememberKey)
        videoContrastValue = getValue(VIDEO_CONTRAST_ADJUSTMENT.valueKey).coerceVideoAdjustment()
        rememberVideoGamma = getRemember(VIDEO_GAMMA_ADJUSTMENT.rememberKey)
        videoGammaValue = getValue(VIDEO_GAMMA_ADJUSTMENT.valueKey).coerceVideoAdjustment()
        rememberVideoSaturation = getRemember(VIDEO_SATURATION_ADJUSTMENT.rememberKey)
        videoSaturationValue = getValue(VIDEO_SATURATION_ADJUSTMENT.valueKey).coerceVideoAdjustment()
        rememberVideoHue = getRemember(VIDEO_HUE_ADJUSTMENT.rememberKey)
        videoHueValue = getValue(VIDEO_HUE_ADJUSTMENT.valueKey).coerceVideoAdjustment()
    }

    fun isRemembered(spec: VideoAdjustmentSpec): Boolean = when (spec) {
        VIDEO_BRIGHTNESS_ADJUSTMENT -> rememberVideoBrightness
        VIDEO_CONTRAST_ADJUSTMENT -> rememberVideoContrast
        VIDEO_GAMMA_ADJUSTMENT -> rememberVideoGamma
        VIDEO_SATURATION_ADJUSTMENT -> rememberVideoSaturation
        VIDEO_HUE_ADJUSTMENT -> rememberVideoHue
        else -> false
    }

    fun rememberedValue(spec: VideoAdjustmentSpec): Int = when (spec) {
        VIDEO_BRIGHTNESS_ADJUSTMENT -> videoBrightnessValue
        VIDEO_CONTRAST_ADJUSTMENT -> videoContrastValue
        VIDEO_GAMMA_ADJUSTMENT -> videoGammaValue
        VIDEO_SATURATION_ADJUSTMENT -> videoSaturationValue
        VIDEO_HUE_ADJUSTMENT -> videoHueValue
        else -> VIDEO_ADJUSTMENT_DEFAULT_INT
    }

    fun effectiveValue(spec: VideoAdjustmentSpec): Int =
        if (isRemembered(spec)) rememberedValue(spec) else VIDEO_ADJUSTMENT_DEFAULT_INT

    fun setRemembered(spec: VideoAdjustmentSpec, remember: Boolean, value: Int) {
        when (spec) {
            VIDEO_BRIGHTNESS_ADJUSTMENT -> {
                rememberVideoBrightness = remember
                videoBrightnessValue = value
            }
            VIDEO_CONTRAST_ADJUSTMENT -> {
                rememberVideoContrast = remember
                videoContrastValue = value
            }
            VIDEO_GAMMA_ADJUSTMENT -> {
                rememberVideoGamma = remember
                videoGammaValue = value
            }
            VIDEO_SATURATION_ADJUSTMENT -> {
                rememberVideoSaturation = remember
                videoSaturationValue = value
            }
            VIDEO_HUE_ADJUSTMENT -> {
                rememberVideoHue = remember
                videoHueValue = value
            }
        }
    }

    private fun Int.coerceVideoAdjustment(): Int =
        coerceIn(VIDEO_ADJUSTMENT_MIN_INT, VIDEO_ADJUSTMENT_MAX_INT)
}
