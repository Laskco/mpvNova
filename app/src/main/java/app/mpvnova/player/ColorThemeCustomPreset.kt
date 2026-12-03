package app.mpvnova.player

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal data class ColorThemeCustomPreset(
    val name: String,
    val style: ColorThemeCustomization,
)

internal object ColorThemeCustomPresetStore {
    const val PREF_KEY = "color_theme_custom_presets"

    fun read(prefs: SharedPreferences): List<ColorThemeCustomPreset> {
        val array = prefs.getString(PREF_KEY, null)
            ?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: return emptyList()
        return buildList {
            for (index in 0 until minOf(array.length(), MAX_PLAYER_APPEARANCE_PRESETS)) {
                val preset = array.optJSONObject(index)?.toColorThemePreset() ?: continue
                if (none { it.name.equals(preset.name, ignoreCase = true) }) add(preset)
            }
        }
    }

    fun write(prefs: SharedPreferences, presets: List<ColorThemeCustomPreset>): List<ColorThemeCustomPreset>? {
        val unique = presets.fold(mutableListOf<ColorThemeCustomPreset>()) { result, preset ->
            val name = normalizedCustomPresetName(preset.name)
            if (name.isNotBlank()) {
                result.removeAll { it.name.equals(name, ignoreCase = true) }
                result += ColorThemeCustomPreset(name, preset.style.normalized())
            }
            result
        }
        if (unique.size > MAX_PLAYER_APPEARANCE_PRESETS) return null
        prefs.edit().putString(
            PREF_KEY,
            JSONArray().apply { unique.forEach { put(it.toJson()) } }.toString(),
        ).apply()
        return unique.persistedCustomPresetSnapshot(ColorThemeCustomPreset::name) { preset, name ->
            preset.copy(name = name)
        }
    }

    private fun ColorThemeCustomPreset.toJson() = JSONObject().apply {
        put("name", name)
        put("style", style.toJson())
    }

    private fun JSONObject.toColorThemePreset(): ColorThemeCustomPreset? {
        val name = normalizedCustomPresetName(optString("name"))
        val style = optJSONObject("style")?.toColorThemeStyle() ?: return null
        return name.takeIf(String::isNotBlank)?.let { ColorThemeCustomPreset(it, style) }
    }
}

internal fun ColorThemeCustomization.toJson(): JSONObject = JSONObject().apply {
    val clean = normalized()
    put("accentId", clean.accentId)
    put("customAccentHex", clean.customAccentHex)
    put("surfaceBase", clean.surfaceBase.prefValue)
    put("surfaceDepth", clean.surfaceDepth.prefValue)
    put("windowBackdrop", clean.windowBackdrop.prefValue)
    put("borderStyle", clean.borderStyle.prefValue)
    put("cornerStyle", clean.cornerStyle.prefValue)
    put("dialogDim", clean.dialogDim.prefValue)
    put("focusOutline", clean.focusOutline.prefValue)
    put("focusWash", clean.focusWash.prefValue)
    put("activeIndicator", clean.activeIndicator.prefValue)
    put("textTone", clean.textTone.prefValue)
    put("textContrast", clean.textContrast.prefValue)
}

internal fun JSONObject.toColorThemeStyle(): ColorThemeCustomization = ColorThemeCustomization(
    accentId = appearanceColorChoice(nullableString("accentId")).value,
    customAccentHex = normalizeCustomHex(nullableString("customAccentHex")),
    surfaceBase = ColorSurfaceBase.fromPref(nullableString("surfaceBase")),
    surfaceDepth = ColorSurfaceDepth.fromPref(nullableString("surfaceDepth")),
    windowBackdrop = ColorWindowBackdrop.fromPref(nullableString("windowBackdrop")),
    borderStyle = ColorBorderStyle.fromPref(nullableString("borderStyle")),
    cornerStyle = ColorCornerStyle.fromPref(nullableString("cornerStyle")),
    dialogDim = ColorDialogDimStrength.fromPref(nullableString("dialogDim")),
    focusOutline = ColorFocusOutlineMode.fromPref(nullableString("focusOutline")),
    focusWash = ColorFocusWashStrength.fromPref(nullableString("focusWash")),
    activeIndicator = ColorActiveIndicatorMode.fromPref(nullableString("activeIndicator")),
    textTone = ColorTextTone.fromPref(nullableString("textTone")),
    textContrast = ColorTextContrast.fromPref(nullableString("textContrast")),
).normalized()
