package app.mpvnova.player

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.StyleRes
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import kotlin.math.roundToInt

object AppearanceTheme {
    const val PREF_KEY = "ui_color_theme"
    const val PREF_AMOLED_MODE = "ui_amoled_mode"
    const val PREF_PURE_BLACK_SURFACES = "ui_pure_black_surfaces"
    const val DEFAULT_VALUE = "nova"
    internal const val LEGACY_OLED_VALUE = "oled"

    private const val BASE_TEXT_PRIMARY = 0xFFF7F7F7.toInt()
    private const val BASE_TEXT_DIM = 0xFFBCBCBC.toInt()
    private const val BASE_TEXT_MUTE = 0xFF858585.toInt()
    private const val TEXT_ROLE_PRIMARY = 1
    private const val TEXT_ROLE_DIM = 2
    private const val TEXT_ROLE_MUTE = 3
    private const val MAX_ALPHA = 255

    val RECREATE_PREF_KEYS: Set<String>
        get() = ColorThemeCustomizationStore.ALL_PREF_KEYS

    private val scratchTypedValue = ThreadLocal<TypedValue>()

    @Volatile
    private var observedPrefs: SharedPreferences? = null

    @Volatile
    private var cachedCustomization: ColorThemeCustomization? = null

    @Volatile
    private var cachedCustomPaletteKey: Pair<String, ColorFocusWashStrength>? = null

    @Volatile
    private var cachedCustomPalette: CustomAccentPalette? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key in ColorThemeCustomizationStore.ALL_PREF_KEYS) {
            cachedCustomization = ColorThemeCustomizationStore.read(prefs)
        }
    }

    private enum class Target {
        Player,
        Preference,
    }

    private data class AccentOverlays(
        @param:StyleRes val accent: Int,
        @param:StyleRes val surfaceSubtle: Int,
        @param:StyleRes val surfaceRich: Int,
        @param:StyleRes val borderAccent: Int,
        @param:StyleRes val focusWashSubtle: Int,
        @param:StyleRes val focusWashVivid: Int,
    )

    fun currentCustomization(context: Context): ColorThemeCustomization {
        val appContext = context.applicationContext ?: context
        val prefs = observedPrefs ?: preferences(appContext).also {
            synchronized(this) {
                if (observedPrefs == null) {
                    it.registerOnSharedPreferenceChangeListener(prefListener)
                    cachedCustomization = ColorThemeCustomizationStore.read(it)
                    observedPrefs = it
                }
            }
        }
        return cachedCustomization ?: ColorThemeCustomizationStore.read(prefs).also {
            cachedCustomization = it
        }
    }

    fun currentValue(context: Context): String = currentCustomization(context).accentId

    fun migrateLegacyOled(context: Context) {
        val prefs = preferences(context)
        if (prefs.getString(PREF_KEY, DEFAULT_VALUE) != LEGACY_OLED_VALUE) return
        val migrated = ColorThemeBuiltInPreset.OLED_PITCH.style
        ColorThemeCustomizationStore.write(prefs, migrated)
        cachedCustomization = migrated
    }

    fun applyPlayer(activity: Activity, resetExisting: Boolean = false) {
        applyTheme(activity, Target.Player, resetExisting)
    }

    fun applyPreferences(activity: Activity) {
        applyTheme(activity, Target.Preference)
    }

    @ColorInt
    fun resolveColor(context: Context, @AttrRes attr: Int, @ColorInt fallback: Int): Int =
        resolveThemedColor(context, attr) { fallback }

    @ColorInt
    fun resolveColorRes(context: Context, @AttrRes attr: Int, @ColorRes fallbackRes: Int): Int =
        resolveThemedColor(context, attr) { ContextCompat.getColor(context, fallbackRes) }

    fun applyTextPalette(view: TextView) {
        val role = resolveTextRole(view) ?: return
        val resolved = when (role) {
            TEXT_ROLE_PRIMARY -> resolveColorRes(view.context, R.attr.mpvTextPrimary, R.color.tv_text)
            TEXT_ROLE_DIM -> resolveColorRes(view.context, R.attr.mpvTextDim, R.color.tv_text_dim)
            TEXT_ROLE_MUTE -> resolveColorRes(view.context, R.attr.mpvTextMute, R.color.tv_text_mute)
            else -> return
        }
        if (view.currentTextColor != resolved) {
            view.setTextColor(resolved)
        }
    }

    fun applyTextPaletteToViewTree(root: View) {
        val ctx = root.context
        val primary = resolveColorRes(ctx, R.attr.mpvTextPrimary, R.color.tv_text)
        val dim = resolveColorRes(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
        val mute = resolveColorRes(ctx, R.attr.mpvTextMute, R.color.tv_text_mute)
        val hasCustomAccent = currentCustomization(ctx).customAccentHex != null
        applyResolvedTextPaletteToTree(root, primary, dim, mute, hasCustomAccent)
    }

    private fun applyResolvedTextPaletteToTree(
        node: View,
        @ColorInt primary: Int,
        @ColorInt dim: Int,
        @ColorInt mute: Int,
        hasCustomAccent: Boolean,
    ) {
        if (hasCustomAccent && node is SwitchCompat &&
            node !is com.google.android.material.materialswitch.MaterialSwitch
        ) {
            applyCustomAccentSwitchTint(node, primary)
        }
        if (node is TextView) {
            val resolved = when (resolveTextRole(node)) {
                TEXT_ROLE_PRIMARY -> primary
                TEXT_ROLE_DIM -> dim
                TEXT_ROLE_MUTE -> mute
                else -> null
            }
            if (resolved != null && node.currentTextColor != resolved) {
                node.setTextColor(resolved)
            }
        }
        if (node is ViewGroup) {
            for (index in 0 until node.childCount) {
                applyResolvedTextPaletteToTree(node.getChildAt(index), primary, dim, mute, hasCustomAccent)
            }
        }
    }

    fun createDialogShellDrawable(context: Context): GradientDrawable {
        val style = currentCustomization(context)
        val start = resolveColorRes(context, R.attr.mpvOverlayStart, R.color.tv_surface)
        val end = resolveColorRes(context, R.attr.mpvOverlayEnd, R.color.tv_surface)
        val stroke = resolveColorRes(context, R.attr.mpvStrokeStrong, R.color.tv_stroke_strong)
        val alpha = (MAX_ALPHA * style.surfaceDepth.alphaFraction).roundToInt().coerceIn(0, MAX_ALPHA)
        val density = context.resources.displayMetrics.density
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(alpha, Color.red(start), Color.green(start), Color.blue(start)),
                Color.argb(alpha, Color.red(end), Color.green(end), Color.blue(end)),
            ),
        ).apply {
            cornerRadius = style.cornerStyle.dialogRadiusDp * density
            if (Color.alpha(stroke) > 0) {
                setStroke(density.roundToInt().coerceAtLeast(1), stroke)
            }
        }
    }

    fun applyDialogBackdropDim(context: Context, dialog: Dialog, allowDim: Boolean = true) {
        val window = dialog.window ?: return
        val dim = currentCustomization(context).dialogDim
        if (!allowDim || dim == ColorDialogDimStrength.OFF) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0f)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(dim.dimAmount)
        }
    }

    fun applyDialogShellDepth(context: Context, dialog: Dialog) {
        val container = dialog.findViewById<ViewGroup>(androidx.appcompat.R.id.custom)
            ?: dialog.findViewById(android.R.id.custom)
            ?: return
        val contentRoot = container.getChildAt(0) ?: return
        if (contentRoot.background is GradientDrawable) {
            contentRoot.background = createDialogShellDrawable(context)
        }
    }

    private fun resolveTextRole(view: TextView): Int? {
        val existing = view.getTag(R.id.color_theme_text_role) as? Int
        if (existing != null) return existing
        if (view.textColors?.isStateful == true) return null
        val role = when (view.currentTextColor) {
            BASE_TEXT_PRIMARY -> TEXT_ROLE_PRIMARY
            BASE_TEXT_DIM -> TEXT_ROLE_DIM
            BASE_TEXT_MUTE -> TEXT_ROLE_MUTE
            else -> return null
        }
        view.setTag(R.id.color_theme_text_role, role)
        return role
    }

    private inline fun resolveThemedColor(
        context: Context,
        @AttrRes attr: Int,
        fallback: () -> Int,
    ): Int {
        resolveCustomAccentOverride(context, attr)?.let { return it }
        val value = scratchTypedValue.get() ?: TypedValue().also(scratchTypedValue::set)
        return if (context.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) ContextCompat.getColor(context, value.resourceId) else value.data
        } else {
            fallback()
        }
    }

    @ColorInt
    private fun resolveCustomAccentOverride(context: Context, @AttrRes attr: Int): Int? {
        if (!isCustomAccentOverridableAttr(attr)) return null
        val style = currentCustomization(context)
        val hex = style.customAccentHex ?: return null
        val palette = resolveCachedCustomPalette(hex, style.focusWash) ?: return null
        return when (attr) {
            R.attr.mpvAccent -> palette.accent
            R.attr.mpvAccentHot -> palette.accentHot
            R.attr.mpvAccentDeep -> palette.accentDeep
            R.attr.mpvStrokeFocus -> if (style.focusOutline == ColorFocusOutlineMode.FOLLOW_ACCENT) {
                palette.accentHot
            } else {
                null
            }
            R.attr.mpvFocusWash -> if (style.focusWash != ColorFocusWashStrength.OFF) {
                palette.focusWash
            } else {
                null
            }
            R.attr.mpvFocusWashSoft -> if (style.focusWash != ColorFocusWashStrength.OFF) {
                palette.focusWashSoft
            } else {
                null
            }
            R.attr.mpvFilterActiveIcon -> if (style.activeIndicator == ColorActiveIndicatorMode.FOLLOW_ACCENT) {
                palette.accentHot
            } else {
                null
            }
            R.attr.mpvStroke,
            R.attr.mpvStrokeStrong,
            -> if (style.borderStyle == ColorBorderStyle.ACCENT_TINTED) {
                palette.borderAccent
            } else {
                null
            }
            else -> null
        }
    }

    private fun isCustomAccentOverridableAttr(@AttrRes attr: Int): Boolean = when (attr) {
        R.attr.mpvAccent,
        R.attr.mpvAccentHot,
        R.attr.mpvAccentDeep,
        R.attr.mpvStrokeFocus,
        R.attr.mpvFocusWash,
        R.attr.mpvFocusWashSoft,
        R.attr.mpvFilterActiveIcon,
        R.attr.mpvStroke,
        R.attr.mpvStrokeStrong,
        -> true
        else -> false
    }

    private fun resolveCachedCustomPalette(
        hex: String,
        focusWash: ColorFocusWashStrength,
    ): CustomAccentPalette? {
        val key = hex to focusWash
        if (cachedCustomPaletteKey == key) return cachedCustomPalette
        val base = parseCustomHexColor(hex)
        val derived = base?.let { deriveCustomAccentPalette(it, focusWash) }
        cachedCustomPaletteKey = key
        cachedCustomPalette = derived
        return derived
    }

    private fun preferences(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context)

    private fun applyTheme(activity: Activity, target: Target, resetExisting: Boolean = false) {
        val prefs = preferences(activity)
        if (prefs.getString(PREF_KEY, DEFAULT_VALUE) == LEGACY_OLED_VALUE) {
            migrateLegacyOled(activity)
        }
        val style = ColorThemeCustomizationStore.read(prefs)
        cachedCustomization = style
        val baseStyle = baseStyleFor(target)
        activity.window?.setFormat(PixelFormat.RGBA_8888)
        activity.setTheme(baseStyle)
        if (resetExisting) {
            val replacement = activity.resources.newTheme().apply {
                applyStyle(baseStyle, true)
                applyColorThemeOverlays(this, style)
            }
            activity.theme.setTo(replacement)
        } else {
            applyColorThemeOverlays(activity.theme, style)
        }
    }

    @StyleRes
    private fun baseStyleFor(target: Target): Int = when (target) {
        Target.Player -> R.style.AppTheme
        Target.Preference -> R.style.AppTheme_Preference
    }

    private fun applyColorThemeOverlays(theme: Resources.Theme, style: ColorThemeCustomization) {
        val accent = ACCENT_OVERLAYS[style.accentId] ?: DEFAULT_ACCENT_OVERLAYS
        theme.applyStyle(accent.accent, true)
        theme.applyStyle(surfaceOverlayFor(style.surfaceBase, accent), true)
        windowOverlayFor(style.windowBackdrop)?.let { theme.applyStyle(it, true) }
        theme.applyStyle(borderOverlayFor(style.borderStyle, accent, style.surfaceBase), true)
        theme.applyStyle(cornerOverlayFor(style.cornerStyle), true)
        focusOutlineOverlayFor(style.focusOutline)?.let { theme.applyStyle(it, true) }
        focusWashOverlayFor(style.focusWash, accent)?.let { theme.applyStyle(it, true) }
        activeIndicatorOverlayFor(style.activeIndicator)?.let { theme.applyStyle(it, true) }
        theme.applyStyle(textOverlayFor(style.textTone, style.textContrast), true)
    }

    @StyleRes
    private fun cornerOverlayFor(cornerStyle: ColorCornerStyle): Int = when (cornerStyle) {
        ColorCornerStyle.SHARP -> R.style.MpvThemeOverlay_Corners_Sharp
        ColorCornerStyle.SUBTLE -> R.style.MpvThemeOverlay_Corners_Subtle
        ColorCornerStyle.ROUNDED -> R.style.MpvThemeOverlay_Corners_Rounded
    }

    @StyleRes
    private fun surfaceOverlayFor(base: ColorSurfaceBase, accent: AccentOverlays): Int = when (base) {
        ColorSurfaceBase.OBSIDIAN -> R.style.MpvThemeOverlay_Surface_Obsidian
        ColorSurfaceBase.PITCH_GRAPHITE -> R.style.MpvThemeOverlay_Surface_PitchGraphite
        ColorSurfaceBase.WARM_CARBON -> R.style.MpvThemeOverlay_Surface_WarmCarbon
        ColorSurfaceBase.COOL_SLATE -> R.style.MpvThemeOverlay_Surface_CoolSlate
        ColorSurfaceBase.ACCENT_SUBTLE -> accent.surfaceSubtle
        ColorSurfaceBase.ACCENT_RICH -> accent.surfaceRich
        ColorSurfaceBase.PURE_BLACK -> R.style.MpvThemeOverlay_Surface_PureBlack
        ColorSurfaceBase.OG_PURE_BLACK -> R.style.MpvThemeOverlay_Surface_OgPureBlack
        ColorSurfaceBase.OLED_BLACK -> R.style.MpvThemeOverlay_Surface_OledBlack
        ColorSurfaceBase.OLED_VOID -> R.style.MpvThemeOverlay_Surface_OledVoid
    }

    @StyleRes
    private fun windowOverlayFor(backdrop: ColorWindowBackdrop): Int? = when (backdrop) {
        ColorWindowBackdrop.AMBIENT -> null
        ColorWindowBackdrop.CLEAN -> R.style.MpvThemeOverlay_Window_Clean
        ColorWindowBackdrop.AMOLED -> R.style.MpvThemeOverlay_Amoled
    }

    @StyleRes
    private fun borderOverlayFor(
        border: ColorBorderStyle,
        accent: AccentOverlays,
        surfaceBase: ColorSurfaceBase,
    ): Int {
        val pureBlack = surfaceBase.isPureBlackFamily
        return when (border) {
            ColorBorderStyle.NONE -> R.style.MpvThemeOverlay_Border_None
            ColorBorderStyle.MINIMAL -> if (pureBlack) {
                R.style.MpvThemeOverlay_BorderPureBlack_Minimal
            } else {
                R.style.MpvThemeOverlay_Border_Minimal
            }
            ColorBorderStyle.STANDARD -> if (pureBlack) {
                R.style.MpvThemeOverlay_BorderPureBlack_Standard
            } else {
                R.style.MpvThemeOverlay_Border_Standard
            }
            ColorBorderStyle.DEFINED -> if (pureBlack) {
                R.style.MpvThemeOverlay_BorderPureBlack_Defined
            } else {
                R.style.MpvThemeOverlay_Border_Defined
            }
            ColorBorderStyle.ACCENT_TINTED -> accent.borderAccent
        }
    }

    @StyleRes
    private fun focusOutlineOverlayFor(outline: ColorFocusOutlineMode): Int? = when (outline) {
        ColorFocusOutlineMode.FOLLOW_ACCENT -> null
        ColorFocusOutlineMode.WHITE -> R.style.MpvThemeOverlay_FocusOutline_White
        ColorFocusOutlineMode.SILVER -> R.style.MpvThemeOverlay_FocusOutline_Silver
        ColorFocusOutlineMode.WARM_WHITE -> R.style.MpvThemeOverlay_FocusOutline_WarmWhite
    }

    @StyleRes
    private fun focusWashOverlayFor(wash: ColorFocusWashStrength, accent: AccentOverlays): Int? = when (wash) {
        ColorFocusWashStrength.OFF -> R.style.MpvThemeOverlay_FocusWash_Off
        ColorFocusWashStrength.SUBTLE -> accent.focusWashSubtle
        ColorFocusWashStrength.STANDARD -> null
        ColorFocusWashStrength.VIVID -> accent.focusWashVivid
    }

    @StyleRes
    private fun activeIndicatorOverlayFor(indicator: ColorActiveIndicatorMode): Int? = when (indicator) {
        ColorActiveIndicatorMode.FOLLOW_ACCENT -> null
        ColorActiveIndicatorMode.WHITE -> R.style.MpvThemeOverlay_ActiveIndicator_White
        ColorActiveIndicatorMode.GOLD -> R.style.MpvThemeOverlay_ActiveIndicator_Gold
        ColorActiveIndicatorMode.EMERALD -> R.style.MpvThemeOverlay_ActiveIndicator_Emerald
        ColorActiveIndicatorMode.GLACIER -> R.style.MpvThemeOverlay_ActiveIndicator_Glacier
        ColorActiveIndicatorMode.CRIMSON -> R.style.MpvThemeOverlay_ActiveIndicator_Crimson
    }

    @StyleRes
    private fun textOverlayFor(tone: ColorTextTone, contrast: ColorTextContrast): Int = when (tone) {
        ColorTextTone.CRISP_WHITE -> when (contrast) {
            ColorTextContrast.SOFT -> R.style.MpvThemeOverlay_Text_CrispSoft
            ColorTextContrast.BALANCED -> R.style.MpvThemeOverlay_Text_CrispBalanced
            ColorTextContrast.HIGH -> R.style.MpvThemeOverlay_Text_CrispHigh
        }
        ColorTextTone.WARM_WHITE -> when (contrast) {
            ColorTextContrast.SOFT -> R.style.MpvThemeOverlay_Text_WarmSoft
            ColorTextContrast.BALANCED -> R.style.MpvThemeOverlay_Text_WarmBalanced
            ColorTextContrast.HIGH -> R.style.MpvThemeOverlay_Text_WarmHigh
        }
        ColorTextTone.COOL_ICE -> when (contrast) {
            ColorTextContrast.SOFT -> R.style.MpvThemeOverlay_Text_CoolSoft
            ColorTextContrast.BALANCED -> R.style.MpvThemeOverlay_Text_CoolBalanced
            ColorTextContrast.HIGH -> R.style.MpvThemeOverlay_Text_CoolHigh
        }
        ColorTextTone.SOFT_PAPER -> when (contrast) {
            ColorTextContrast.SOFT -> R.style.MpvThemeOverlay_Text_SoftSoft
            ColorTextContrast.BALANCED -> R.style.MpvThemeOverlay_Text_SoftBalanced
            ColorTextContrast.HIGH -> R.style.MpvThemeOverlay_Text_SoftHigh
        }
    }

    private val DEFAULT_ACCENT_OVERLAYS = AccentOverlays(
        accent = R.style.MpvThemeOverlay_Accent_Nova,
        surfaceSubtle = R.style.MpvThemeOverlay_SurfaceSubtle_Nova,
        surfaceRich = R.style.MpvThemeOverlay_SurfaceRich_Nova,
        borderAccent = R.style.MpvThemeOverlay_BorderAccent_Nova,
        focusWashSubtle = R.style.MpvThemeOverlay_FocusWashSubtle_Nova,
        focusWashVivid = R.style.MpvThemeOverlay_FocusWashVivid_Nova,
    )

    private val ACCENT_OVERLAYS: Map<String, AccentOverlays> = mapOf(
        "nova" to DEFAULT_ACCENT_OVERLAYS,
        "crimson" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Crimson,
            R.style.MpvThemeOverlay_SurfaceSubtle_Crimson,
            R.style.MpvThemeOverlay_SurfaceRich_Crimson,
            R.style.MpvThemeOverlay_BorderAccent_Crimson,
            R.style.MpvThemeOverlay_FocusWashSubtle_Crimson,
            R.style.MpvThemeOverlay_FocusWashVivid_Crimson,
        ),
        "coral" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Coral,
            R.style.MpvThemeOverlay_SurfaceSubtle_Coral,
            R.style.MpvThemeOverlay_SurfaceRich_Coral,
            R.style.MpvThemeOverlay_BorderAccent_Coral,
            R.style.MpvThemeOverlay_FocusWashSubtle_Coral,
            R.style.MpvThemeOverlay_FocusWashVivid_Coral,
        ),
        "amber" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Amber,
            R.style.MpvThemeOverlay_SurfaceSubtle_Amber,
            R.style.MpvThemeOverlay_SurfaceRich_Amber,
            R.style.MpvThemeOverlay_BorderAccent_Amber,
            R.style.MpvThemeOverlay_FocusWashSubtle_Amber,
            R.style.MpvThemeOverlay_FocusWashVivid_Amber,
        ),
        "gold" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Gold,
            R.style.MpvThemeOverlay_SurfaceSubtle_Gold,
            R.style.MpvThemeOverlay_SurfaceRich_Gold,
            R.style.MpvThemeOverlay_BorderAccent_Gold,
            R.style.MpvThemeOverlay_FocusWashSubtle_Gold,
            R.style.MpvThemeOverlay_FocusWashVivid_Gold,
        ),
        "copper" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Copper,
            R.style.MpvThemeOverlay_SurfaceSubtle_Copper,
            R.style.MpvThemeOverlay_SurfaceRich_Copper,
            R.style.MpvThemeOverlay_BorderAccent_Copper,
            R.style.MpvThemeOverlay_FocusWashSubtle_Copper,
            R.style.MpvThemeOverlay_FocusWashVivid_Copper,
        ),
        "lime" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Lime,
            R.style.MpvThemeOverlay_SurfaceSubtle_Lime,
            R.style.MpvThemeOverlay_SurfaceRich_Lime,
            R.style.MpvThemeOverlay_BorderAccent_Lime,
            R.style.MpvThemeOverlay_FocusWashSubtle_Lime,
            R.style.MpvThemeOverlay_FocusWashVivid_Lime,
        ),
        "emerald" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Emerald,
            R.style.MpvThemeOverlay_SurfaceSubtle_Emerald,
            R.style.MpvThemeOverlay_SurfaceRich_Emerald,
            R.style.MpvThemeOverlay_BorderAccent_Emerald,
            R.style.MpvThemeOverlay_FocusWashSubtle_Emerald,
            R.style.MpvThemeOverlay_FocusWashVivid_Emerald,
        ),
        "teal" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Teal,
            R.style.MpvThemeOverlay_SurfaceSubtle_Teal,
            R.style.MpvThemeOverlay_SurfaceRich_Teal,
            R.style.MpvThemeOverlay_BorderAccent_Teal,
            R.style.MpvThemeOverlay_FocusWashSubtle_Teal,
            R.style.MpvThemeOverlay_FocusWashVivid_Teal,
        ),
        "cyan" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Cyan,
            R.style.MpvThemeOverlay_SurfaceSubtle_Cyan,
            R.style.MpvThemeOverlay_SurfaceRich_Cyan,
            R.style.MpvThemeOverlay_BorderAccent_Cyan,
            R.style.MpvThemeOverlay_FocusWashSubtle_Cyan,
            R.style.MpvThemeOverlay_FocusWashVivid_Cyan,
        ),
        "glacier" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Glacier,
            R.style.MpvThemeOverlay_SurfaceSubtle_Glacier,
            R.style.MpvThemeOverlay_SurfaceRich_Glacier,
            R.style.MpvThemeOverlay_BorderAccent_Glacier,
            R.style.MpvThemeOverlay_FocusWashSubtle_Glacier,
            R.style.MpvThemeOverlay_FocusWashVivid_Glacier,
        ),
        "ocean" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Ocean,
            R.style.MpvThemeOverlay_SurfaceSubtle_Ocean,
            R.style.MpvThemeOverlay_SurfaceRich_Ocean,
            R.style.MpvThemeOverlay_BorderAccent_Ocean,
            R.style.MpvThemeOverlay_FocusWashSubtle_Ocean,
            R.style.MpvThemeOverlay_FocusWashVivid_Ocean,
        ),
        "indigo" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Indigo,
            R.style.MpvThemeOverlay_SurfaceSubtle_Indigo,
            R.style.MpvThemeOverlay_SurfaceRich_Indigo,
            R.style.MpvThemeOverlay_BorderAccent_Indigo,
            R.style.MpvThemeOverlay_FocusWashSubtle_Indigo,
            R.style.MpvThemeOverlay_FocusWashVivid_Indigo,
        ),
        "violet" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Violet,
            R.style.MpvThemeOverlay_SurfaceSubtle_Violet,
            R.style.MpvThemeOverlay_SurfaceRich_Violet,
            R.style.MpvThemeOverlay_BorderAccent_Violet,
            R.style.MpvThemeOverlay_FocusWashSubtle_Violet,
            R.style.MpvThemeOverlay_FocusWashVivid_Violet,
        ),
        "rose" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Rose,
            R.style.MpvThemeOverlay_SurfaceSubtle_Rose,
            R.style.MpvThemeOverlay_SurfaceRich_Rose,
            R.style.MpvThemeOverlay_BorderAccent_Rose,
            R.style.MpvThemeOverlay_FocusWashSubtle_Rose,
            R.style.MpvThemeOverlay_FocusWashVivid_Rose,
        ),
        "blush" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Blush,
            R.style.MpvThemeOverlay_SurfaceSubtle_Blush,
            R.style.MpvThemeOverlay_SurfaceRich_Blush,
            R.style.MpvThemeOverlay_BorderAccent_Blush,
            R.style.MpvThemeOverlay_FocusWashSubtle_Blush,
            R.style.MpvThemeOverlay_FocusWashVivid_Blush,
        ),
        "slate" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Slate,
            R.style.MpvThemeOverlay_SurfaceSubtle_Slate,
            R.style.MpvThemeOverlay_SurfaceRich_Slate,
            R.style.MpvThemeOverlay_BorderAccent_Slate,
            R.style.MpvThemeOverlay_FocusWashSubtle_Slate,
            R.style.MpvThemeOverlay_FocusWashVivid_Slate,
        ),
        "chrome" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Chrome,
            R.style.MpvThemeOverlay_SurfaceSubtle_Chrome,
            R.style.MpvThemeOverlay_SurfaceRich_Chrome,
            R.style.MpvThemeOverlay_BorderAccent_Chrome,
            R.style.MpvThemeOverlay_FocusWashSubtle_Chrome,
            R.style.MpvThemeOverlay_FocusWashVivid_Chrome,
        ),
        "oyster" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Oyster,
            R.style.MpvThemeOverlay_SurfaceSubtle_Oyster,
            R.style.MpvThemeOverlay_SurfaceRich_Oyster,
            R.style.MpvThemeOverlay_BorderAccent_Oyster,
            R.style.MpvThemeOverlay_FocusWashSubtle_Oyster,
            R.style.MpvThemeOverlay_FocusWashVivid_Oyster,
        ),
        "ivory" to AccentOverlays(
            R.style.MpvThemeOverlay_Accent_Ivory,
            R.style.MpvThemeOverlay_SurfaceSubtle_Ivory,
            R.style.MpvThemeOverlay_SurfaceRich_Ivory,
            R.style.MpvThemeOverlay_BorderAccent_Ivory,
            R.style.MpvThemeOverlay_FocusWashSubtle_Ivory,
            R.style.MpvThemeOverlay_FocusWashVivid_Ivory,
        ),
    )
}

private const val DEFAULT_DISABLED_SWITCH_THUMB = 0xFF606060.toInt()
private const val SWITCH_TRACK_OFF_ALPHA = 71
private const val SWITCH_DISABLED_ON_TRACK_ALPHA = 76
private const val SWITCH_DISABLED_OFF_TRACK_ALPHA = 26

private val CUSTOM_SWITCH_STATES = arrayOf(
    intArrayOf(-android.R.attr.state_enabled, android.R.attr.state_checked),
    intArrayOf(-android.R.attr.state_enabled),
    intArrayOf(android.R.attr.state_checked),
    intArrayOf(),
)

private data class SwitchTintCacheKey(
    @ColorInt val accent: Int,
    @ColorInt val accentDeep: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val disabledThumb: Int,
)

private data class CachedSwitchTints(
    val key: SwitchTintCacheKey,
    val thumb: ColorStateList,
    val track: ColorStateList,
)

@Volatile
private var cachedCustomSwitchTints: CachedSwitchTints? = null

private fun applyCustomAccentSwitchTint(node: SwitchCompat, @ColorInt textPrimary: Int) {
    val ctx = node.context
    val accent = AppearanceTheme.resolveColorRes(ctx, R.attr.mpvAccent, R.color.tv_purple)
    val accentDeep = AppearanceTheme.resolveColorRes(ctx, R.attr.mpvAccentDeep, R.color.tv_purple_deep)
    val disabledThumb = AppearanceTheme.resolveColor(
        ctx,
        R.attr.mpvSwitchThumbDisabled,
        DEFAULT_DISABLED_SWITCH_THUMB,
    )
    val key = SwitchTintCacheKey(accent, accentDeep, textPrimary, disabledThumb)
    val tints = cachedCustomSwitchTints?.takeIf { it.key == key } ?: buildSwitchTints(key).also {
        cachedCustomSwitchTints = it
    }
    if (node.thumbTintList !== tints.thumb) node.thumbTintList = tints.thumb
    if (node.trackTintList !== tints.track) node.trackTintList = tints.track
}

private fun buildSwitchTints(key: SwitchTintCacheKey): CachedSwitchTints {
    val thumb = ColorStateList(
        CUSTOM_SWITCH_STATES,
        intArrayOf(key.accentDeep, key.disabledThumb, key.accent, key.textPrimary),
    )
    val trackDisabledOn = Color.argb(
        SWITCH_DISABLED_ON_TRACK_ALPHA,
        Color.red(key.accentDeep),
        Color.green(key.accentDeep),
        Color.blue(key.accentDeep),
    )
    val trackDisabledOff = Color.argb(
        SWITCH_DISABLED_OFF_TRACK_ALPHA,
        Color.red(key.textPrimary),
        Color.green(key.textPrimary),
        Color.blue(key.textPrimary),
    )
    val trackOff = Color.argb(
        SWITCH_TRACK_OFF_ALPHA,
        Color.red(key.textPrimary),
        Color.green(key.textPrimary),
        Color.blue(key.textPrimary),
    )
    val track = ColorStateList(
        CUSTOM_SWITCH_STATES,
        intArrayOf(trackDisabledOn, trackDisabledOff, key.accentDeep, trackOff),
    )
    return CachedSwitchTints(key, thumb, track)
}
