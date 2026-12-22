package app.mpvnova.player.preferences

import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.Preference.SummaryProvider
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import app.mpvnova.player.MPVView
import app.mpvnova.player.PREF_ASS_RENDERING_MODE
import app.mpvnova.player.R
import app.mpvnova.player.assRenderingModeDescriptionRes
import app.mpvnova.player.assRenderingModeOptions
import app.mpvnova.player.decoderModeDescriptionRes
import app.mpvnova.player.migrateDeviceCompatibilityPreferences
import app.mpvnova.player.migrateRetiredPreferences
import app.mpvnova.player.normalizedAssRenderingMode
import app.mpvnova.player.normalizedPreferredDecoderMode
import app.mpvnova.player.preferredDecoderModeOptions

internal fun PreferenceFragmentCompat.migrateAdvancePreferences() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
    prefs.migrateRetiredPreferences()
    prefs.migrateDeviceCompatibilityPreferences()
}

internal fun PreferenceFragmentCompat.bindAdvancePreferences() {
    bindTrackMemorySettings()
    bindAssRenderingModePreference()
    bindPreferredDecoderPreference()
}

internal fun PreferenceFragmentCompat.handleAdvancePreferenceDialog(preference: Preference): Boolean {
    val listPref = preference as? ListPreference ?: return false
    return when (listPref.key) {
        PREF_ASS_RENDERING_MODE -> {
            showAssRenderingModeChoice(listPref)
            true
        }
        "preferred_decoder_mode" -> {
            showPreferredDecoderModeChoice(listPref)
            true
        }
        else -> false
    }
}

private fun PreferenceFragmentCompat.bindPreferredDecoderPreference() {
    val autoFallbackPref = findPreference<SwitchPreferenceCompat>("decoder_auto_fallback")
    val preferredDecoderPref = findPreference<ListPreference>("preferred_decoder_mode")
    if (preferredDecoderPref != null) {
        val (entries, values) = buildDecoderPreferenceOptions()
        preferredDecoderPref.entries = entries
        preferredDecoderPref.entryValues = values
        val stored = preferredDecoderPref.value
        val normalized = normalizedPreferredDecoderMode(stored)
        if (!stored.isNullOrBlank() && stored != normalized) {
            preferredDecoderPref.value = normalized
        }
        preferredDecoderPref.summaryProvider = SummaryProvider<ListPreference> { pref ->
            val mode = normalizedPreferredDecoderMode(pref.value)
            val entry = preferredDecoderModeOptions()
                .firstOrNull { it.value == mode }
                ?.let { getString(it.titleRes) }
                ?: getString(R.string.pref_preferred_decoder_mode_summary)
            getString(
                R.string.pref_preferred_decoder_mode_summary_format,
                entry,
                decoderModeDescription(mode),
            )
        }
        preferredDecoderPref.setOnPreferenceChangeListener { _, newValue ->
            syncDecoderDependencyStates(
                autoFallback = autoFallbackPref?.isChecked != false,
                preferredMode = newValue?.toString(),
            )
            true
        }
    }
    syncDecoderDependencyStates(
        autoFallback = autoFallbackPref?.isChecked != false,
        preferredMode = preferredDecoderPref?.value,
    )
    autoFallbackPref?.setOnPreferenceChangeListener { _, newValue ->
        val autoFallback = (newValue as? Boolean) != false
        if (!autoFallback && preferredDecoderPref != null && preferredDecoderPref.value.isNullOrBlank()) {
            preferredDecoderPref.value = normalizedPreferredDecoderMode(preferredDecoderPref.value)
        }
        syncDecoderDependencyStates(
            autoFallback = autoFallback,
            preferredMode = preferredDecoderPref?.value,
        )
        true
    }
}

private fun PreferenceFragmentCompat.syncDecoderDependencyStates(
    autoFallback: Boolean,
    preferredMode: String?,
) {
    val effectivePreferred = normalizedPreferredDecoderMode(preferredMode)
    findPreference<ListPreference>("preferred_decoder_mode")?.isVisible = !autoFallback
    findPreference<SwitchPreferenceCompat>("hardware_decoding")?.isEnabled = autoFallback
    findPreference<SwitchPreferenceCompat>("gpu_next")?.isEnabled =
        autoFallback || effectivePreferred == MPVView.DECODER_MODE_AUTO_SAFE
}

private fun PreferenceFragmentCompat.showPreferredDecoderModeChoice(pref: ListPreference) {
    val current = normalizedPreferredDecoderMode(pref.value)
    val items = preferredDecoderModeOptions().map { option ->
        SettingsChoiceItem(
            title = getString(option.titleRes),
            detail = getString(option.descriptionRes),
            checked = current == option.value,
            enabled = option.enabled,
        ) {
            if (pref.callChangeListener(option.value)) {
                pref.value = option.value
            }
        }
    }
    requireActivity().showSettingsChoiceDialog(
        title = pref.title ?: getString(R.string.pref_preferred_decoder_mode_title),
        items = items,
        message = pref.dialogMessage ?: getString(R.string.pref_preferred_decoder_mode_summary),
    )
}

private fun PreferenceFragmentCompat.bindAssRenderingModePreference() {
    val pref = findPreference<ListPreference>(PREF_ASS_RENDERING_MODE) ?: return
    val options = assRenderingModeOptions()
    pref.entries = options.map { getString(it.titleRes) as CharSequence }.toTypedArray()
    pref.entryValues = options.map { it.value as CharSequence }.toTypedArray()
    val stored = pref.value
    val normalized = normalizedAssRenderingMode(stored)
    if (!stored.isNullOrBlank() && stored != normalized) {
        pref.value = normalized
    }
    pref.summaryProvider = SummaryProvider<ListPreference> { listPref ->
        val mode = normalizedAssRenderingMode(listPref.value)
        val entry = options.firstOrNull { it.value == mode }?.let { getString(it.titleRes) }
            ?: getString(R.string.pref_ass_rendering_mode_performance)
        getString(
            R.string.pref_ass_rendering_mode_summary_format,
            entry,
            getString(assRenderingModeDescriptionRes(mode)),
        )
    }
}

private fun PreferenceFragmentCompat.showAssRenderingModeChoice(pref: ListPreference) {
    val current = normalizedAssRenderingMode(pref.value)
    val items = assRenderingModeOptions().map { option ->
        SettingsChoiceItem(
            title = getString(option.titleRes),
            detail = getString(option.descriptionRes),
            checked = current == option.value,
        ) {
            if (pref.callChangeListener(option.value)) {
                pref.value = option.value
            }
        }
    }
    requireActivity().showSettingsChoiceDialog(
        title = pref.title ?: getString(R.string.pref_ass_rendering_mode_title),
        items = items,
        message = pref.dialogMessage ?: getString(R.string.pref_ass_rendering_mode_dialog_message),
    )
}

private fun PreferenceFragmentCompat.buildDecoderPreferenceOptions(): Pair<Array<CharSequence>, Array<CharSequence>> {
    val options = preferredDecoderModeOptions()
    val entries = options.map { getString(it.titleRes) as CharSequence }.toTypedArray()
    val values = options.map { it.value as CharSequence }.toTypedArray()
    return Pair(entries, values)
}

private fun PreferenceFragmentCompat.decoderModeDescription(mode: String?): String =
    getString(decoderModeDescriptionRes(mode))
