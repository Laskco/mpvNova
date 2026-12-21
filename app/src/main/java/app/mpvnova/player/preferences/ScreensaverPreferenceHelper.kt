package app.mpvnova.player.preferences

import android.content.Intent
import android.net.Uri
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.Preference.SummaryProvider
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import app.mpvnova.player.PREF_SCREENSAVER_LOGO_URI
import app.mpvnova.player.PREF_SCREENSAVER_TINT
import app.mpvnova.player.R
import app.mpvnova.player.SCREENSAVER_CHOICES_SEC
import app.mpvnova.player.SCREENSAVER_CUSTOM_ID
import app.mpvnova.player.screensaverTimeoutLabel

private val SCREENSAVER_LIST_PREF_KEYS = setOf("screensaver_mode", "screensaver_timeout")

internal fun PreferenceFragmentCompat.bindScreensaverPreferences(onChooseLogo: () -> Unit) {
    bindScreensaverLogoPreference(onChooseLogo)
    bindScreensaverSummaries()
}

internal fun PreferenceFragmentCompat.handleScreensaverPreferenceDialog(preference: Preference): Boolean {
    val listPref = preference as? ListPreference
    if (listPref == null || preference.key !in SCREENSAVER_LIST_PREF_KEYS) return false
    showScreensaverListChoice(listPref)
    return true
}

internal fun PreferenceFragmentCompat.onScreensaverLogoPicked(uri: Uri?) {
    if (uri == null) return
    runCatching {
        requireContext().contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }
    // A custom logo shows in its own colours by default; the built-in mark colour-shifts.
    setScreensaverLogo(uri = uri.toString(), tintDefault = false)
}

private fun PreferenceFragmentCompat.showScreensaverListChoice(pref: ListPreference) {
    val entries = pref.entries
    val values = pref.entryValues
    val presetValues = values.map { it.toString() }.filter { it != SCREENSAVER_CUSTOM_ID }
    val items = entries.indices.map { i ->
        val value = values[i].toString()
        if (value == SCREENSAVER_CUSTOM_ID) {
            SettingsChoiceItem(title = entries[i], checked = pref.value !in presetValues) {
                showScreensaverTimeInputDialog(currentScreensaverSeconds(pref)) { sec ->
                    pref.value = sec.toString()
                }
            }
        } else {
            SettingsChoiceItem(title = entries[i], checked = pref.value == value) { pref.value = value }
        }
    }
    showSettingsChoiceDialog(pref.title ?: "", items)
}

private fun currentScreensaverSeconds(pref: ListPreference): Int =
    pref.value?.toIntOrNull() ?: SCREENSAVER_CHOICES_SEC.first()

private fun PreferenceFragmentCompat.bindScreensaverSummaries() {
    setEntrySummary("screensaver_mode", R.string.pref_screensaver_summary)
    findPreference<ListPreference>("screensaver_timeout")?.summaryProvider =
        SummaryProvider<ListPreference> { pref -> screensaverTimeoutSummary(pref.value) }
}

private fun PreferenceFragmentCompat.screensaverTimeoutSummary(value: String?): String {
    val sec = value?.toIntOrNull() ?: return getString(R.string.pref_screensaver_idle_summary)
    return screensaverTimeoutLabel(requireContext(), sec)
}

private fun PreferenceFragmentCompat.setEntrySummary(key: String, fallbackRes: Int) {
    findPreference<ListPreference>(key)?.summaryProvider =
        SummaryProvider<ListPreference> { pref -> pref.entry ?: getString(fallbackRes) }
}

private fun PreferenceFragmentCompat.bindScreensaverLogoPreference(onChooseLogo: () -> Unit) {
    val pref = findPreference<Preference>("screensaver_logo") ?: return
    updateScreensaverLogoSummary()
    val prefs = preferenceManager.sharedPreferences
    if (prefs != null && !prefs.contains(PREF_SCREENSAVER_TINT) && hasCustomScreensaverLogo()) {
        findPreference<SwitchPreferenceCompat>(PREF_SCREENSAVER_TINT)?.isChecked = false
    }
    pref.setOnPreferenceClickListener {
        showScreensaverLogoDialog(
            hasCustom = hasCustomScreensaverLogo(),
            onChoose = onChooseLogo,
            onReset = { setScreensaverLogo(uri = null, tintDefault = true) },
        )
        true
    }
}

private fun PreferenceFragmentCompat.hasCustomScreensaverLogo(): Boolean =
    !preferenceManager.sharedPreferences?.getString(PREF_SCREENSAVER_LOGO_URI, null).isNullOrBlank()

private fun PreferenceFragmentCompat.updateScreensaverLogoSummary() {
    findPreference<Preference>("screensaver_logo")?.setSummary(
        if (hasCustomScreensaverLogo()) {
            R.string.pref_screensaver_logo_custom
        } else {
            R.string.pref_screensaver_logo_default
        },
    )
}

private fun PreferenceFragmentCompat.setScreensaverLogo(uri: String?, tintDefault: Boolean) {
    preferenceManager.sharedPreferences?.edit()?.apply {
        if (uri == null) remove(PREF_SCREENSAVER_LOGO_URI) else putString(PREF_SCREENSAVER_LOGO_URI, uri)
        apply()
    }
    findPreference<SwitchPreferenceCompat>(PREF_SCREENSAVER_TINT)?.isChecked = tintDefault
    updateScreensaverLogoSummary()
}
