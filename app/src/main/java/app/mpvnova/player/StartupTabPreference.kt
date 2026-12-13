package app.mpvnova.player

import android.content.SharedPreferences

const val PREF_REMEMBER_LAST_TAB = "remember_last_tab"
const val PREF_LAST_USED_MAIN_TAB = "last_used_main_tab"
const val DEFAULT_LAST_USED_MAIN_TAB = "recent"

object StartupTabPreference {
    const val KEY_REMEMBER_LAST_TAB = PREF_REMEMBER_LAST_TAB
    const val KEY_LAST_USED_MAIN_TAB = PREF_LAST_USED_MAIN_TAB
    const val DEFAULT_LAST_USED = DEFAULT_LAST_USED_MAIN_TAB

    fun isRememberTabEnabled(prefs: SharedPreferences): Boolean {
        RetiredPreferences.migrate(prefs)
        return prefs.getBoolean(PREF_REMEMBER_LAST_TAB, false)
    }

    fun setRememberTabEnabled(
        prefs: SharedPreferences,
        enabled: Boolean,
        currentSectionValue: String? = null,
    ) {
        prefs.edit().apply {
            putBoolean(PREF_REMEMBER_LAST_TAB, enabled)
            if (enabled && currentSectionValue != null) {
                StartupTabTarget.fromPrefValue(currentSectionValue)?.let { target ->
                    if (target != StartupTabTarget.SETTINGS) {
                        putString(PREF_LAST_USED_MAIN_TAB, target.prefValue)
                    }
                }
            }
        }.apply()
    }

    fun resolveStartupTarget(prefs: SharedPreferences): StartupTabTarget {
        RetiredPreferences.migrate(prefs)
        return resolveTarget(
            rememberLastTab = prefs.getBoolean(PREF_REMEMBER_LAST_TAB, false),
            lastUsedMainTab = prefs.getString(PREF_LAST_USED_MAIN_TAB, DEFAULT_LAST_USED_MAIN_TAB),
        )
    }

    fun resolveTarget(rememberLastTab: Boolean, lastUsedMainTab: String?): StartupTabTarget {
        if (!rememberLastTab) return StartupTabTarget.RECENT
        return StartupTabTarget.fromPrefValue(lastUsedMainTab) ?: StartupTabTarget.RECENT
    }

    fun saveLastUsedMainTab(prefs: SharedPreferences, sectionValue: String) {
        val target = StartupTabTarget.fromPrefValue(sectionValue) ?: return
        if (target == StartupTabTarget.SETTINGS) return
        prefs.edit().putString(PREF_LAST_USED_MAIN_TAB, target.prefValue).apply()
    }
}

enum class StartupTabTarget(val prefValue: String) {
    RECENT("recent"),
    STORAGE("storage"),
    OPEN_FOLDER("open_folder"),
    OPEN_URL("open_url"),
    SETTINGS("settings");

    companion object {
        fun fromPrefValue(value: String?): StartupTabTarget? =
            entries.firstOrNull { it.prefValue == value }
    }
}
