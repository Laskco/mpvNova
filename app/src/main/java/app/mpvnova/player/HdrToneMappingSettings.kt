package app.mpvnova.player

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes

internal const val PREF_HDR_TONE_MAPPING = "video_hdr_tone_mapping"
internal const val PREF_HDR_TARGET_PEAK = "video_hdr_target_peak"
internal const val PREF_HDR_COMPUTE_PEAK = "video_hdr_compute_peak"

internal enum class HdrToneMappingAlgorithm(
    val prefValue: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val detailRes: Int,
    val gpuNextOnly: Boolean = false,
) {
    DEFAULT(
        prefValue = "",
        titleRes = R.string.video_processing_default,
        detailRes = R.string.hdr_tone_mapping_default_detail,
    ),
    AUTO(
        prefValue = "auto",
        titleRes = R.string.hdr_tone_mapping_auto_title,
        detailRes = R.string.hdr_tone_mapping_auto_detail,
    ),
    SPLINE(
        prefValue = "spline",
        titleRes = R.string.hdr_tone_mapping_spline_title,
        detailRes = R.string.hdr_tone_mapping_spline_detail,
        gpuNextOnly = true,
    ),
    BT2446A(
        prefValue = "bt.2446a",
        titleRes = R.string.hdr_tone_mapping_bt2446a_title,
        detailRes = R.string.hdr_tone_mapping_bt2446a_detail,
    ),
    ST2094_40(
        prefValue = "st2094-40",
        titleRes = R.string.hdr_tone_mapping_st2094_title,
        detailRes = R.string.hdr_tone_mapping_st2094_detail,
        gpuNextOnly = true,
    ),
    HABLE(
        prefValue = "hable",
        titleRes = R.string.hdr_tone_mapping_hable_title,
        detailRes = R.string.hdr_tone_mapping_hable_detail,
    ),
    REINHARD(
        prefValue = "reinhard",
        titleRes = R.string.hdr_tone_mapping_reinhard_title,
        detailRes = R.string.hdr_tone_mapping_reinhard_detail,
    ),
    MOBIUS(
        prefValue = "mobius",
        titleRes = R.string.hdr_tone_mapping_mobius_title,
        detailRes = R.string.hdr_tone_mapping_mobius_detail,
    ),
    CLIP(
        prefValue = "clip",
        titleRes = R.string.hdr_tone_mapping_clip_title,
        detailRes = R.string.hdr_tone_mapping_clip_detail,
    );

    companion object {
        fun fromPref(value: String?): HdrToneMappingAlgorithm =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

internal enum class HdrComputePeakMode(
    val prefValue: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val detailRes: Int,
) {
    DEFAULT(
        prefValue = "",
        titleRes = R.string.video_processing_default,
        detailRes = R.string.hdr_compute_peak_default_detail,
    ),
    AUTO(
        prefValue = "auto",
        titleRes = R.string.hdr_compute_peak_auto_title,
        detailRes = R.string.hdr_compute_peak_auto_detail,
    ),
    ON(
        prefValue = "yes",
        titleRes = R.string.status_on,
        detailRes = R.string.hdr_compute_peak_on_detail,
    ),
    OFF(
        prefValue = "no",
        titleRes = R.string.status_off,
        detailRes = R.string.hdr_compute_peak_off_detail,
    );

    companion object {
        fun fromPref(value: String?): HdrComputePeakMode =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

internal val HDR_TARGET_PEAK_VALUES = listOf(
    "",
    "auto",
    "100",
    "150",
    "200",
    "250",
    "300",
    "400",
    "500",
    "600",
    "800",
    "1000",
)

internal fun SharedPreferences.hdrToneMappingAlgorithm(): HdrToneMappingAlgorithm =
    HdrToneMappingAlgorithm.fromPref(getString(PREF_HDR_TONE_MAPPING, ""))

internal fun SharedPreferences.hdrTargetPeak(): String {
    val raw = getString(PREF_HDR_TARGET_PEAK, "").orEmpty()
    return if (raw in HDR_TARGET_PEAK_VALUES) raw else ""
}

internal fun SharedPreferences.hdrComputePeakMode(): HdrComputePeakMode =
    HdrComputePeakMode.fromPref(getString(PREF_HDR_COMPUTE_PEAK, ""))

internal fun SharedPreferences.hasCustomHdrToneMapping(): Boolean =
    hdrToneMappingAlgorithm() != HdrToneMappingAlgorithm.DEFAULT ||
        hdrTargetPeak().isNotEmpty() ||
        hdrComputePeakMode() != HdrComputePeakMode.DEFAULT

internal fun formatHdrTargetPeakLabel(context: Context, value: String): String = when (value) {
    "" -> context.getString(R.string.video_processing_default)
    "auto" -> context.getString(R.string.hdr_tone_mapping_auto_title)
    else -> context.getString(R.string.hdr_target_peak_nits, value)
}

internal fun formatHdrToneMappingSummary(context: Context, prefs: SharedPreferences): String {
    val algo = prefs.hdrToneMappingAlgorithm()
    val peak = prefs.hdrTargetPeak()
    val compute = prefs.hdrComputePeakMode()
    if (algo == HdrToneMappingAlgorithm.DEFAULT && peak.isEmpty() && compute == HdrComputePeakMode.DEFAULT) {
        return context.getString(R.string.video_processing_default)
    }
    val parts = mutableListOf<String>()
    if (algo != HdrToneMappingAlgorithm.DEFAULT) {
        parts += context.getString(algo.titleRes)
    }
    if (peak.isNotEmpty()) {
        parts += formatHdrTargetPeakLabel(context, peak)
    }
    if (compute != HdrComputePeakMode.DEFAULT) {
        parts += context.getString(R.string.hdr_compute_peak_compact, context.getString(compute.titleRes))
    }
    return parts.joinToString(" · ")
}

internal fun MPVView.applyHdrToneMappingStartupOptions(prefs: SharedPreferences) {
    val algo = prefs.hdrToneMappingAlgorithm()
    if (algo != HdrToneMappingAlgorithm.DEFAULT) {
        mpvSetOptionString("tone-mapping", algo.prefValue)
    }
    val peak = prefs.hdrTargetPeak()
    if (peak.isNotEmpty()) {
        mpvSetOptionString("target-peak", peak)
    }
    val compute = prefs.hdrComputePeakMode()
    if (compute != HdrComputePeakMode.DEFAULT) {
        mpvSetOptionString("hdr-compute-peak", compute.prefValue)
    }
}
