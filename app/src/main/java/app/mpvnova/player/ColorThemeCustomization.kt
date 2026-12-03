package app.mpvnova.player

import android.content.SharedPreferences
import androidx.annotation.StringRes

data class ColorThemeCustomization(
    val accentId: String = AppearanceTheme.DEFAULT_VALUE,
    val customAccentHex: String? = null,
    val surfaceBase: ColorSurfaceBase = ColorSurfaceBase.OBSIDIAN,
    val surfaceDepth: ColorSurfaceDepth = ColorSurfaceDepth.STANDARD,
    val windowBackdrop: ColorWindowBackdrop = ColorWindowBackdrop.AMBIENT,
    val borderStyle: ColorBorderStyle = ColorBorderStyle.STANDARD,
    val cornerStyle: ColorCornerStyle = ColorCornerStyle.ROUNDED,
    val dialogDim: ColorDialogDimStrength = ColorDialogDimStrength.STANDARD,
    val focusOutline: ColorFocusOutlineMode = ColorFocusOutlineMode.FOLLOW_ACCENT,
    val focusWash: ColorFocusWashStrength = ColorFocusWashStrength.STANDARD,
    val activeIndicator: ColorActiveIndicatorMode = ColorActiveIndicatorMode.FOLLOW_ACCENT,
    val textTone: ColorTextTone = ColorTextTone.CRISP_WHITE,
    val textContrast: ColorTextContrast = ColorTextContrast.BALANCED,
) {
    fun normalized(): ColorThemeCustomization {
        val cleanHex = normalizeCustomHex(customAccentHex)
        val resolvedAccentId = cleanHex?.let(::parseCustomHexColor)?.let(::nearestAppearanceAccentId)
            ?: appearanceColorChoice(accentId).value
        return copy(
            accentId = resolvedAccentId,
            customAccentHex = cleanHex,
        )
    }

    companion object {
        val DEFAULT = ColorThemeCustomization()
    }
}

enum class ColorSurfaceBase(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    OBSIDIAN("obsidian", R.string.color_theme_surface_obsidian),
    PITCH_GRAPHITE("pitch_graphite", R.string.color_theme_surface_pitch_graphite),
    WARM_CARBON("warm_carbon", R.string.color_theme_surface_warm_carbon),
    COOL_SLATE("cool_slate", R.string.color_theme_surface_cool_slate),
    ACCENT_SUBTLE("accent_subtle", R.string.color_theme_surface_accent_subtle),
    ACCENT_RICH("accent_rich", R.string.color_theme_surface_accent_rich),
    PURE_BLACK("pure_black", R.string.color_theme_surface_pure_black),
    OG_PURE_BLACK("og_pure_black", R.string.color_theme_surface_og_pure_black),
    OLED_BLACK("oled_black", R.string.color_theme_surface_oled_black),
    OLED_VOID("oled_void", R.string.color_theme_surface_oled_void);

    val isPureBlackFamily: Boolean
        get() = this == PURE_BLACK ||
            this == OG_PURE_BLACK ||
            this == OLED_BLACK ||
            this == OLED_VOID

    companion object {
        fun fromPref(value: String?): ColorSurfaceBase =
            entries.firstOrNull { it.prefValue == value } ?: OBSIDIAN
    }
}

enum class ColorSurfaceDepth(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
    val alphaFraction: Float,
) {
    GLASS("glass", R.string.color_theme_depth_glass, 0.56f),
    AIRY("airy", R.string.color_theme_depth_airy, 0.72f),
    STANDARD("standard", R.string.color_theme_depth_standard, 0.88f),
    DEEP("deep", R.string.color_theme_depth_deep, 0.95f),
    SOLID("solid", R.string.color_theme_depth_solid, 1.0f);

    companion object {
        fun fromPref(value: String?): ColorSurfaceDepth =
            entries.firstOrNull { it.prefValue == value } ?: STANDARD
    }
}

enum class ColorWindowBackdrop(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    AMBIENT("ambient", R.string.color_theme_backdrop_ambient),
    CLEAN("clean", R.string.color_theme_backdrop_clean),
    AMOLED("amoled", R.string.color_theme_backdrop_amoled);

    companion object {
        fun fromPref(value: String?): ColorWindowBackdrop =
            entries.firstOrNull { it.prefValue == value } ?: AMBIENT
    }
}

enum class ColorBorderStyle(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    NONE("none", R.string.color_theme_border_none),
    MINIMAL("minimal", R.string.color_theme_border_minimal),
    STANDARD("standard", R.string.color_theme_border_standard),
    DEFINED("defined", R.string.color_theme_border_defined),
    ACCENT_TINTED("accent_tinted", R.string.color_theme_border_accent);

    companion object {
        fun fromPref(value: String?): ColorBorderStyle =
            entries.firstOrNull { it.prefValue == value } ?: STANDARD
    }
}

enum class ColorCornerStyle(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
    val dialogRadiusDp: Float,
    val panelRadiusDp: Float,
    val controlRadiusDp: Float,
) {
    SHARP("sharp", R.string.color_theme_corners_sharp, 6f, 4f, 3f),
    SUBTLE("subtle", R.string.color_theme_corners_subtle, 16f, 12f, 8f),
    ROUNDED("rounded", R.string.color_theme_corners_rounded, 28f, 22f, 14f);

    companion object {
        fun fromPref(value: String?): ColorCornerStyle =
            entries.firstOrNull { it.prefValue == value } ?: ROUNDED
    }
}

enum class ColorDialogDimStrength(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
    val dimAmount: Float,
) {
    OFF("off", R.string.color_theme_dim_off, 0.0f),
    LIGHT("light", R.string.color_theme_dim_light, 0.25f),
    STANDARD("standard", R.string.color_theme_dim_standard, 0.55f),
    HEAVY("heavy", R.string.color_theme_dim_heavy, 0.80f);

    companion object {
        fun fromPref(value: String?): ColorDialogDimStrength =
            entries.firstOrNull { it.prefValue == value } ?: STANDARD
    }
}

enum class ColorFocusOutlineMode(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    FOLLOW_ACCENT("accent", R.string.color_theme_focus_follow_accent),
    WHITE("white", R.string.color_theme_focus_white),
    SILVER("silver", R.string.color_theme_focus_silver),
    WARM_WHITE("warm_white", R.string.color_theme_focus_warm_white);

    companion object {
        fun fromPref(value: String?): ColorFocusOutlineMode =
            entries.firstOrNull { it.prefValue == value } ?: FOLLOW_ACCENT
    }
}

enum class ColorFocusWashStrength(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    OFF("off", R.string.color_theme_wash_off),
    SUBTLE("subtle", R.string.color_theme_wash_subtle),
    STANDARD("standard", R.string.color_theme_wash_standard),
    VIVID("vivid", R.string.color_theme_wash_vivid);

    companion object {
        fun fromPref(value: String?): ColorFocusWashStrength =
            entries.firstOrNull { it.prefValue == value } ?: STANDARD
    }
}

enum class ColorActiveIndicatorMode(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    FOLLOW_ACCENT("accent", R.string.color_theme_indicator_follow_accent),
    WHITE("white", R.string.appearance_theme_white),
    GOLD("gold", R.string.appearance_theme_gold),
    EMERALD("emerald", R.string.appearance_theme_emerald),
    GLACIER("glacier", R.string.appearance_theme_glacier),
    CRIMSON("crimson", R.string.appearance_theme_crimson);

    companion object {
        fun fromPref(value: String?): ColorActiveIndicatorMode =
            entries.firstOrNull { it.prefValue == value } ?: FOLLOW_ACCENT
    }
}

enum class ColorTextTone(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    CRISP_WHITE("crisp", R.string.color_theme_text_crisp),
    WARM_WHITE("warm", R.string.color_theme_text_warm),
    COOL_ICE("cool", R.string.color_theme_text_cool),
    SOFT_PAPER("soft", R.string.color_theme_text_soft);

    companion object {
        fun fromPref(value: String?): ColorTextTone =
            entries.firstOrNull { it.prefValue == value } ?: CRISP_WHITE
    }
}

enum class ColorTextContrast(
    val prefValue: String,
    @param:StringRes val labelRes: Int,
) {
    SOFT("soft", R.string.color_theme_contrast_soft),
    BALANCED("balanced", R.string.color_theme_contrast_balanced),
    HIGH("high", R.string.color_theme_contrast_high);

    companion object {
        fun fromPref(value: String?): ColorTextContrast =
            entries.firstOrNull { it.prefValue == value } ?: BALANCED
    }
}

object ColorThemeCustomizationStore {
    const val PREF_CUSTOM_ACCENT_HEX = "ui_theme_custom_accent_hex"
    const val PREF_SURFACE_BASE = "ui_theme_surface_base"
    const val PREF_SURFACE_DEPTH = "ui_theme_surface_depth"
    const val PREF_WINDOW_BACKDROP = "ui_theme_window_backdrop"
    const val PREF_BORDER_STYLE = "ui_theme_border_style"
    const val PREF_CORNER_STYLE = "ui_theme_corner_style"
    const val PREF_DIALOG_DIM = "ui_theme_dialog_dim"
    const val PREF_FOCUS_OUTLINE = "ui_theme_focus_outline"
    const val PREF_FOCUS_WASH = "ui_theme_focus_wash"
    const val PREF_ACTIVE_INDICATOR = "ui_theme_active_indicator"
    const val PREF_TEXT_TONE = "ui_theme_text_tone"
    const val PREF_TEXT_CONTRAST = "ui_theme_text_contrast"

    val ALL_PREF_KEYS: Set<String> = setOf(
        AppearanceTheme.PREF_KEY,
        PREF_CUSTOM_ACCENT_HEX,
        AppearanceTheme.PREF_AMOLED_MODE,
        AppearanceTheme.PREF_PURE_BLACK_SURFACES,
        PREF_SURFACE_BASE,
        PREF_SURFACE_DEPTH,
        PREF_WINDOW_BACKDROP,
        PREF_BORDER_STYLE,
        PREF_CORNER_STYLE,
        PREF_DIALOG_DIM,
        PREF_FOCUS_OUTLINE,
        PREF_FOCUS_WASH,
        PREF_ACTIVE_INDICATOR,
        PREF_TEXT_TONE,
        PREF_TEXT_CONTRAST,
    )

    fun read(prefs: SharedPreferences): ColorThemeCustomization {
        val rawAccent = prefs.getString(AppearanceTheme.PREF_KEY, AppearanceTheme.DEFAULT_VALUE)
        val isLegacyOled = rawAccent == AppearanceTheme.LEGACY_OLED_VALUE
        val surfaceBase = if (prefs.contains(PREF_SURFACE_BASE)) {
            ColorSurfaceBase.fromPref(prefs.getString(PREF_SURFACE_BASE, null))
        } else if (isLegacyOled || prefs.getBoolean(AppearanceTheme.PREF_PURE_BLACK_SURFACES, false)) {
            ColorSurfaceBase.PURE_BLACK
        } else {
            ColorSurfaceBase.OBSIDIAN
        }
        val windowBackdrop = if (prefs.contains(PREF_WINDOW_BACKDROP)) {
            ColorWindowBackdrop.fromPref(prefs.getString(PREF_WINDOW_BACKDROP, null))
        } else if (isLegacyOled || prefs.getBoolean(AppearanceTheme.PREF_AMOLED_MODE, false)) {
            ColorWindowBackdrop.AMOLED
        } else {
            ColorWindowBackdrop.AMBIENT
        }
        return ColorThemeCustomization(
            accentId = appearanceColorChoice(rawAccent).value,
            customAccentHex = normalizeCustomHex(prefs.getString(PREF_CUSTOM_ACCENT_HEX, null)),
            surfaceBase = surfaceBase,
            surfaceDepth = ColorSurfaceDepth.fromPref(prefs.getString(PREF_SURFACE_DEPTH, null)),
            windowBackdrop = windowBackdrop,
            borderStyle = ColorBorderStyle.fromPref(prefs.getString(PREF_BORDER_STYLE, null)),
            cornerStyle = ColorCornerStyle.fromPref(prefs.getString(PREF_CORNER_STYLE, null)),
            dialogDim = ColorDialogDimStrength.fromPref(prefs.getString(PREF_DIALOG_DIM, null)),
            focusOutline = ColorFocusOutlineMode.fromPref(prefs.getString(PREF_FOCUS_OUTLINE, null)),
            focusWash = ColorFocusWashStrength.fromPref(prefs.getString(PREF_FOCUS_WASH, null)),
            activeIndicator = ColorActiveIndicatorMode.fromPref(prefs.getString(PREF_ACTIVE_INDICATOR, null)),
            textTone = ColorTextTone.fromPref(prefs.getString(PREF_TEXT_TONE, null)),
            textContrast = ColorTextContrast.fromPref(prefs.getString(PREF_TEXT_CONTRAST, null)),
        ).normalized()
    }

    fun write(prefs: SharedPreferences, style: ColorThemeCustomization) {
        val normalized = style.normalized()
        prefs.edit()
            .putString(AppearanceTheme.PREF_KEY, normalized.accentId)
            .apply {
                if (normalized.customAccentHex != null) {
                    putString(PREF_CUSTOM_ACCENT_HEX, normalized.customAccentHex)
                } else {
                    remove(PREF_CUSTOM_ACCENT_HEX)
                }
            }
            .putBoolean(AppearanceTheme.PREF_AMOLED_MODE, normalized.windowBackdrop == ColorWindowBackdrop.AMOLED)
            .putBoolean(
                AppearanceTheme.PREF_PURE_BLACK_SURFACES,
                normalized.surfaceBase.isPureBlackFamily,
            )
            .putString(PREF_SURFACE_BASE, normalized.surfaceBase.prefValue)
            .putString(PREF_SURFACE_DEPTH, normalized.surfaceDepth.prefValue)
            .putString(PREF_WINDOW_BACKDROP, normalized.windowBackdrop.prefValue)
            .putString(PREF_BORDER_STYLE, normalized.borderStyle.prefValue)
            .putString(PREF_CORNER_STYLE, normalized.cornerStyle.prefValue)
            .putString(PREF_DIALOG_DIM, normalized.dialogDim.prefValue)
            .putString(PREF_FOCUS_OUTLINE, normalized.focusOutline.prefValue)
            .putString(PREF_FOCUS_WASH, normalized.focusWash.prefValue)
            .putString(PREF_ACTIVE_INDICATOR, normalized.activeIndicator.prefValue)
            .putString(PREF_TEXT_TONE, normalized.textTone.prefValue)
            .putString(PREF_TEXT_CONTRAST, normalized.textContrast.prefValue)
            .apply()
    }
}
