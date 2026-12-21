package app.mpvnova.player

import android.content.SharedPreferences
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager

internal const val VIDEO_PROCESSING_DEFAULT_VALUE = ""
internal const val VIDEO_PROCESSING_OFF_VALUE = "off"
internal const val PREF_VIDEO_DEINTERLACE = "video_deinterlace"
private const val MPVNOVA_DEBAND_FILTER_LABEL = "@mpvnova-deband"
private const val MPVNOVA_DEBAND_FILTER = "$MPVNOVA_DEBAND_FILTER_LABEL:gradfun=radius=12"
internal const val MPVNOVA_DEINT_FILTER_LABEL = "@mpvnova-deint"
internal const val MPVNOVA_DEINT_YADIF_BOB_FILTER = "$MPVNOVA_DEINT_FILTER_LABEL:yadif=mode=send_field"
internal const val MPVNOVA_DEINT_YADIF_FRAME_FILTER = "$MPVNOVA_DEINT_FILTER_LABEL:yadif=mode=send_frame"
private const val SCALER_PARAMETER_COUNT = 2

internal enum class VideoDeinterlaceMode(
    val prefValue: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val compactLabelRes: Int,
    @param:StringRes val detailRes: Int,
) {
    OFF(
        prefValue = "no",
        titleRes = R.string.video_processing_disabled,
        compactLabelRes = R.string.video_processing_disabled,
        detailRes = R.string.video_deinterlace_off_detail,
    ),
    AUTO(
        prefValue = "auto",
        titleRes = R.string.video_deinterlace_auto_title,
        compactLabelRes = R.string.video_deinterlace_auto_compact,
        detailRes = R.string.video_deinterlace_auto_detail,
    ),
    BWDIF(
        prefValue = "bwdif",
        titleRes = R.string.video_deinterlace_bwdif_title,
        compactLabelRes = R.string.video_deinterlace_bwdif_compact,
        detailRes = R.string.video_deinterlace_bwdif_detail,
    ),
    YADIF_BOB(
        prefValue = "yadif_bob",
        titleRes = R.string.video_deinterlace_yadif_bob_title,
        compactLabelRes = R.string.video_deinterlace_yadif_bob_compact,
        detailRes = R.string.video_deinterlace_yadif_bob_detail,
    ),
    YADIF(
        prefValue = "yadif",
        titleRes = R.string.video_deinterlace_yadif_title,
        compactLabelRes = R.string.video_deinterlace_yadif_compact,
        detailRes = R.string.video_deinterlace_yadif_detail,
    );

    companion object {
        fun fromPref(value: String?): VideoDeinterlaceMode =
            entries.firstOrNull { it.prefValue == value } ?: OFF
    }
}

internal fun SharedPreferences.videoDeinterlaceMode(): VideoDeinterlaceMode =
    VideoDeinterlaceMode.fromPref(getString(PREF_VIDEO_DEINTERLACE, VideoDeinterlaceMode.OFF.prefValue))

internal enum class VideoScalerSetting(
    val preferenceKey: String,
    val mpvProperty: String,
    @param:ArrayRes val entriesRes: Int,
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    val profileDefault: String,
) {
    UPSCALING(
        preferenceKey = "video_scale",
        mpvProperty = "scale",
        entriesRes = R.array.scaler_list,
        titleRes = R.string.pref_video_upscale_title,
        summaryRes = R.string.pref_video_upscale_summary,
        profileDefault = "bilinear",
    ),
    DOWNSCALING(
        preferenceKey = "video_downscale",
        mpvProperty = "dscale",
        entriesRes = R.array.scaler_list,
        titleRes = R.string.pref_video_downscale_title,
        summaryRes = R.string.pref_video_downscale_summary,
        profileDefault = "bilinear",
    ),
    TEMPORAL(
        preferenceKey = "video_tscale",
        mpvProperty = "tscale",
        entriesRes = R.array.temporal_scaler_list,
        titleRes = R.string.pref_video_tscale_title,
        summaryRes = R.string.pref_video_tscale_summary,
        profileDefault = "oversample",
    ),
}

internal fun MPVActivity.videoScalerDrawerValue(setting: VideoScalerSetting): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return prefs.getString(setting.preferenceKey, VIDEO_PROCESSING_DEFAULT_VALUE)
        .orEmpty()
        .ifBlank { getString(R.string.video_processing_default) }
}

internal fun MPVActivity.videoDebandingDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return when (prefs.getString("video_debanding", VIDEO_PROCESSING_DEFAULT_VALUE).orEmpty()) {
        "gradfun" -> getString(R.string.video_processing_deband_cpu)
        "gpu" -> getString(R.string.video_processing_deband_gpu)
        else -> getString(R.string.video_processing_disabled)
    }
}

internal fun MPVActivity.videoDeinterlaceDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return getString(prefs.videoDeinterlaceMode().compactLabelRes)
}

internal fun MPVActivity.videoInterpolationDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    if (!prefs.getBoolean("video_interpolation", false))
        return getString(R.string.video_processing_disabled)
    return prefs.getString("video_sync", getString(R.string.pref_video_interpolation_sync_default))
        ?: getString(R.string.pref_video_interpolation_sync_default)
}

internal fun MPVActivity.setVideoScaler(setting: VideoScalerSetting, value: String) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val previousValue = prefs.getString(setting.preferenceKey, "").orEmpty()
    prefs.edit().apply {
        if (value.isBlank()) {
            remove(setting.preferenceKey)
            remove("${setting.preferenceKey}_param1")
            remove("${setting.preferenceKey}_param2")
        } else {
            putString(setting.preferenceKey, value)
            if (value != previousValue) {
                remove("${setting.preferenceKey}_param1")
                remove("${setting.preferenceKey}_param2")
            }
        }
    }.apply()

    val confOptions by lazy(LazyThreadSafetyMode.NONE) { applicationContext.mpvConfOptions() }
    val runtimeValue = value.ifBlank {
        confOptions[setting.mpvProperty.lowercase()] ?: setting.profileDefault
    }
    setRuntimeOption(setting.mpvProperty, runtimeValue)
    applyScalerParameters(setting, prefs, confOptions)
    refreshDrawerRowsIfVisible(DrawerTab.PROCESSING)
}

private fun MPVActivity.applyScalerParameters(
    setting: VideoScalerSetting,
    prefs: SharedPreferences,
    confOptions: Map<String, String>,
) {
    for (index in 1..SCALER_PARAMETER_COUNT) {
        val preferenceValue = prefs.getString("${setting.preferenceKey}_param$index", "").orEmpty()
        val property = "${setting.mpvProperty}-param$index"
        val runtimeValue = preferenceValue.ifBlank {
            confOptions[property.lowercase()] ?: "default"
        }
        setRuntimeOption(property, runtimeValue)
    }
}

internal fun MPVActivity.setVideoDebanding(value: String) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    prefs.edit().apply {
        if (value.isBlank()) remove("video_debanding") else putString("video_debanding", value)
    }.apply()

    mpvCommand(arrayOf("vf", "remove", MPVNOVA_DEBAND_FILTER_LABEL))
    setRuntimeOption("deband", if (value == "gpu") "yes" else "no")
    if (value == "gradfun")
        mpvCommand(arrayOf("vf", "add", MPVNOVA_DEBAND_FILTER))
    refreshDrawerRowsIfVisible(DrawerTab.PROCESSING)
}

internal fun MPVActivity.setVideoDeinterlace(mode: VideoDeinterlaceMode) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    prefs.edit().putString(PREF_VIDEO_DEINTERLACE, mode.prefValue).apply()
    mpvCommand(arrayOf("vf", "remove", MPVNOVA_DEINT_FILTER_LABEL))
    when (mode) {
        VideoDeinterlaceMode.AUTO -> setRuntimeOption("deinterlace", "auto")
        VideoDeinterlaceMode.BWDIF -> setRuntimeOption("deinterlace", "yes")
        VideoDeinterlaceMode.YADIF_BOB -> {
            setRuntimeOption("deinterlace", "no")
            mpvCommand(arrayOf("vf", "add", MPVNOVA_DEINT_YADIF_BOB_FILTER))
        }
        VideoDeinterlaceMode.YADIF -> {
            setRuntimeOption("deinterlace", "no")
            mpvCommand(arrayOf("vf", "add", MPVNOVA_DEINT_YADIF_FRAME_FILTER))
        }
        VideoDeinterlaceMode.OFF -> setRuntimeOption("deinterlace", "no")
    }
    refreshDrawerRowsIfVisible(DrawerTab.PROCESSING)
}

internal fun MPVActivity.setVideoInterpolation(value: String) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val enabled = value != VIDEO_PROCESSING_OFF_VALUE
    val syncMode = resolveVideoSync(
        configuredSync = value,
        defaultSync = getString(R.string.pref_video_interpolation_sync_default),
    )
    prefs.edit().apply {
        putBoolean("video_interpolation", enabled)
        putString("video_sync", syncMode)
    }.apply()

    setRuntimeOption("video-sync", syncMode)
    setRuntimeOption("interpolation", if (enabled) "yes" else "no")
    refreshDrawerRowsIfVisible(DrawerTab.PROCESSING)
}

internal fun MPVView.applyFastDecodePreference(enabled: Boolean) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    val shieldFallback = prefs.getString(
        "shield_decoder_fallback",
        MPVView.SHIELD_DECODER_FALLBACK_DEFAULT,
    ).toHi10pFallbackTuning()
    val preservesShieldCopyTuning = isHi10pH264Video() &&
        isHi10pFallbackModeActive() &&
        shieldFallback != MPVView.SHIELD_DECODER_FALLBACK_DEFAULT

    setRuntimeOption("vd-lavc-fast", if (enabled) "yes" else "no")
    setRuntimeOption(
        "vd-lavc-skiploopfilter",
        when {
            enabled -> "nonkey"
            preservesShieldCopyTuning -> "nonref"
            else -> "default"
        },
    )
}
