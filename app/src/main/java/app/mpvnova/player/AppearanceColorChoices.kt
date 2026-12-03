@file:Suppress("MagicNumber", "MatchingDeclarationName")

package app.mpvnova.player

import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.annotation.StringRes

internal data class AppearanceColorChoice(
    val value: String,
    @param:StringRes val labelRes: Int,
    @param:ColorInt val color: Int,
)

internal val appearanceColorChoices = listOf(
    AppearanceColorChoice("nova", R.string.appearance_theme_white, Color.WHITE),
    AppearanceColorChoice("crimson", R.string.appearance_theme_crimson, Color.rgb(232, 84, 98)),
    AppearanceColorChoice("coral", R.string.appearance_theme_coral, Color.rgb(238, 122, 90)),
    AppearanceColorChoice("amber", R.string.appearance_theme_amber, Color.rgb(240, 157, 56)),
    AppearanceColorChoice("gold", R.string.appearance_theme_gold, Color.rgb(235, 192, 76)),
    AppearanceColorChoice("copper", R.string.appearance_theme_copper, Color.rgb(198, 130, 75)),
    AppearanceColorChoice("lime", R.string.appearance_theme_lime, Color.rgb(168, 186, 70)),
    AppearanceColorChoice("emerald", R.string.appearance_theme_emerald, Color.rgb(75, 201, 132)),
    AppearanceColorChoice("teal", R.string.appearance_theme_teal, Color.rgb(54, 204, 184)),
    AppearanceColorChoice("cyan", R.string.appearance_theme_cyan, Color.rgb(56, 191, 224)),
    AppearanceColorChoice("glacier", R.string.appearance_theme_glacier, Color.rgb(110, 182, 247)),
    AppearanceColorChoice("ocean", R.string.appearance_theme_ocean, Color.rgb(75, 142, 242)),
    AppearanceColorChoice("indigo", R.string.appearance_theme_indigo, Color.rgb(106, 122, 242)),
    AppearanceColorChoice("violet", R.string.appearance_theme_violet, Color.rgb(169, 124, 245)),
    AppearanceColorChoice("rose", R.string.appearance_theme_rose, Color.rgb(232, 88, 142)),
    AppearanceColorChoice("blush", R.string.appearance_theme_blush, Color.rgb(224, 138, 168)),
    AppearanceColorChoice("slate", R.string.appearance_theme_slate, Color.rgb(142, 164, 181)),
    AppearanceColorChoice("chrome", R.string.appearance_theme_chrome, Color.rgb(189, 199, 212)),
    AppearanceColorChoice("oyster", R.string.appearance_theme_oyster, Color.rgb(200, 182, 166)),
    AppearanceColorChoice("ivory", R.string.appearance_theme_ivory, Color.rgb(218, 200, 154)),
)

internal fun appearanceColorChoice(value: String?): AppearanceColorChoice =
    appearanceColorChoices.firstOrNull { it.value == value } ?: appearanceColorChoices.first()
