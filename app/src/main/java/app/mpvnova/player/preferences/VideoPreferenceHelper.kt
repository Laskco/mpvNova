package app.mpvnova.player.preferences

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.AUTO_REFRESH_RATE_DELAY_OPTIONS_MS
import app.mpvnova.player.AutoRefreshRateMode
import app.mpvnova.player.FilePickerDialogFragment
import app.mpvnova.player.HDR_TARGET_PEAK_VALUES
import app.mpvnova.player.HdrComputePeakMode
import app.mpvnova.player.HdrToneMappingAlgorithm
import app.mpvnova.player.MPV_VIEW_VO_GPU_NEXT
import app.mpvnova.player.PREF_AUTO_REFRESH_RATE_DELAY_MS
import app.mpvnova.player.PREF_AUTO_REFRESH_RATE_MODE
import app.mpvnova.player.PREF_HDR_COMPUTE_PEAK
import app.mpvnova.player.PREF_HDR_TARGET_PEAK
import app.mpvnova.player.PREF_HDR_TONE_MAPPING
import app.mpvnova.player.PREF_VIDEO_DEINTERLACE
import app.mpvnova.player.PREF_VIDEO_FILTER_PRESET
import app.mpvnova.player.R
import app.mpvnova.player.ShaderImportRequest
import app.mpvnova.player.ShaderManagerDialog
import app.mpvnova.player.UserShaderManager
import app.mpvnova.player.Utils
import app.mpvnova.player.VideoDeinterlaceMode
import app.mpvnova.player.VideoFilterPreset
import app.mpvnova.player.autoRefreshRateDelayMs
import app.mpvnova.player.autoRefreshRateMode
import app.mpvnova.player.effectiveVideoFilterPresetId
import app.mpvnova.player.formatHdrTargetPeakLabel
import app.mpvnova.player.formatHdrToneMappingSummary
import app.mpvnova.player.formatRefreshRateDelayLabel
import app.mpvnova.player.hasCustomHdrToneMapping
import app.mpvnova.player.hdrComputePeakMode
import app.mpvnova.player.hdrTargetPeak
import app.mpvnova.player.hdrToneMappingAlgorithm
import app.mpvnova.player.isSeamlessRefreshRateSupported
import app.mpvnova.player.resolveConfiguredStartupVo
import app.mpvnova.player.shaderImportUrisFromResult
import app.mpvnova.player.videoDeinterlaceMode
import app.mpvnova.player.writeVideoFilterPreset
import java.io.File

internal class VideoPreferenceHelper(
    private val fragment: PreferenceFragmentCompat,
) {
    private var shaderImportCallback: ((ShaderImportRequest) -> Unit)? = null
    private val shaderDocumentPicker =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            shaderImportCallback?.invoke(ShaderImportRequest(uri?.let(::listOf).orEmpty(), standalone = true))
            shaderImportCallback = null
        }

    fun bindPreferences() {
        registerPickerResultListeners()
        bindVideoFilterPresetPreference()
        bindDeinterlacePreference()
        bindShaderManagerPreference()
        bindDisplayAndHdrPreferences(fragment)
    }

    private fun registerPickerResultListeners() {
        val fm = fragment.childFragmentManager
        fm.setFragmentResultListener(REQUEST_SHADER_FILES, fragment) { _, bundle ->
            val (resultCode, data) = FilePickerDialogFragment.toActivityResult(bundle)
            shaderImportCallback?.invoke(
                ShaderImportRequest(shaderImportUrisFromResult(resultCode, data), standalone = true),
            )
            shaderImportCallback = null
        }
        fm.setFragmentResultListener(REQUEST_SHADER_FOLDER, fragment) { _, bundle ->
            val (resultCode, data) = FilePickerDialogFragment.toActivityResult(bundle)
            val folder = shaderImportUrisFromResult(resultCode, data)
                .singleOrNull()
                ?.path
                ?.let(::File)
            val uris = folder?.let { selected ->
                UserShaderManager.rememberFolder(fragment.requireContext(), Uri.fromFile(selected))
                UserShaderManager.shaderUrisInDirectory(selected)
            }.orEmpty()
            shaderImportCallback?.invoke(ShaderImportRequest(uris, standalone = false))
            shaderImportCallback = null
        }
    }

    private fun bindVideoFilterPresetPreference() {
        val preference = fragment.findPreference<Preference>(PREF_VIDEO_FILTER_PRESET) ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext())
        fun selectedPreset(): VideoFilterPreset? = VideoFilterPreset.fromPref(
            effectiveVideoFilterPresetId(prefs),
        )
        fun updateSummary() {
            val preset = selectedPreset()
            preference.summary = if (preset != null) {
                fragment.getString(preset.titleRes)
            } else {
                fragment.getString(R.string.video_filter_preset_custom)
            }
        }
        updateSummary()
        preference.setOnPreferenceClickListener {
            val selected = selectedPreset()
            fragment.showSettingsChoiceDialog(
                fragment.getString(R.string.video_filter_presets_title),
                VideoFilterPreset.entries.map { preset ->
                    SettingsChoiceItem(
                        title = fragment.getString(preset.titleRes),
                        detail = fragment.getString(preset.detailRes),
                        checked = preset == selected,
                    ) {
                        writeVideoFilterPreset(prefs, preset)
                        updateSummary()
                    }
                },
            )
            true
        }
    }

    private fun bindDeinterlacePreference() {
        val preference = fragment.findPreference<Preference>(PREF_VIDEO_DEINTERLACE) ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext())
        fun updateSummary() {
            preference.summary = fragment.getString(prefs.videoDeinterlaceMode().titleRes)
        }
        updateSummary()
        preference.setOnPreferenceClickListener {
            val selected = prefs.videoDeinterlaceMode()
            fragment.requireActivity().showSettingsChoiceDialog(
                title = fragment.getString(R.string.pref_video_deinterlace_title),
                items = VideoDeinterlaceMode.entries.map { mode ->
                    SettingsChoiceItem(
                        title = fragment.getString(mode.titleRes),
                        detail = fragment.getString(mode.detailRes),
                        checked = mode == selected,
                    ) {
                        prefs.edit().putString(PREF_VIDEO_DEINTERLACE, mode.prefValue).apply()
                        updateSummary()
                    }
                },
                message = fragment.getString(R.string.pref_video_deinterlace_summary),
            )
            true
        }
    }

    private fun bindShaderManagerPreference() {
        val shaderPreference = fragment.findPreference<Preference>("managed_shaders") ?: return
        fun updateSummary() {
            val context = fragment.requireContext()
            val shaders = UserShaderManager.shaders(context)
            shaderPreference.summary = if (UserShaderManager.isEnabled(context)) {
                fragment.getString(R.string.shader_status, shaders.count { it.enabled }, shaders.size)
            } else {
                fragment.getString(R.string.shader_status_manager_off, shaders.size)
            }
        }
        updateSummary()
        shaderPreference.setOnPreferenceClickListener {
            ShaderManagerDialog(
                activity = fragment.requireActivity() as AppCompatActivity,
                requestImport = ::requestShaderImport,
                onChanged = { if (fragment.isAdded) updateSummary() },
            ).show()
            true
        }
    }

    private fun requestShaderImport(callback: (ShaderImportRequest) -> Unit) {
        fragment.showSettingsChoiceDialog(
            fragment.getString(R.string.shader_import_choose_source),
            listOf(
                SettingsChoiceItem(title = fragment.getString(R.string.action_pick_file_old)) {
                    shaderImportCallback = callback
                    FilePickerDialogFragment.show(
                        fragmentManager = fragment.childFragmentManager,
                        title = fragment.getString(R.string.shader_import_files),
                        mode = FilePickerDialogFragment.MODE_SHADER_FILE_PICKER,
                        requestKey = REQUEST_SHADER_FILES,
                    )
                },
                SettingsChoiceItem(title = fragment.getString(R.string.action_open_url)) {
                    showShaderUrlDialog(callback)
                },
                SettingsChoiceItem(title = fragment.getString(R.string.action_open_doc)) {
                    shaderImportCallback = callback
                    try {
                        shaderDocumentPicker.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        shaderImportCallback = null
                        Toast.makeText(
                            fragment.requireContext(),
                            R.string.storage_browser_unavailable,
                            Toast.LENGTH_LONG,
                        ).show()
                        callback(ShaderImportRequest(emptyList(), standalone = true))
                    }
                },
                SettingsChoiceItem(title = fragment.getString(R.string.shader_import_folder)) {
                    shaderImportCallback = callback
                    FilePickerDialogFragment.show(
                        fragmentManager = fragment.childFragmentManager,
                        title = fragment.getString(R.string.shader_import_folder),
                        mode = FilePickerDialogFragment.MODE_FOLDER_PICKER,
                        requestKey = REQUEST_SHADER_FOLDER,
                    )
                },
            ),
        )
    }

    private fun showShaderUrlDialog(callback: (ShaderImportRequest) -> Unit) {
        val helper = Utils.OpenUrlDialog(fragment.requireContext())
        helper.setOnConfirmListener { url ->
            val intent = Intent().putExtra("path", url)
            callback(
                ShaderImportRequest(
                    shaderImportUrisFromResult(Activity.RESULT_OK, intent),
                    standalone = true,
                ),
            )
        }
        helper.create().apply {
            show()
            styleAsTvPanel()
        }
    }

    private companion object {
        const val REQUEST_SHADER_FILES = "mpvnova.shader_files_picker"
        const val REQUEST_SHADER_FOLDER = "mpvnova.shader_folder_picker"
    }
}

private fun bindDisplayAndHdrPreferences(fragment: PreferenceFragmentCompat) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext())
    val modePref = fragment.findPreference<Preference>(PREF_AUTO_REFRESH_RATE_MODE)
    val delayPref = fragment.findPreference<Preference>(PREF_AUTO_REFRESH_RATE_DELAY_MS)

    fun refreshAfrSummaries() {
        val mode = prefs.autoRefreshRateMode()
        modePref?.summary = fragment.getString(mode.titleRes)
        delayPref?.isEnabled = mode == AutoRefreshRateMode.ALWAYS
        delayPref?.summary = formatRefreshRateDelayLabel(fragment.requireContext(), prefs.autoRefreshRateDelayMs())
    }
    refreshAfrSummaries()

    modePref?.setOnPreferenceClickListener {
        val selected = prefs.autoRefreshRateMode()
        val seamlessSupported = isSeamlessRefreshRateSupported()
        fragment.showSettingsChoiceDialog(
            title = fragment.getString(R.string.pref_auto_refresh_rate_title),
            message = fragment.getString(R.string.pref_auto_refresh_rate_summary),
            items = AutoRefreshRateMode.entries.map { mode ->
                val enabled = mode != AutoRefreshRateMode.SEAMLESS || seamlessSupported
                val detail = if (!enabled) {
                    fragment.getString(R.string.afr_mode_seamless_requires_android12)
                } else {
                    fragment.getString(mode.detailRes)
                }
                SettingsChoiceItem(
                    title = fragment.getString(mode.titleRes),
                    detail = detail,
                    checked = mode == selected,
                    enabled = enabled,
                ) {
                    prefs.edit().putString(PREF_AUTO_REFRESH_RATE_MODE, mode.prefValue).apply()
                    refreshAfrSummaries()
                }
            },
        )
        true
    }

    delayPref?.setOnPreferenceClickListener {
        val selected = prefs.autoRefreshRateDelayMs()
        fragment.showSettingsChoiceDialog(
            title = fragment.getString(R.string.pref_auto_refresh_rate_delay_title),
            message = fragment.getString(R.string.pref_auto_refresh_rate_delay_summary),
            items = AUTO_REFRESH_RATE_DELAY_OPTIONS_MS.map { delayMs ->
                SettingsChoiceItem(
                    title = formatRefreshRateDelayLabel(fragment.requireContext(), delayMs),
                    detail = fragment.getString(
                        if (delayMs == 0) R.string.afr_delay_off_detail else R.string.afr_delay_pause_detail,
                    ),
                    checked = delayMs == selected,
                ) {
                    prefs.edit().putInt(PREF_AUTO_REFRESH_RATE_DELAY_MS, delayMs).apply()
                    refreshAfrSummaries()
                }
            },
        )
        true
    }

    bindHdrToneMappingPreference(fragment, prefs)
}

private fun bindHdrToneMappingPreference(
    fragment: PreferenceFragmentCompat,
    prefs: android.content.SharedPreferences,
) {
    val hdrPref = fragment.findPreference<Preference>(PREF_HDR_TONE_MAPPING) ?: return
    fun updateSummary() {
        hdrPref.summary = formatHdrToneMappingSummary(fragment.requireContext(), prefs)
    }
    updateSummary()
    hdrPref.setOnPreferenceClickListener {
        showHdrToneMappingSettingsHub(fragment, prefs, ::updateSummary)
        true
    }
}

private fun showHdrToneMappingSettingsHub(
    fragment: PreferenceFragmentCompat,
    prefs: android.content.SharedPreferences,
    onUpdated: () -> Unit,
) {
    val ctx = fragment.requireContext()
    val items = buildList {
        add(
            SettingsChoiceItem(
                title = fragment.getString(R.string.hdr_tone_mapping_algorithm_title),
                detail = fragment.getString(prefs.hdrToneMappingAlgorithm().titleRes),
            ) {
                showHdrAlgorithmSettingsPicker(fragment, prefs, onUpdated)
            },
        )
        add(
            SettingsChoiceItem(
                title = fragment.getString(R.string.hdr_target_peak_title),
                detail = formatHdrTargetPeakLabel(ctx, prefs.hdrTargetPeak()),
            ) {
                showHdrTargetPeakSettingsPicker(fragment, prefs, onUpdated)
            },
        )
        add(
            SettingsChoiceItem(
                title = fragment.getString(R.string.hdr_compute_peak_title),
                detail = fragment.getString(prefs.hdrComputePeakMode().titleRes),
            ) {
                showHdrComputePeakSettingsPicker(fragment, prefs, onUpdated)
            },
        )
        if (prefs.hasCustomHdrToneMapping()) {
            add(
                SettingsChoiceItem(
                    title = fragment.getString(R.string.dialog_reset),
                    detail = fragment.getString(R.string.hdr_tone_mapping_reset_detail),
                ) {
                    prefs.edit()
                        .remove(PREF_HDR_TONE_MAPPING)
                        .remove(PREF_HDR_TARGET_PEAK)
                        .remove(PREF_HDR_COMPUTE_PEAK)
                        .apply()
                    onUpdated()
                    if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated)
                },
            )
        }
    }
    fragment.showSettingsChoiceDialog(
        title = fragment.getString(R.string.pref_hdr_tone_mapping_title),
        message = fragment.getString(R.string.pref_hdr_tone_mapping_summary),
        items = items,
    )
}

private fun showHdrAlgorithmSettingsPicker(
    fragment: PreferenceFragmentCompat,
    prefs: android.content.SharedPreferences,
    onUpdated: () -> Unit,
) {
    val selected = prefs.hdrToneMappingAlgorithm()
    val configuredVo = resolveConfiguredStartupVo(fragment.requireContext(), prefs)
    val usingGpuNext = configuredVo.startsWith(MPV_VIEW_VO_GPU_NEXT)
    fragment.showSettingsChoiceDialog(
        title = fragment.getString(R.string.hdr_tone_mapping_algorithm_title),
        message = fragment.getString(R.string.hdr_tone_mapping_algorithm_summary),
        onCancel = { if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated) },
        items = HdrToneMappingAlgorithm.entries
            .filter { !it.gpuNextOnly || usingGpuNext || it == selected }
            .map { algo ->
                SettingsChoiceItem(
                    title = fragment.getString(algo.titleRes),
                    detail = fragment.getString(algo.detailRes),
                    checked = algo == selected,
                ) {
                    prefs.edit().apply {
                        if (algo.prefValue.isEmpty()) remove(PREF_HDR_TONE_MAPPING)
                        else putString(PREF_HDR_TONE_MAPPING, algo.prefValue)
                    }.apply()
                    onUpdated()
                    if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated)
                }
            },
    )
}

private fun showHdrTargetPeakSettingsPicker(
    fragment: PreferenceFragmentCompat,
    prefs: android.content.SharedPreferences,
    onUpdated: () -> Unit,
) {
    val ctx = fragment.requireContext()
    val selected = prefs.hdrTargetPeak()
    fragment.showSettingsChoiceDialog(
        title = fragment.getString(R.string.hdr_target_peak_title),
        message = fragment.getString(R.string.hdr_target_peak_summary),
        onCancel = { if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated) },
        items = HDR_TARGET_PEAK_VALUES.map { peak ->
            val detail = when (peak) {
                "" -> fragment.getString(R.string.hdr_target_peak_default_detail)
                "auto" -> fragment.getString(R.string.hdr_target_peak_auto_detail)
                else -> fragment.getString(R.string.hdr_target_peak_nits_detail, peak)
            }
            SettingsChoiceItem(
                title = formatHdrTargetPeakLabel(ctx, peak),
                detail = detail,
                checked = peak == selected,
            ) {
                prefs.edit().apply {
                    if (peak.isEmpty()) remove(PREF_HDR_TARGET_PEAK) else putString(PREF_HDR_TARGET_PEAK, peak)
                }.apply()
                onUpdated()
                if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated)
            }
        },
    )
}

private fun showHdrComputePeakSettingsPicker(
    fragment: PreferenceFragmentCompat,
    prefs: android.content.SharedPreferences,
    onUpdated: () -> Unit,
) {
    val selected = prefs.hdrComputePeakMode()
    fragment.showSettingsChoiceDialog(
        title = fragment.getString(R.string.hdr_compute_peak_title),
        message = fragment.getString(R.string.hdr_compute_peak_summary),
        onCancel = { if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated) },
        items = HdrComputePeakMode.entries.map { mode ->
            SettingsChoiceItem(
                title = fragment.getString(mode.titleRes),
                detail = fragment.getString(mode.detailRes),
                checked = mode == selected,
            ) {
                prefs.edit().apply {
                    if (mode.prefValue.isEmpty()) remove(PREF_HDR_COMPUTE_PEAK)
                    else putString(PREF_HDR_COMPUTE_PEAK, mode.prefValue)
                }.apply()
                onUpdated()
                if (fragment.isAdded) showHdrToneMappingSettingsHub(fragment, prefs, onUpdated)
            }
        },
    )
}
