package app.mpvnova.player

import android.content.SharedPreferences
import java.util.Collections
import java.util.WeakHashMap

private const val OLD_MEDIA_TITLE = "display_media_title"
private const val OLD_CLOCK_DATE = "display_clock_date"
private const val OLD_BOTTOM_CONTROLS = "bottom_controls"
private const val OLD_SKIP_MODE = "skip_segments_mode"
private const val OLD_AUTO_SKIP = "auto_skip_segments"
private const val BAR_VERTICAL_OFFSET = "player_ui_custom_vertical_offset"
private const val OLD_REMEMBER_TAB = "MainScreenFragment_remember"
private const val OLD_REMEMBER_DATA = "MainScreenFragment_remember_data"
private const val OLD_STARTUP_TAB = "startup_tab"

// Explicitly retired keys only. Unknown keys can belong to a newer build.
private val retiredKeys = setOf(
    "auto_refresh_rate_switch", "auto_resolution_switch", "auto_rotation",
    "gesture_horiz", "gesture_tap_center", "gesture_tap_left", "gesture_tap_right",
    "gesture_vert_left", "gesture_vert_right", "seek_gesture_smooth",
    "dolby_vision_fel", "dolby_vision_processing",
    "shield_decoder_fallback", "ignore_audio_focus",
    LEGACY_PREF_EXPERIMENTAL_ASS_EDGES,
    OLD_MEDIA_TITLE, OLD_CLOCK_DATE, OLD_BOTTOM_CONTROLS, OLD_SKIP_MODE, OLD_AUTO_SKIP,
    OLD_REMEMBER_TAB, OLD_REMEMBER_DATA, OLD_STARTUP_TAB, "material_you_theming",
) + legacyDeviceCompatibilityKeys

internal object RetiredPreferences {
    fun migrate(prefs: SharedPreferences) {
        prefs.migrateRetiredPreferences()
    }

    fun migrate(values: MutableMap<String, Any>, isShield: Boolean? = null) {
        if (retiredKeys.none(values::containsKey)) return
        val resolvedShield = resolveShieldFlag(values, isShield)
        values.putAll(retiredPreferenceReplacements(values, resolvedShield))
        values.keys.removeAll(retiredKeys)
    }
}

private val migratedPreferenceInstances: MutableSet<SharedPreferences> =
    Collections.newSetFromMap(WeakHashMap())

internal fun SharedPreferences.migrateRetiredPreferences() = synchronized(this) {
    synchronized(migratedPreferenceInstances) {
        if (this in migratedPreferenceInstances) return@synchronized
    }
    val removals = retiredKeys.filter(::contains)
    if (removals.isEmpty()) {
        synchronized(migratedPreferenceInstances) { migratedPreferenceInstances.add(this) }
        return@synchronized
    }
    val values = all
    val replacements = retiredPreferenceReplacements(values, resolveShieldFlag(values, null))
    edit().apply {
        removals.forEach(::remove)
        replacements.forEach { (key, value) ->
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is String -> putString(key, value)
            }
        }
    }.apply()
    synchronized(migratedPreferenceInstances) { migratedPreferenceInstances.add(this) }
}

internal fun MutableMap<String, Any>.migrateRetiredPreferences(isShield: Boolean? = null) {
    RetiredPreferences.migrate(this, isShield)
}

private fun resolveShieldFlag(values: Map<String, *>, explicitIsShield: Boolean?): Boolean =
    explicitIsShield ?: (legacyDeviceCompatibilityKeys.any(values::containsKey) && isNvidiaShieldDevice())

private fun retiredPreferenceReplacements(values: Map<String, *>, isShield: Boolean): Map<String, Any> =
    buildMap {
        if (legacyDeviceCompatibilityKeys.any(values::containsKey)) {
            putAll(deviceCompatibilityUpdates(values, isShield))
        }
        if (values.containsKey(LEGACY_PREF_EXPERIMENTAL_ASS_EDGES) &&
            !values.containsKey(PREF_ASS_RENDERING_MODE)) {
            put(PREF_ASS_RENDERING_MODE, assRenderingModeFromValues(values))
        }
        if (values.containsKey(OLD_SKIP_MODE) || values.containsKey(OLD_AUTO_SKIP)) {
            val modes = readSegmentSkipModes(values)
            listOf(SkipSegmentKind.INTRO, SkipSegmentKind.OUTRO, SkipSegmentKind.RECAP).forEach { kind ->
                put(kind.preferenceKey, modes.getValue(kind).prefValue)
            }
        }
        if (values[OLD_MEDIA_TITLE] == false) {
            listOf("season", "episode_number", "title", "episode_title").forEach { part ->
                val key = "player_title_style_${part}_visible"
                if (!values.containsKey(key)) put(key, false)
            }
        }
        if (values[OLD_CLOCK_DATE] == false && !values.containsKey("player_title_style_date_visible")) {
            put("player_title_style_date_visible", false)
        }
        if (values[OLD_BOTTOM_CONTROLS] == false && !values.containsKey(BAR_VERTICAL_OFFSET)) {
            put(BAR_VERTICAL_OFFSET, FLOATING_CONTROLS_BOTTOM_MARGIN_DP.toInt())
        }
        if (!values.containsKey(PREF_REMEMBER_LAST_TAB)) {
            migrateRememberTabPreference(values, this)
        }
    }

private fun migrateRememberTabPreference(
    values: Map<String, *>,
    out: MutableMap<String, Any>,
) {
    val legacyStartup = values[OLD_STARTUP_TAB] as? String
    val legacyRemember = mappedLegacyStartupTab(values[OLD_REMEMBER_TAB] as? String)
    when {
        legacyStartup == "last_used" -> out[PREF_REMEMBER_LAST_TAB] = true
        legacyStartup != null && legacyStartup != StartupTabTarget.RECENT.prefValue -> {
            StartupTabTarget.fromPrefValue(legacyStartup)?.let { target ->
                out[PREF_REMEMBER_LAST_TAB] = true
                if (target != StartupTabTarget.SETTINGS) {
                    out[PREF_LAST_USED_MAIN_TAB] = target.prefValue
                }
            }
        }
        legacyRemember != null -> {
            out[PREF_REMEMBER_LAST_TAB] = true
            out[PREF_LAST_USED_MAIN_TAB] = legacyRemember
        }
    }
}

internal fun mappedLegacyStartupTab(legacyValue: String?): String? = when (legacyValue) {
    "file", "doc" -> StartupTabTarget.STORAGE.prefValue
    "url" -> StartupTabTarget.OPEN_URL.prefValue
    else -> null
}
