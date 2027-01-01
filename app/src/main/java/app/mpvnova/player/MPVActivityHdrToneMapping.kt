package app.mpvnova.player

import androidx.preference.PreferenceManager

private const val HDR_HUB_ALGORITHM = "algorithm"
private const val HDR_HUB_TARGET_PEAK = "target_peak"
private const val HDR_HUB_COMPUTE_PEAK = "compute_peak"
private const val HDR_HUB_RESET = "reset"

internal fun MPVActivity.hdrToneMappingDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return formatHdrToneMappingSummary(this, prefs)
}

internal fun MPVActivity.isHdrToneMappingCustomized(): Boolean {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return prefs.hasCustomHdrToneMapping()
}

internal fun MPVActivity.openHdrToneMappingPanel(initialFocusValue: String = "") {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val algo = prefs.hdrToneMappingAlgorithm()
    val peak = prefs.hdrTargetPeak()
    val compute = prefs.hdrComputePeakMode()
    val choices = buildList {
        add(
            PlayerPanelChoice(
                value = HDR_HUB_ALGORITHM,
                title = getString(R.string.hdr_tone_mapping_algorithm_title),
                detail = getString(algo.titleRes),
            ),
        )
        add(
            PlayerPanelChoice(
                value = HDR_HUB_TARGET_PEAK,
                title = getString(R.string.hdr_target_peak_title),
                detail = formatHdrTargetPeakLabel(this@openHdrToneMappingPanel, peak),
            ),
        )
        add(
            PlayerPanelChoice(
                value = HDR_HUB_COMPUTE_PEAK,
                title = getString(R.string.hdr_compute_peak_title),
                detail = getString(compute.titleRes),
            ),
        )
        if (prefs.hasCustomHdrToneMapping()) {
            add(
                PlayerPanelChoice(
                    value = HDR_HUB_RESET,
                    title = getString(R.string.dialog_reset),
                    detail = getString(R.string.hdr_tone_mapping_reset_detail),
                ),
            )
        }
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_video,
        titleRes = R.string.pref_hdr_tone_mapping_title,
        summaryRes = R.string.pref_hdr_tone_mapping_summary,
        choices = choices,
        selectedValue = "",
        dismissOnSelection = true,
        initialFocusValue = initialFocusValue,
        suppressDrawerReopenFor = { true },
    ) { value ->
        when (value) {
            HDR_HUB_ALGORITHM -> pickHdrToneMappingAlgorithm()
            HDR_HUB_TARGET_PEAK -> pickHdrTargetPeak()
            HDR_HUB_COMPUTE_PEAK -> pickHdrComputePeak()
            HDR_HUB_RESET -> {
                resetHdrToneMappingToDefault()
                openHdrToneMappingPanel(HDR_HUB_ALGORITHM)
            }
        }
    }
}

private fun MPVActivity.pickHdrToneMappingAlgorithm() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = prefs.hdrToneMappingAlgorithm()
    val usingGpuNext = (mpvGetPropertyString("current-vo")?.takeIf { it.isNotBlank() } ?: player.requestedVideoOutput)
        .trim()
        .lowercase()
        .startsWith(MPV_VIEW_VO_GPU_NEXT)
    val choices = HdrToneMappingAlgorithm.entries
        .filter { !it.gpuNextOnly || usingGpuNext || it == selected }
        .map { algo ->
            PlayerPanelChoice(
                value = algo.prefValue,
                title = getString(algo.titleRes),
                detail = getString(algo.detailRes),
            )
        }
    openPlayerChoicePanel(
        eyebrowRes = R.string.pref_hdr_tone_mapping_title,
        titleRes = R.string.hdr_tone_mapping_algorithm_title,
        summaryRes = R.string.hdr_tone_mapping_algorithm_summary,
        choices = choices,
        selectedValue = selected.prefValue,
        onDismissReturn = { openHdrToneMappingPanel(HDR_HUB_ALGORITHM) },
    ) { value ->
        setHdrToneMappingAlgorithm(value)
    }
}

private fun MPVActivity.pickHdrTargetPeak() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = prefs.hdrTargetPeak()
    val choices = HDR_TARGET_PEAK_VALUES.map { peak ->
        val detail = when (peak) {
            "" -> getString(R.string.hdr_target_peak_default_detail)
            "auto" -> getString(R.string.hdr_target_peak_auto_detail)
            else -> getString(R.string.hdr_target_peak_nits_detail, peak)
        }
        PlayerPanelChoice(
            value = peak,
            title = formatHdrTargetPeakLabel(this, peak),
            detail = detail,
        )
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.pref_hdr_tone_mapping_title,
        titleRes = R.string.hdr_target_peak_title,
        summaryRes = R.string.hdr_target_peak_summary,
        choices = choices,
        selectedValue = selected,
        onDismissReturn = { openHdrToneMappingPanel(HDR_HUB_TARGET_PEAK) },
    ) { value ->
        setHdrTargetPeak(value)
    }
}

private fun MPVActivity.pickHdrComputePeak() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = prefs.hdrComputePeakMode()
    val choices = HdrComputePeakMode.entries.map { mode ->
        PlayerPanelChoice(
            value = mode.prefValue,
            title = getString(mode.titleRes),
            detail = getString(mode.detailRes),
        )
    }
    openPlayerChoicePanel(
        eyebrowRes = R.string.pref_hdr_tone_mapping_title,
        titleRes = R.string.hdr_compute_peak_title,
        summaryRes = R.string.hdr_compute_peak_summary,
        choices = choices,
        selectedValue = selected.prefValue,
        onDismissReturn = { openHdrToneMappingPanel(HDR_HUB_COMPUTE_PEAK) },
    ) { value ->
        setHdrComputePeak(value)
    }
}

private fun MPVActivity.setHdrToneMappingAlgorithm(value: String) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    prefs.edit().apply {
        if (value.isBlank()) remove(PREF_HDR_TONE_MAPPING) else putString(PREF_HDR_TONE_MAPPING, value)
    }.apply()
    val runtimeValue = value.ifBlank {
        applicationContext.mpvConfOption("tone-mapping") ?: "auto"
    }
    setRuntimeOption("tone-mapping", runtimeValue)
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
    showToast(
        getString(R.string.hdr_tone_mapping_algorithm_title),
        getString(HdrToneMappingAlgorithm.fromPref(value).titleRes),
    )
}

private fun MPVActivity.setHdrTargetPeak(value: String) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    prefs.edit().apply {
        if (value.isBlank()) remove(PREF_HDR_TARGET_PEAK) else putString(PREF_HDR_TARGET_PEAK, value)
    }.apply()
    val runtimeValue = value.ifBlank {
        applicationContext.mpvConfOption("target-peak") ?: "auto"
    }
    setRuntimeOption("target-peak", runtimeValue)
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
    showToast(
        getString(R.string.hdr_target_peak_title),
        formatHdrTargetPeakLabel(this, value),
    )
}

private fun MPVActivity.setHdrComputePeak(value: String) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    prefs.edit().apply {
        if (value.isBlank()) remove(PREF_HDR_COMPUTE_PEAK) else putString(PREF_HDR_COMPUTE_PEAK, value)
    }.apply()
    val runtimeValue = value.ifBlank {
        // profile=fast sets hdr-compute-peak=no by default unless mpv.conf overrides it.
        applicationContext.mpvConfOption("hdr-compute-peak") ?: "no"
    }
    setRuntimeOption("hdr-compute-peak", runtimeValue)
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
    showToast(
        getString(R.string.hdr_compute_peak_title),
        getString(HdrComputePeakMode.fromPref(value).titleRes),
    )
}

private fun MPVActivity.resetHdrToneMappingToDefault() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    prefs.edit()
        .remove(PREF_HDR_TONE_MAPPING)
        .remove(PREF_HDR_TARGET_PEAK)
        .remove(PREF_HDR_COMPUTE_PEAK)
        .apply()
    val confOptions = applicationContext.mpvConfOptions()
    setRuntimeOption("tone-mapping", confOptions["tone-mapping"] ?: "auto")
    setRuntimeOption("target-peak", confOptions["target-peak"] ?: "auto")
    setRuntimeOption("hdr-compute-peak", confOptions["hdr-compute-peak"] ?: "no")
    refreshAllFilterTints()
    refreshDrawerRowsIfVisible(DrawerTab.VIDEO)
    showToast(getString(R.string.pref_hdr_tone_mapping_title), getString(R.string.video_processing_default))
}
