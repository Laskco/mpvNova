@file:Suppress("MagicNumber")

package app.mpvnova.player

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat

internal enum class PlayerTitlePart {
    SEASON,
    EPISODE_NUMBER,
    TITLE,
    EPISODE_TITLE,
    DATE,
    CLOCK,
    ENDS_AT,
}

internal enum class PlayerTitleWeight(val value: Int) {
    LIGHT(300),
    REGULAR(400),
    MEDIUM(500),
    SEMIBOLD(600),
    BOLD(700),
    EXTRABOLD(800),
    BLACK(900),
}

internal enum class PlayerTitleColor(val appearanceValue: String?) {
    APP_COLOR(null),
    WHITE("nova"),
    CRIMSON("crimson"),
    CORAL("coral"),
    AMBER("amber"),
    GOLD("gold"),
    COPPER("copper"),
    LIME("lime"),
    EMERALD("emerald"),
    TEAL("teal"),
    CYAN("cyan"),
    GLACIER("glacier"),
    OCEAN("ocean"),
    INDIGO("indigo"),
    VIOLET("violet"),
    ROSE("rose"),
    BLUSH("blush"),
    SLATE("slate"),
    CHROME("chrome"),
    OYSTER("oyster"),
    IVORY("ivory"),
}

internal enum class PlayerTitleShadow(val radius: Float, val dy: Float, val alpha: Int) {
    OFF(0f, 0f, 0),
    SUBTLE(1f, 0.5f, 0x78),
    SOFT(1.25f, 0.75f, 0xB3),
    STRONG(2.5f, 1f, 0xD8),
    HEAVY(3.5f, 1.5f, 0xEE),
}

internal enum class PlayerTitleTextCase {
    ORIGINAL,
    UPPERCASE,
    LOWERCASE,
    TITLE_CASE,
}

internal enum class PlayerTitleLongTextMode { DEFAULT, WRAP, ELLIPSIS, MARQUEE }

internal enum class PlayerTitleMetadataFormat { WORDS, PADDED, COMPACT }

internal enum class PlayerTitleSeparator(val text: String) {
    DOT("\u2022"),
    DASH("-"),
    BAR("|"),
    SLASH("/"),
    NONE(""),
}

internal enum class PlayerTitlePanelAlignment {
    START,
    CENTER,
    END,
}

internal data class PlayerTitlePanelStyle(
    val surface: PlayerPanelSurface,
    val opacityPercent: Int,
    val accentStrengthPercent: Int,
    val gradientEnabled: Boolean,
    val outlineEnabled: Boolean,
    val outlineWidthDp: Int,
    val cornerRadiusDp: Int,
    val elevationDp: Int,
    val horizontalPaddingDp: Int,
    val verticalPaddingDp: Int,
    val contentSpacingDp: Int,
    val alignment: PlayerTitlePanelAlignment,
    val contentAlignment: PlayerTitlePanelAlignment,
    val widthPercent: Int,
    val verticalOffsetDp: Int,
    val manualPosition: Boolean = false,
    val horizontalOffsetDp: Int = PLAYER_TITLE_DEFAULT_HORIZONTAL_OFFSET_DP,
) {
    fun normalized(): PlayerTitlePanelStyle = copy(
        opacityPercent = opacityPercent.coerceIn(MIN_PERCENT, MAX_PERCENT),
        accentStrengthPercent = accentStrengthPercent.coerceIn(MIN_PERCENT, MAX_PERCENT),
        outlineWidthDp = outlineWidthDp.coerceIn(MIN_OUTLINE_WIDTH_DP, MAX_OUTLINE_WIDTH_DP),
        cornerRadiusDp = cornerRadiusDp.coerceIn(MIN_CORNER_RADIUS_DP, MAX_CORNER_RADIUS_DP),
        elevationDp = elevationDp.coerceIn(MIN_ELEVATION_DP, MAX_ELEVATION_DP),
        horizontalPaddingDp = horizontalPaddingDp.coerceIn(MIN_PANEL_PADDING_DP, MAX_PANEL_PADDING_DP),
        verticalPaddingDp = verticalPaddingDp.coerceIn(MIN_PANEL_PADDING_DP, MAX_PANEL_PADDING_DP),
        contentSpacingDp = contentSpacingDp.coerceIn(
            PLAYER_TITLE_MIN_CONTENT_SPACING_DP,
            PLAYER_TITLE_MAX_CONTENT_SPACING_DP,
        ),
        widthPercent = if (widthPercent == PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT) {
            PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT
        } else {
            widthPercent.coerceIn(
                PLAYER_TITLE_MIN_PANEL_WIDTH_PERCENT,
                PLAYER_TITLE_MAX_PANEL_WIDTH_PERCENT,
            )
        },
        verticalOffsetDp = verticalOffsetDp.coerceIn(
            PLAYER_TITLE_MIN_VERTICAL_OFFSET_DP,
            PLAYER_TITLE_MAX_VERTICAL_OFFSET_DP,
        ),
        horizontalOffsetDp = horizontalOffsetDp.coerceIn(
            PLAYER_TITLE_MIN_HORIZONTAL_OFFSET_DP,
            PLAYER_TITLE_MAX_HORIZONTAL_OFFSET_DP,
        ),
    )

    companion object {
        val TITLE_DEFAULT = PlayerTitlePanelStyle(
            surface = PlayerPanelSurface.GLASS,
            opacityPercent = PLAYER_TITLE_DEFAULT_PANEL_OPACITY_PERCENT,
            accentStrengthPercent = 0,
            gradientEnabled = true,
            outlineEnabled = true,
            outlineWidthDp = 1,
            cornerRadiusDp = 22,
            elevationDp = 8,
            horizontalPaddingDp = 18,
            verticalPaddingDp = 10,
            contentSpacingDp = 4,
            alignment = PlayerTitlePanelAlignment.CENTER,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
            widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
            verticalOffsetDp = 20,
        )
        val CLOCK_DEFAULT = TITLE_DEFAULT.copy(
            horizontalPaddingDp = 16,
            verticalPaddingDp = 12,
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
        )
    }
}

internal enum class PlayerTitleUnit {
    CONTEXT,
    TITLE,
    EPISODE_TITLE,
}

internal enum class PlayerClockUnit {
    DATE,
    CLOCK,
    ENDS_AT,
}

internal data class PlayerTitleTextStyle(
    val font: String,
    val sizeSp: Float,
    val weight: PlayerTitleWeight,
    val letterSpacing: Float,
    val color: PlayerTitleColor,
    val shadow: PlayerTitleShadow,
    val italic: Boolean,
    val opacityPercent: Int,
    val visible: Boolean,
    val textCase: PlayerTitleTextCase,
    val outlineWidthDp: Float,
    val outlineColor: PlayerTitleColor,
    val shadowStrengthPercent: Int,
    val backgroundEnabled: Boolean,
    val backgroundStrengthPercent: Int,
    val longTextMode: PlayerTitleLongTextMode = PlayerTitleLongTextMode.DEFAULT,
    val maxLines: Int = 0,
    val wrappedLineSpacingDp: Int = 0,
    val horizontalOffsetDp: Int = 0,
    val verticalOffsetDp: Int = 0,
    val customColorHex: String? = null,
    val customOutlineColorHex: String? = null,
)

internal data class PlayerTitleStyle(
    val season: PlayerTitleTextStyle,
    val episodeNumber: PlayerTitleTextStyle,
    val title: PlayerTitleTextStyle,
    val episodeTitle: PlayerTitleTextStyle,
    val date: PlayerTitleTextStyle,
    val clock: PlayerTitleTextStyle,
    val endsAt: PlayerTitleTextStyle,
    val separator: PlayerTitleSeparator,
    val titleOrder: List<PlayerTitleUnit>,
    val clockOrder: List<PlayerClockUnit>,
    val titlePanel: PlayerTitlePanelStyle,
    val clockPanel: PlayerTitlePanelStyle,
    val metadataFormat: PlayerTitleMetadataFormat = PlayerTitleMetadataFormat.WORDS,
    val combinedPanels: Boolean = false,
) {
    val titlePanelOpacityPercent: Int get() = titlePanel.opacityPercent
    val clockPanelOpacityPercent: Int get() = clockPanel.opacityPercent

    fun forPart(part: PlayerTitlePart): PlayerTitleTextStyle = when (part) {
        PlayerTitlePart.SEASON -> season
        PlayerTitlePart.EPISODE_NUMBER -> episodeNumber
        PlayerTitlePart.TITLE -> title
        PlayerTitlePart.EPISODE_TITLE -> episodeTitle
        PlayerTitlePart.DATE -> date
        PlayerTitlePart.CLOCK -> clock
        PlayerTitlePart.ENDS_AT -> endsAt
    }

    fun withPart(part: PlayerTitlePart, value: PlayerTitleTextStyle): PlayerTitleStyle = when (part) {
        PlayerTitlePart.SEASON -> copy(season = value)
        PlayerTitlePart.EPISODE_NUMBER -> copy(episodeNumber = value)
        PlayerTitlePart.TITLE -> copy(title = value)
        PlayerTitlePart.EPISODE_TITLE -> copy(episodeTitle = value)
        PlayerTitlePart.DATE -> copy(date = value)
        PlayerTitlePart.CLOCK -> copy(clock = value)
        PlayerTitlePart.ENDS_AT -> copy(endsAt = value)
    }

    companion object {
        const val INHERIT_FONT = "inherit"

        val DEFAULT = PlayerTitleStyle(
            season = PlayerTitleTextStyle(
                font = INHERIT_FONT,
                sizeSp = 14f,
                weight = PlayerTitleWeight.SEMIBOLD,
                letterSpacing = 0.06f,
                color = PlayerTitleColor.APP_COLOR,
                shadow = PlayerTitleShadow.SOFT,
                italic = false,
                opacityPercent = 100,
                visible = true,
                textCase = PlayerTitleTextCase.ORIGINAL,
                outlineWidthDp = PLAYER_TITLE_DEFAULT_OUTLINE_WIDTH_DP,
                outlineColor = PlayerTitleColor.APP_COLOR,
                shadowStrengthPercent = PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
                backgroundEnabled = false,
                backgroundStrengthPercent = PLAYER_TITLE_DEFAULT_BACKGROUND_STRENGTH_PERCENT,
            ),
            episodeNumber = PlayerTitleTextStyle(
                font = INHERIT_FONT,
                sizeSp = 14f,
                weight = PlayerTitleWeight.SEMIBOLD,
                letterSpacing = 0.06f,
                color = PlayerTitleColor.APP_COLOR,
                shadow = PlayerTitleShadow.SOFT,
                italic = false,
                opacityPercent = 100,
                visible = true,
                textCase = PlayerTitleTextCase.ORIGINAL,
                outlineWidthDp = PLAYER_TITLE_DEFAULT_OUTLINE_WIDTH_DP,
                outlineColor = PlayerTitleColor.APP_COLOR,
                shadowStrengthPercent = PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
                backgroundEnabled = false,
                backgroundStrengthPercent = PLAYER_TITLE_DEFAULT_BACKGROUND_STRENGTH_PERCENT,
            ),
            title = PlayerTitleTextStyle(
                font = INHERIT_FONT,
                sizeSp = PLAYER_TITLE_MAX_TEXT_SIZE_SP,
                weight = PlayerTitleWeight.SEMIBOLD,
                letterSpacing = 0f,
                color = PlayerTitleColor.WHITE,
                shadow = PlayerTitleShadow.SOFT,
                italic = false,
                opacityPercent = 100,
                visible = true,
                textCase = PlayerTitleTextCase.ORIGINAL,
                outlineWidthDp = PLAYER_TITLE_DEFAULT_OUTLINE_WIDTH_DP,
                outlineColor = PlayerTitleColor.APP_COLOR,
                shadowStrengthPercent = PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
                backgroundEnabled = false,
                backgroundStrengthPercent = PLAYER_TITLE_DEFAULT_BACKGROUND_STRENGTH_PERCENT,
            ),
            episodeTitle = PlayerTitleTextStyle(
                font = INHERIT_FONT,
                sizeSp = 13.75f,
                weight = PlayerTitleWeight.SEMIBOLD,
                letterSpacing = 0f,
                color = PlayerTitleColor.WHITE,
                shadow = PlayerTitleShadow.SOFT,
                italic = false,
                opacityPercent = 100,
                visible = true,
                textCase = PlayerTitleTextCase.ORIGINAL,
                outlineWidthDp = PLAYER_TITLE_DEFAULT_OUTLINE_WIDTH_DP,
                outlineColor = PlayerTitleColor.APP_COLOR,
                shadowStrengthPercent = PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
                backgroundEnabled = false,
                backgroundStrengthPercent = PLAYER_TITLE_DEFAULT_BACKGROUND_STRENGTH_PERCENT,
            ),
            date = clockTextDefault(
                sizeSp = 12f,
                weight = PlayerTitleWeight.SEMIBOLD,
                color = PlayerTitleColor.CHROME,
            ),
            clock = clockTextDefault(
                sizeSp = PLAYER_TITLE_MAX_TEXT_SIZE_SP,
                weight = PlayerTitleWeight.BLACK,
                color = PlayerTitleColor.WHITE,
            ),
            endsAt = clockTextDefault(
                sizeSp = 12f,
                weight = PlayerTitleWeight.SEMIBOLD,
                color = PlayerTitleColor.CHROME,
            ),
            separator = PlayerTitleSeparator.DOT,
            titleOrder = PlayerTitleUnit.entries,
            clockOrder = PlayerClockUnit.entries,
            titlePanel = PlayerTitlePanelStyle.TITLE_DEFAULT,
            clockPanel = PlayerTitlePanelStyle.CLOCK_DEFAULT,
        )

        fun defaultFor(part: PlayerTitlePart): PlayerTitleTextStyle = DEFAULT.forPart(part)

        private fun clockTextDefault(
            sizeSp: Float,
            weight: PlayerTitleWeight,
            color: PlayerTitleColor,
        ) = PlayerTitleTextStyle(
            font = INHERIT_FONT,
            sizeSp = sizeSp,
            weight = weight,
            letterSpacing = 0f,
            color = color,
            shadow = PlayerTitleShadow.SOFT,
            italic = false,
            opacityPercent = 100,
            visible = true,
            textCase = PlayerTitleTextCase.ORIGINAL,
            outlineWidthDp = PLAYER_TITLE_DEFAULT_OUTLINE_WIDTH_DP,
            outlineColor = PlayerTitleColor.APP_COLOR,
            shadowStrengthPercent = PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
            backgroundEnabled = false,
            backgroundStrengthPercent = PLAYER_TITLE_DEFAULT_BACKGROUND_STRENGTH_PERCENT,
        )
    }
}

@Suppress("TooManyFunctions")
internal object PlayerTitleStyleStore {
    private const val PREFIX = "player_title_style"

    fun read(prefs: SharedPreferences): PlayerTitleStyle = read(prefs.all)

    fun read(values: Map<String, *>): PlayerTitleStyle = PlayerTitleStyle(
        season = readPart(values, PlayerTitlePart.SEASON),
        episodeNumber = readPart(values, PlayerTitlePart.EPISODE_NUMBER),
        title = readPart(values, PlayerTitlePart.TITLE),
        episodeTitle = readPart(values, PlayerTitlePart.EPISODE_TITLE),
        date = readPart(values, PlayerTitlePart.DATE),
        clock = readPart(values, PlayerTitlePart.CLOCK),
        endsAt = readPart(values, PlayerTitlePart.ENDS_AT),
        separator = enumValueOrDefault(
            values.getString(SEPARATOR_KEY, PlayerTitleStyle.DEFAULT.separator.name),
            PlayerTitleStyle.DEFAULT.separator,
        ),
        titleOrder = readOrder(
            values.getString(TITLE_ORDER_KEY, null),
            PlayerTitleUnit.entries,
        ),
        clockOrder = readOrder(
            values.getString(CLOCK_ORDER_KEY, null),
            PlayerClockUnit.entries,
        ),
        titlePanel = PlayerTitlePanelStyleStore.readTitle(values),
        clockPanel = PlayerTitlePanelStyleStore.readClock(values),
        metadataFormat = enumValueOrDefault(
            values["${PREFIX}_metadata_format"] as? String,
            PlayerTitleMetadataFormat.WORDS,
        ),
        combinedPanels = values["${PREFIX}_combined_panels"] as? Boolean ?: false,
    )

    fun writePart(
        prefs: SharedPreferences,
        part: PlayerTitlePart,
        style: PlayerTitleTextStyle,
    ) {
        prefs.edit().putPart(part, style).apply()
    }

    private fun SharedPreferences.Editor.putPart(
        part: PlayerTitlePart,
        style: PlayerTitleTextStyle,
    ): SharedPreferences.Editor {
        val key = part.keySegment()
        return this
            .putString("${PREFIX}_${key}_font", style.font)
            .putFloat("${PREFIX}_${key}_size", style.sizeSp)
            .putInt("${PREFIX}_${key}_weight", style.weight.value)
            .putFloat("${PREFIX}_${key}_spacing", style.letterSpacing)
            .putString("${PREFIX}_${key}_color", style.color.name)
            .putString("${PREFIX}_${key}_custom_color_hex", normalizeCustomHex(style.customColorHex))
            .putString("${PREFIX}_${key}_shadow", style.shadow.name)
            .putBoolean("${PREFIX}_${key}_italic", style.italic)
            .putInt("${PREFIX}_${key}_opacity", style.opacityPercent)
            .putBoolean("${PREFIX}_${key}_visible", style.visible)
            .putString("${PREFIX}_${key}_text_case", style.textCase.name)
            .putBoolean(
                "${PREFIX}_${key}_uppercase",
                style.textCase == PlayerTitleTextCase.UPPERCASE,
            )
            .putFloat("${PREFIX}_${key}_text_outline_width", style.outlineWidthDp)
            .putString("${PREFIX}_${key}_outline_color", style.outlineColor.name)
            .putString("${PREFIX}_${key}_custom_outline_color_hex", normalizeCustomHex(style.customOutlineColorHex))
            .putInt("${PREFIX}_${key}_shadow_strength", style.shadowStrengthPercent)
            .putBoolean("${PREFIX}_${key}_background_enabled", style.backgroundEnabled)
            .putInt("${PREFIX}_${key}_background_strength", style.backgroundStrengthPercent)
            .putString("${PREFIX}_${key}_long_text", style.longTextMode.name)
            .putInt("${PREFIX}_${key}_max_lines", style.maxLines)
            .putInt("${PREFIX}_${key}_line_spacing", style.wrappedLineSpacingDp)
            .putInt("${PREFIX}_${key}_text_offset_x", style.horizontalOffsetDp)
            .putInt("${PREFIX}_${key}_text_offset_y", style.verticalOffsetDp)
    }

    fun write(prefs: SharedPreferences, style: PlayerTitleStyle) {
        val normalized = style.normalized()
        prefs.edit().apply {
            PlayerTitlePart.entries.forEach { part -> putPart(part, normalized.forPart(part)) }
            putString(SEPARATOR_KEY, normalized.separator.name)
            putString("${PREFIX}_metadata_format", normalized.metadataFormat.name)
            putBoolean("${PREFIX}_combined_panels", normalized.combinedPanels)
            putString(TITLE_ORDER_KEY, normalized.titleOrder.joinToString(",") { it.name })
            putString(CLOCK_ORDER_KEY, normalized.clockOrder.joinToString(",") { it.name })
            PlayerTitlePanelStyleStore.writeTo(this, normalized)
        }.apply()
    }

    fun writeSeparator(prefs: SharedPreferences, separator: PlayerTitleSeparator) {
        prefs.edit().putString(SEPARATOR_KEY, separator.name).apply()
    }

    fun writeOrders(prefs: SharedPreferences, style: PlayerTitleStyle) {
        prefs.edit()
            .putString(TITLE_ORDER_KEY, style.titleOrder.joinToString(",") { it.name })
            .putString(CLOCK_ORDER_KEY, style.clockOrder.joinToString(",") { it.name })
            .apply()
    }

    fun resetPart(prefs: SharedPreferences, part: PlayerTitlePart) {
        writePart(prefs, part, PlayerTitleStyle.defaultFor(part))
        resetOrderForPart(prefs, part)
    }

    fun resetAll(prefs: SharedPreferences) {
        write(prefs, PlayerTitleStyle.DEFAULT)
    }

    private fun readPart(
        values: Map<String, *>,
        part: PlayerTitlePart,
    ): PlayerTitleTextStyle {
        val defaults = PlayerTitleStyle.defaultFor(part)
        val key = part.keySegment()
        val effects = readStoredPlayerTitleEffects(values, "${PREFIX}_${key}", defaults)
        return PlayerTitleTextStyle(
            font = values.getString("${PREFIX}_${key}_font", defaults.font)
                ?.takeIf { it == PlayerTitleStyle.INHERIT_FONT || UiFont.hasChoice(it) }
                ?: defaults.font,
            sizeSp = values.numericFloat("${PREFIX}_${key}_size", defaults.sizeSp)
                .coerceIn(PLAYER_TITLE_MIN_CUSTOM_SIZE_SP, PLAYER_TITLE_MAX_CUSTOM_SIZE_SP),
            weight = PlayerTitleWeight.entries.firstOrNull {
                it.value == values.getInt("${PREFIX}_${key}_weight", defaults.weight.value)
            } ?: defaults.weight,
            letterSpacing = values.numericFloat(
                "${PREFIX}_${key}_spacing",
                defaults.letterSpacing,
            ).coerceIn(PLAYER_TITLE_MIN_LETTER_SPACING, PLAYER_TITLE_MAX_LETTER_SPACING),
            color = enumValueOrDefault(
                values.getString("${PREFIX}_${key}_color", defaults.color.name),
                defaults.color,
            ),
            shadow = enumValueOrDefault(
                values.getString("${PREFIX}_${key}_shadow", defaults.shadow.name),
                defaults.shadow,
            ),
            italic = values.getBoolean("${PREFIX}_${key}_italic", defaults.italic),
            opacityPercent = values.getInt("${PREFIX}_${key}_opacity", defaults.opacityPercent)
                .coerceIn(PLAYER_TITLE_MIN_OPACITY_PERCENT, PLAYER_TITLE_MAX_OPACITY_PERCENT),
            visible = values.getBoolean("${PREFIX}_${key}_visible", defaults.visible),
            textCase = enumValueOrDefault(
                values.getString("${PREFIX}_${key}_text_case", null),
                if (values.getBoolean("${PREFIX}_${key}_uppercase", false)) {
                    PlayerTitleTextCase.UPPERCASE
                } else {
                    defaults.textCase
                },
            ),
            outlineWidthDp = effects.outlineWidthDp,
            outlineColor = effects.outlineColor,
            shadowStrengthPercent = effects.shadowStrengthPercent,
            backgroundEnabled = effects.backgroundEnabled,
            backgroundStrengthPercent = effects.backgroundStrengthPercent,
            longTextMode = enumValueOrDefault(
                values["${PREFIX}_${key}_long_text"] as? String,
                defaults.longTextMode,
            ),
            maxLines = values.numericInt("${PREFIX}_${key}_max_lines", 0).coerceIn(0, 8),
            wrappedLineSpacingDp = values.numericInt("${PREFIX}_${key}_line_spacing", 0)
                .coerceIn(0, 24),
            horizontalOffsetDp = values.numericInt("${PREFIX}_${key}_text_offset_x", 0)
                .coerceIn(-200, 200),
            verticalOffsetDp = values.numericInt("${PREFIX}_${key}_text_offset_y", 0)
                .coerceIn(-200, 200),
            customColorHex = normalizeCustomHex(values.getString("${PREFIX}_${key}_custom_color_hex", null)),
            customOutlineColorHex = normalizeCustomHex(
                values.getString("${PREFIX}_${key}_custom_outline_color_hex", null),
            ),
        )
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(raw: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == raw } ?: fallback

    private inline fun <reified T : Enum<T>> readOrder(
        raw: String?,
        defaults: List<T>,
    ): List<T> {
        val parsed = raw?.split(',')?.mapNotNull { name ->
            enumValues<T>().firstOrNull { it.name == name }
        }.orEmpty()
        return parsed.takeIf { it.size == defaults.size && it.toSet() == defaults.toSet() }
            ?: defaults
    }

    private fun resetOrderForPart(prefs: SharedPreferences, part: PlayerTitlePart) {
        writeOrders(prefs, read(prefs).resetPartPosition(part))
    }

    private fun PlayerTitlePart.keySegment(): String = when (this) {
        PlayerTitlePart.SEASON -> "season"
        PlayerTitlePart.EPISODE_NUMBER -> "episode_number"
        PlayerTitlePart.TITLE -> "title"
        PlayerTitlePart.EPISODE_TITLE -> "episode_title"
        PlayerTitlePart.DATE -> "date"
        PlayerTitlePart.CLOCK -> "clock"
        PlayerTitlePart.ENDS_AT -> "ends_at"
    }

    private const val SEPARATOR_KEY = "${PREFIX}_separator"
    private const val TITLE_ORDER_KEY = "${PREFIX}_title_order"
    private const val CLOCK_ORDER_KEY = "${PREFIX}_clock_order"
}

private data class StoredPlayerTitleEffects(
    val outlineWidthDp: Float,
    val outlineColor: PlayerTitleColor,
    val shadowStrengthPercent: Int,
    val backgroundEnabled: Boolean,
    val backgroundStrengthPercent: Int,
)

private fun readStoredPlayerTitleEffects(
    values: Map<String, *>,
    key: String,
    defaults: PlayerTitleTextStyle,
) = StoredPlayerTitleEffects(
    outlineWidthDp = values.numericFloat(
        "${key}_text_outline_width",
        // Older versions shared this key with the panel border. Preserve its last saved value.
        values.numericFloat("${key}_outline_width", defaults.outlineWidthDp),
    ).coerceIn(PLAYER_TITLE_MIN_OUTLINE_WIDTH_DP, PLAYER_TITLE_MAX_OUTLINE_WIDTH_DP),
    outlineColor = values.getString("${key}_outline_color", defaults.outlineColor.name)
        ?.let { raw -> PlayerTitleColor.entries.firstOrNull { it.name == raw } }
        ?: defaults.outlineColor,
    shadowStrengthPercent = values.getInt(
        "${key}_shadow_strength",
        defaults.shadowStrengthPercent,
    ).coerceIn(
        PLAYER_TITLE_MIN_EFFECT_STRENGTH_PERCENT,
        PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
    ),
    backgroundEnabled = values.getBoolean(
        "${key}_background_enabled",
        defaults.backgroundEnabled,
    ),
    backgroundStrengthPercent = values.getInt(
        "${key}_background_strength",
        defaults.backgroundStrengthPercent,
    ).coerceIn(
        PLAYER_TITLE_MIN_EFFECT_STRENGTH_PERCENT,
        PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
    ),
)

internal fun MPVActivity.applyPlayerTitleStyle(force: Boolean = false) {
    refreshPlayerTitleMetadataFormat()
    applyPlayerTitleVisibility()
    if (!force && appliedPlayerTitleStyle == playerTitleStyle)
        return
    resetPlayerTitleTextOffsets()
    applyPlayerTextOrder()
    applyPlayerTitleTextStyle(binding.playerTitleSeason, playerTitleStyle.season)
    applyPlayerTitleTextStyle(binding.playerTitleEpisodeNumber, playerTitleStyle.episodeNumber)
    val separatorStyle = listOf(playerTitleStyle.season, playerTitleStyle.episodeNumber)
        .maxBy(PlayerTitleTextStyle::sizeSp)
    applyPlayerTitleTextStyle(
        binding.playerTitleContextSeparator,
        separatorStyle.copy(
            letterSpacing = 0f,
            color = PlayerTitleColor.CHROME,
            italic = false,
            textCase = PlayerTitleTextCase.ORIGINAL,
            backgroundEnabled = false,
            horizontalOffsetDp = 0,
            verticalOffsetDp = 0,
        ),
    )
    applyPlayerTitleTextStyle(binding.playerTitlePrimary, playerTitleStyle.title)
    applyPlayerTitleTextStyle(binding.playerTitleSecondary, playerTitleStyle.episodeTitle)
    applyPlayerTitleTextStyle(binding.dateTextView, playerTitleStyle.date)
    applyPlayerTitleTextStyle(binding.clockTextView, playerTitleStyle.clock)
    applyPlayerTitleTextStyle(binding.endsAtTextView, playerTitleStyle.endsAt)
    applyPlayerTitlePanelGlass()
    applyPlayerTitleTextOffsets()
    fittedPlayerTitleText = null
    fittedPlayerTitleWidth = 0
    fittedPlayerTitleFontScale = 0f
    fittedPlayerTitlePreferredSizeSp = 0f
    appliedPlayerTitleStyle = playerTitleStyle
    updatePlayerTitleWidth()
    binding.outside.post { updatePlayerToastPlacement() }
}

private fun MPVActivity.applyPlayerTitleVisibility() {
    val seasonVisible = binding.playerTitleSeason.applyTitleVisibility(
        playerTitleStyle.season.visible,
    )
    val episodeVisible = binding.playerTitleEpisodeNumber.applyTitleVisibility(
        playerTitleStyle.episodeNumber.visible,
    )
    binding.playerTitleContextSeparator.apply {
        setTextIfChanged(if (playerTitleStyle.metadataFormat == PlayerTitleMetadataFormat.WORDS) {
            playerTitleStyle.separator.text
        } else "")
        val separatorVisible = seasonVisible && episodeVisible &&
            playerTitleStyle.separator != PlayerTitleSeparator.NONE &&
            playerTitleStyle.metadataFormat == PlayerTitleMetadataFormat.WORDS
        setVisibilityIfChanged(separatorVisible.toVisibility())
    }
    binding.playerTitleContextRow.setVisibilityIfChanged((seasonVisible || episodeVisible).toVisibility())
    binding.playerTitlePrimary.applyTitleVisibility(playerTitleStyle.title.visible)
    binding.playerTitleSecondary.applyTitleVisibility(playerTitleStyle.episodeTitle.visible)
    binding.dateTextView.applyTitleVisibility(
        playerTitleStyle.date.visible && (playerTextStylePreviewActive || showClockDate),
    )
    binding.clockTextView.applyTitleVisibility(playerTitleStyle.clock.visible)
    val endsAtAvailable = playerTextStylePreviewActive || binding.endsAtTextView.visibility == View.VISIBLE
    binding.endsAtTextView.applyTitleVisibility(playerTitleStyle.endsAt.visible && endsAtAvailable)
    syncPlayerTitleCombinedPanel()
}

private fun TextView.applyTitleVisibility(enabled: Boolean): Boolean {
    val shouldShow = enabled && text.isNotBlank()
    setVisibilityIfChanged(shouldShow.toVisibility())
    return shouldShow
}

private fun Boolean.toVisibility(): Int = if (this) View.VISIBLE else View.GONE

private fun MPVActivity.applyPlayerTitleTextStyle(
    view: TextView,
    style: PlayerTitleTextStyle,
) {
    view.applyPlayerTitleTextLayout(style)
    view.paint.isAntiAlias = true
    view.paint.isSubpixelText = true
    view.paint.isDither = true
    view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.sizeSp)
    view.letterSpacing = style.letterSpacing
    view.isAllCaps = false
    view.transformationMethod = playerTitleCaseTransformation(style.textCase)
    view.typeface = UiFont.typeface(
        context = this,
        value = style.font.takeUnless { it == PlayerTitleStyle.INHERIT_FONT }
            ?: UiFont.currentValue(this),
        weight = style.weight.value,
        italic = style.italic,
        fallback = view.typeface ?: Typeface.DEFAULT,
    )
    val baseColor = resolvePlayerTitleTextColor(style)
    view.setTextColor(
        Color.argb(
            PLAYER_TITLE_MAX_COLOR_CHANNEL * style.opacityPercent / PLAYER_TITLE_MAX_OPACITY_PERCENT,
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor),
        ),
    )
    val shadowAlpha = style.shadow.alpha * style.shadowStrengthPercent /
        PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT
    val outlineColor = resolvePlayerTitleOutlineColor(style)
    (view as? OutlinedTextView)?.setTextEffects(
        outlineWidthDp = style.outlineWidthDp,
        outlineColor = outlineColor,
        shadowRadiusDp = style.shadow.radius,
        shadowOffsetYDp = style.shadow.dy,
        shadowColor = Color.argb(shadowAlpha, 0, 0, 0),
    ) ?: view.setShadowLayer(
        style.shadow.radius,
        0f,
        style.shadow.dy,
        Color.argb(shadowAlpha, 0, 0, 0),
    )
    view.applyPlayerTitleBackground(style)
}

internal fun MPVActivity.resolvePlayerTitleTextColor(style: PlayerTitleTextStyle): Int =
    parseCustomHexColor(style.customColorHex) ?: resolvePlayerTitleColor(style.color)

internal fun MPVActivity.resolvePlayerTitleOutlineColor(style: PlayerTitleTextStyle): Int =
    parseCustomHexColor(style.customOutlineColorHex) ?: resolvePlayerOutlineColor(style.outlineColor)

private fun MPVActivity.resolvePlayerOutlineColor(color: PlayerTitleColor): Int =
    if (color == PlayerTitleColor.APP_COLOR) {
        PLAYER_TITLE_DEFAULT_OUTLINE_COLOR
    } else {
        resolvePlayerTitleColor(color)
    }

private fun TextView.applyPlayerTitleBackground(style: PlayerTitleTextStyle) {
    val left = paddingLeft
    val top = paddingTop
    val right = paddingRight
    val bottom = paddingBottom
    background = if (style.backgroundEnabled && style.backgroundStrengthPercent > 0) {
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = resources.displayMetrics.density * PLAYER_TITLE_BACKGROUND_RADIUS_DP
            setColor(
                Color.argb(
                    PLAYER_TITLE_MAX_COLOR_CHANNEL * style.backgroundStrengthPercent /
                        PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT,
                    0,
                    0,
                    0,
                ),
            )
        }
    } else {
        null
    }
    setPadding(left, top, right, bottom)
}

private fun MPVActivity.resolvePlayerTitleColor(color: PlayerTitleColor): Int {
    val appearanceValue = color.appearanceValue
        ?: return themedColor(R.attr.mpvAccentHot, R.color.tv_text)
    return appearanceColorChoices.firstOrNull { it.value == appearanceValue }?.color
        ?: color(R.color.tv_text)
}

private fun Context.color(@ColorRes colorRes: Int): Int = ContextCompat.getColor(this, colorRes)

internal fun Context.themedColor(attribute: Int, @ColorRes fallback: Int): Int =
    AppearanceTheme.resolveColorRes(this, attribute, fallback)

internal const val PLAYER_TITLE_MIN_CUSTOM_SIZE_SP = 10f
internal const val PLAYER_TITLE_MAX_LINES = 8
internal const val PLAYER_TITLE_MAX_WRAPPED_LINE_SPACING_DP = 24
internal const val PLAYER_TITLE_MAX_TEXT_OFFSET_DP = 200
internal const val PLAYER_TITLE_MAX_CUSTOM_SIZE_SP = 30f
internal const val PLAYER_TITLE_SIZE_STEP_SP = 0.5f
internal const val PLAYER_TITLE_MIN_LETTER_SPACING = -0.05f
internal const val PLAYER_TITLE_MAX_LETTER_SPACING = 0.12f
internal const val PLAYER_TITLE_LETTER_SPACING_STEP = 0.01f
internal const val PLAYER_TITLE_MIN_OPACITY_PERCENT = 40
internal const val PLAYER_TITLE_MAX_OPACITY_PERCENT = 100
internal const val PLAYER_TITLE_OPACITY_STEP_PERCENT = 10
internal const val PLAYER_TITLE_MIN_OUTLINE_WIDTH_DP = 0f
internal const val PLAYER_TITLE_MAX_OUTLINE_WIDTH_DP = 3f
internal const val PLAYER_TITLE_DEFAULT_OUTLINE_WIDTH_DP = 0.5f
internal const val PLAYER_TITLE_OUTLINE_WIDTH_STEP_DP = 0.5f
internal const val PLAYER_TITLE_MIN_EFFECT_STRENGTH_PERCENT = 0
internal const val PLAYER_TITLE_MAX_EFFECT_STRENGTH_PERCENT = 100
internal const val PLAYER_TITLE_EFFECT_STRENGTH_STEP_PERCENT = 10
internal const val PLAYER_TITLE_DEFAULT_BACKGROUND_STRENGTH_PERCENT = 40
internal const val PLAYER_TITLE_MIN_PANEL_OPACITY_PERCENT = 0
internal const val PLAYER_TITLE_MAX_PANEL_OPACITY_PERCENT = 100
internal const val PLAYER_TITLE_PANEL_OPACITY_STEP_PERCENT = 10
internal const val PLAYER_TITLE_DEFAULT_PANEL_OPACITY_PERCENT = 70
internal const val PLAYER_TITLE_MIN_CONTENT_SPACING_DP = 0
internal const val PLAYER_TITLE_MAX_CONTENT_SPACING_DP = 16
internal const val PLAYER_TITLE_MIN_VERTICAL_OFFSET_DP = 0
internal const val PLAYER_TITLE_MAX_VERTICAL_OFFSET_DP = 2_000
internal const val PLAYER_TITLE_MIN_HORIZONTAL_OFFSET_DP = 0
internal const val PLAYER_TITLE_MAX_HORIZONTAL_OFFSET_DP = 2_000
internal const val PLAYER_TITLE_DEFAULT_HORIZONTAL_OFFSET_DP = 20
internal const val PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT = 0
internal const val PLAYER_TITLE_MIN_PANEL_WIDTH_PERCENT = 20
internal const val PLAYER_TITLE_MAX_PANEL_WIDTH_PERCENT = 80
private const val PLAYER_TITLE_BACKGROUND_RADIUS_DP = 6f
private const val PLAYER_TITLE_MAX_COLOR_CHANNEL = 255
private const val PLAYER_TITLE_DEFAULT_OUTLINE_COLOR = 0xB8000000.toInt()
