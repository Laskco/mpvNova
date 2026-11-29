package app.mpvnova.player.preferences

import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.Preference.SummaryProvider
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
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
    val listPref = preference as? ListPreference
    if (listPref?.key != PREF_ASS_RENDERING_MODE) return false
    showAssRenderingModeChoice(listPref)
    return true
}

private fun PreferenceFragmentCompat.bindPreferredDecoderPreference() {
    val autoFallbackPref = findPreference<SwitchPreferenceCompat>("decoder_auto_fallback")
    val preferredDecoderPref = findPreference<ListPreference>("preferred_decoder_mode")
    if (preferredDecoderPref != null) {
        val (entries, values) = buildDecoderPreferenceOptions()
        preferredDecoderPref.entries = entries
        preferredDecoderPref.entryValues = values
        preferredDecoderPref.value = normalizedPreferredDecoderMode(preferredDecoderPref.value)
        preferredDecoderPref.summaryProvider = SummaryProvider<ListPreference> { pref ->
            val entry = pref.entry?.toString()
                ?: getString(R.string.pref_preferred_decoder_mode_summary)
            getString(
                R.string.pref_preferred_decoder_mode_summary_format,
                entry,
                decoderModeDescription(pref.value),
            )
        }
    }
    preferredDecoderPref?.isVisible = autoFallbackPref?.isChecked == false
    autoFallbackPref?.setOnPreferenceChangeListener { _, newValue ->
        preferredDecoderPref?.isVisible = (newValue as? Boolean) == false
        true
    }
}

private fun PreferenceFragmentCompat.bindAssRenderingModePreference() {
    val pref = findPreference<ListPreference>(PREF_ASS_RENDERING_MODE) ?: return
    val options = assRenderingModeOptions()
    pref.entries = options.map { getString(it.titleRes) as CharSequence }.toTypedArray()
    pref.entryValues = options.map { it.value as CharSequence }.toTypedArray()
    pref.value = normalizedAssRenderingMode(pref.value)
    pref.summaryProvider = SummaryProvider<ListPreference> { listPref ->
        val normalized = normalizedAssRenderingMode(listPref.value)
        val entry = listPref.entry?.toString() ?: getString(R.string.pref_ass_rendering_mode_performance)
        getString(
            R.string.pref_ass_rendering_mode_summary_format,
            entry,
            getString(assRenderingModeDescriptionRes(normalized)),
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
