@file:Suppress("MagicNumber")

package app.mpvnova.player

internal fun transparentTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val clearPanel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.TRANSPARENT,
        opacityPercent = 0,
        accentStrengthPercent = 0,
        gradientEnabled = false,
        outlineEnabled = false,
        elevationDp = 0,
        horizontalPaddingDp = 8,
        verticalPaddingDp = 4,
        contentSpacingDp = 3,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 18,
    )
    fun PlayerTitleTextStyle.crisp(size: Float, weight: PlayerTitleWeight) = readable().copy(
        sizeSp = size,
        weight = weight,
        shadow = PlayerTitleShadow.STRONG,
        shadowStrengthPercent = 90,
        outlineWidthDp = 1f,
    )
    return defaults.copy(
        metadataFormat = PlayerTitleMetadataFormat.COMPACT,
        season = defaults.season.crisp(13f, PlayerTitleWeight.SEMIBOLD).copy(color = PlayerTitleColor.CHROME),
        episodeNumber = defaults.episodeNumber.crisp(13f, PlayerTitleWeight.SEMIBOLD)
            .copy(color = PlayerTitleColor.CHROME),
        title = defaults.title.crisp(21f, PlayerTitleWeight.BOLD),
        episodeTitle = defaults.episodeTitle.crisp(13f, PlayerTitleWeight.MEDIUM)
            .copy(color = PlayerTitleColor.IVORY),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.crisp(18f, PlayerTitleWeight.BOLD),
        endsAt = defaults.endsAt.crisp(12f, PlayerTitleWeight.MEDIUM).copy(color = PlayerTitleColor.CHROME),
        titlePanel = clearPanel.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.START,
        ),
        clockPanel = clearPanel.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
        ),
    ).useFont("inter")
}

internal fun unifiedBarTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val sharedPanel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 82,
        accentStrengthPercent = 6,
        gradientEnabled = true,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 28,
        elevationDp = 6,
        horizontalPaddingDp = 24,
        verticalPaddingDp = 10,
        contentSpacingDp = 4,
        alignment = PlayerTitlePanelAlignment.CENTER,
        contentAlignment = PlayerTitlePanelAlignment.CENTER,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 18,
    )
    return defaults.copy(
        combinedPanels = true,
        metadataFormat = PlayerTitleMetadataFormat.COMPACT,
        separator = PlayerTitleSeparator.DOT,
        season = defaults.season.readable().copy(sizeSp = 13f, color = PlayerTitleColor.APP_COLOR),
        episodeNumber = defaults.episodeNumber.readable().copy(sizeSp = 13f, color = PlayerTitleColor.APP_COLOR),
        title = defaults.title.readable().copy(sizeSp = 19f, weight = PlayerTitleWeight.BOLD),
        episodeTitle = defaults.episodeTitle.readable().copy(sizeSp = 13f, color = PlayerTitleColor.CHROME),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(sizeSp = 16f, weight = PlayerTitleWeight.SEMIBOLD),
        endsAt = defaults.endsAt.readable().copy(sizeSp = 12f, color = PlayerTitleColor.CHROME),
        titlePanel = sharedPanel,
        clockPanel = sharedPanel,
    ).useFont("manrope")
}

internal fun episodeCardTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val card = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 80,
        accentStrengthPercent = 12,
        gradientEnabled = true,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 18,
        elevationDp = 6,
        horizontalPaddingDp = 18,
        verticalPaddingDp = 10,
        contentSpacingDp = 4,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 18,
    )
    return defaults.copy(
        metadataFormat = PlayerTitleMetadataFormat.PADDED,
        separator = PlayerTitleSeparator.BAR,
        season = defaults.season.readable().copy(
            sizeSp = 14f,
            weight = PlayerTitleWeight.BOLD,
            color = PlayerTitleColor.APP_COLOR,
            textCase = PlayerTitleTextCase.UPPERCASE,
            letterSpacing = 0.08f,
        ),
        episodeNumber = defaults.episodeNumber.readable().copy(
            sizeSp = 14f,
            weight = PlayerTitleWeight.BOLD,
            color = PlayerTitleColor.APP_COLOR,
            textCase = PlayerTitleTextCase.UPPERCASE,
            letterSpacing = 0.08f,
        ),
        title = defaults.title.readable().copy(sizeSp = 21f, weight = PlayerTitleWeight.EXTRABOLD),
        episodeTitle = defaults.episodeTitle.readable().copy(
            sizeSp = 14f,
            weight = PlayerTitleWeight.REGULAR,
            italic = true,
            color = PlayerTitleColor.IVORY,
        ),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(sizeSp = 17f, weight = PlayerTitleWeight.BOLD),
        endsAt = defaults.endsAt.readable().copy(sizeSp = 12f, color = PlayerTitleColor.CHROME),
        titlePanel = card.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.START,
        ),
        clockPanel = card.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
            horizontalPaddingDp = 16,
        ),
    ).useFont("figtree")
}

internal fun editorialTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val panel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 76,
        accentStrengthPercent = 0,
        gradientEnabled = true,
        outlineEnabled = false,
        cornerRadiusDp = 14,
        elevationDp = 4,
        horizontalPaddingDp = 22,
        verticalPaddingDp = 11,
        contentSpacingDp = 5,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 22,
    )
    return defaults.copy(
        metadataFormat = PlayerTitleMetadataFormat.WORDS,
        season = defaults.season.readable().copy(sizeSp = 13f, color = PlayerTitleColor.OYSTER),
        episodeNumber = defaults.episodeNumber.readable().copy(sizeSp = 13f, color = PlayerTitleColor.OYSTER),
        title = defaults.title.readable().copy(
            sizeSp = 22f,
            weight = PlayerTitleWeight.BOLD,
            color = PlayerTitleColor.IVORY,
        ),
        episodeTitle = defaults.episodeTitle.readable().copy(
            sizeSp = 14f,
            italic = true,
            color = PlayerTitleColor.OYSTER,
        ),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(
            sizeSp = 18f,
            weight = PlayerTitleWeight.BOLD,
            color = PlayerTitleColor.IVORY,
        ),
        endsAt = defaults.endsAt.readable().copy(sizeSp = 12f, color = PlayerTitleColor.OYSTER),
        titlePanel = panel.copy(
            alignment = PlayerTitlePanelAlignment.CENTER,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
        ),
        clockPanel = panel.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
            horizontalPaddingDp = 16,
        ),
    ).useFont("tinos")
}

internal fun cornerBadgesTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val chip = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.FLAT,
        opacityPercent = 84,
        accentStrengthPercent = 0,
        gradientEnabled = false,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 12,
        elevationDp = 2,
        horizontalPaddingDp = 12,
        verticalPaddingDp = 6,
        contentSpacingDp = 2,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 12,
    )
    return defaults.copy(
        metadataFormat = PlayerTitleMetadataFormat.COMPACT,
        season = defaults.season.readable().copy(sizeSp = 12f, color = PlayerTitleColor.CHROME),
        episodeNumber = defaults.episodeNumber.readable().copy(sizeSp = 12f, color = PlayerTitleColor.CHROME),
        title = defaults.title.readable().copy(sizeSp = 16f, weight = PlayerTitleWeight.SEMIBOLD),
        episodeTitle = defaults.episodeTitle.copy(visible = false),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(sizeSp = 15f, weight = PlayerTitleWeight.BOLD),
        endsAt = defaults.endsAt.readable().copy(sizeSp = 11f, color = PlayerTitleColor.CHROME),
        titlePanel = chip.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.START,
        ),
        clockPanel = chip.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
        ),
    ).useFont("karla")
}

internal fun oledStealthTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val stealthPanel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.FLAT,
        opacityPercent = 96,
        accentStrengthPercent = 0,
        gradientEnabled = false,
        outlineEnabled = false,
        elevationDp = 0,
        cornerRadiusDp = 10,
        horizontalPaddingDp = 16,
        verticalPaddingDp = 8,
        contentSpacingDp = 3,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 16,
    )
    fun PlayerTitleTextStyle.muted(size: Float, color: PlayerTitleColor, weight: PlayerTitleWeight) = copy(
        sizeSp = size,
        color = color,
        weight = weight,
        opacityPercent = 92,
        shadow = PlayerTitleShadow.SUBTLE,
        shadowStrengthPercent = 60,
        outlineWidthDp = 0f,
        backgroundEnabled = false,
    )
    return defaults.copy(
        season = defaults.season.muted(12f, PlayerTitleColor.SLATE, PlayerTitleWeight.MEDIUM),
        episodeNumber = defaults.episodeNumber.muted(12f, PlayerTitleColor.SLATE, PlayerTitleWeight.MEDIUM),
        title = defaults.title.muted(19f, PlayerTitleColor.OYSTER, PlayerTitleWeight.SEMIBOLD),
        episodeTitle = defaults.episodeTitle.muted(12f, PlayerTitleColor.SLATE, PlayerTitleWeight.REGULAR),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.muted(17f, PlayerTitleColor.OYSTER, PlayerTitleWeight.SEMIBOLD),
        endsAt = defaults.endsAt.muted(11f, PlayerTitleColor.SLATE, PlayerTitleWeight.REGULAR),
        titlePanel = stealthPanel.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.START,
        ),
        clockPanel = stealthPanel.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
        ),
    ).useFont("source_sans_3")
}

internal fun theaterGlassTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val glass = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 66,
        accentStrengthPercent = 6,
        gradientEnabled = true,
        outlineEnabled = false,
        cornerRadiusDp = 24,
        elevationDp = 4,
        horizontalPaddingDp = 26,
        verticalPaddingDp = 10,
        contentSpacingDp = 4,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 20,
    )
    return defaults.copy(
        season = defaults.season.readable().copy(sizeSp = 12f, color = PlayerTitleColor.CHROME, letterSpacing = 0.06f),
        episodeNumber = defaults.episodeNumber.readable().copy(
            sizeSp = 12f,
            color = PlayerTitleColor.CHROME,
            letterSpacing = 0.06f,
        ),
        title = defaults.title.readable().copy(
            sizeSp = 20f,
            weight = PlayerTitleWeight.MEDIUM,
            letterSpacing = 0.04f,
        ),
        episodeTitle = defaults.episodeTitle.readable().copy(sizeSp = 13f, color = PlayerTitleColor.CHROME),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(
            sizeSp = 15f,
            weight = PlayerTitleWeight.MEDIUM,
            color = PlayerTitleColor.CHROME,
        ),
        endsAt = defaults.endsAt.readable().copy(sizeSp = 12f, color = PlayerTitleColor.SLATE),
        titlePanel = glass.copy(
            alignment = PlayerTitlePanelAlignment.CENTER,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
        ),
        clockPanel = glass.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
            horizontalPaddingDp = 18,
        ),
    ).useFont("mulish")
}

internal fun studioHudTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val hudPanel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.FLAT,
        opacityPercent = 90,
        accentStrengthPercent = 8,
        gradientEnabled = false,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 6,
        elevationDp = 2,
        horizontalPaddingDp = 16,
        verticalPaddingDp = 9,
        contentSpacingDp = 3,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 16,
    )
    return defaults.copy(
        metadataFormat = PlayerTitleMetadataFormat.PADDED,
        separator = PlayerTitleSeparator.SLASH,
        season = defaults.season.readable().copy(
            sizeSp = 12f,
            color = PlayerTitleColor.CYAN,
            textCase = PlayerTitleTextCase.UPPERCASE,
            letterSpacing = 0.08f,
        ),
        episodeNumber = defaults.episodeNumber.readable().copy(
            sizeSp = 12f,
            color = PlayerTitleColor.CYAN,
            textCase = PlayerTitleTextCase.UPPERCASE,
            letterSpacing = 0.08f,
        ),
        title = defaults.title.readable().copy(sizeSp = 19f, weight = PlayerTitleWeight.BOLD),
        episodeTitle = defaults.episodeTitle.readable().copy(sizeSp = 13f, color = PlayerTitleColor.CHROME),
        date = defaults.date.readable().copy(
            sizeSp = 11f,
            color = PlayerTitleColor.CYAN,
            textCase = PlayerTitleTextCase.UPPERCASE,
            letterSpacing = 0.06f,
            visible = true,
        ),
        clock = defaults.clock.readable().copy(sizeSp = 19f, weight = PlayerTitleWeight.EXTRABOLD),
        endsAt = defaults.endsAt.readable().copy(
            sizeSp = 11f,
            color = PlayerTitleColor.CHROME,
            textCase = PlayerTitleTextCase.UPPERCASE,
        ),
        titlePanel = hudPanel.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.START,
        ),
        clockPanel = hudPanel.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
        ),
    ).useFont("ibm_plex_sans")
}

internal fun softPillTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val pill = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 82,
        accentStrengthPercent = 10,
        gradientEnabled = true,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 30,
        elevationDp = 6,
        horizontalPaddingDp = 20,
        verticalPaddingDp = 10,
        contentSpacingDp = 4,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 18,
    )
    return defaults.copy(
        season = defaults.season.readable().copy(sizeSp = 13f, color = PlayerTitleColor.GLACIER),
        episodeNumber = defaults.episodeNumber.readable().copy(sizeSp = 13f, color = PlayerTitleColor.GLACIER),
        title = defaults.title.readable().copy(sizeSp = 19f, weight = PlayerTitleWeight.SEMIBOLD),
        episodeTitle = defaults.episodeTitle.readable().copy(sizeSp = 13f, color = PlayerTitleColor.OYSTER),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(sizeSp = 18f, weight = PlayerTitleWeight.BOLD),
        endsAt = defaults.endsAt.readable().copy(sizeSp = 12f, color = PlayerTitleColor.GLACIER),
        titlePanel = pill.copy(
            alignment = PlayerTitlePanelAlignment.CENTER,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
        ),
        clockPanel = pill.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
        ),
    ).useFont("nunito_sans")
}

internal fun posterTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val panel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 84,
        accentStrengthPercent = 16,
        gradientEnabled = true,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 16,
        elevationDp = 6,
        horizontalPaddingDp = 22,
        verticalPaddingDp = 12,
        contentSpacingDp = 5,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 20,
    )
    val goldBadge = defaults.season.readable().copy(
        sizeSp = 13f,
        weight = PlayerTitleWeight.BOLD,
        color = PlayerTitleColor.GOLD,
        textCase = PlayerTitleTextCase.UPPERCASE,
        letterSpacing = 0.1f,
    )
    return defaults.copy(
        season = goldBadge,
        episodeNumber = goldBadge,
        title = defaults.title.readable().copy(
            sizeSp = 24f,
            weight = PlayerTitleWeight.BLACK,
            textCase = PlayerTitleTextCase.UPPERCASE,
            letterSpacing = 0.04f,
        ),
        episodeTitle = defaults.episodeTitle.readable().copy(
            sizeSp = 14f,
            weight = PlayerTitleWeight.MEDIUM,
            color = PlayerTitleColor.IVORY,
        ),
        date = defaults.date.copy(visible = false),
        clock = defaults.clock.readable().copy(sizeSp = 20f, weight = PlayerTitleWeight.BLACK),
        endsAt = defaults.endsAt.readable().copy(
            sizeSp = 13f,
            weight = PlayerTitleWeight.SEMIBOLD,
            color = PlayerTitleColor.GOLD,
        ),
        titlePanel = panel.copy(
            alignment = PlayerTitlePanelAlignment.CENTER,
            contentAlignment = PlayerTitlePanelAlignment.CENTER,
        ),
        clockPanel = panel.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
            horizontalPaddingDp = 18,
        ),
    ).useFont("archivo")
}

internal fun splitGlassTitleStyle(): PlayerTitleStyle {
    val defaults = PlayerTitleStyle.DEFAULT
    val panel = defaults.titlePanel.copy(
        surface = PlayerPanelSurface.GLASS,
        opacityPercent = 90,
        accentStrengthPercent = 0,
        gradientEnabled = false,
        outlineEnabled = true,
        outlineWidthDp = 1,
        cornerRadiusDp = 18,
        elevationDp = 2,
        horizontalPaddingDp = 18,
        verticalPaddingDp = 10,
        contentSpacingDp = 4,
        widthPercent = PLAYER_TITLE_PANEL_AUTO_WIDTH_PERCENT,
        verticalOffsetDp = 20,
    )
    val metaLine = defaults.season.readable().copy(
        sizeSp = 18f,
        weight = PlayerTitleWeight.SEMIBOLD,
        letterSpacing = 0.06f,
        textCase = PlayerTitleTextCase.UPPERCASE,
    )
    val clockMetaLine = defaults.endsAt.readable().copy(
        sizeSp = 17f,
        weight = PlayerTitleWeight.SEMIBOLD,
    )
    return defaults.copy(
        season = metaLine,
        episodeNumber = metaLine,
        title = defaults.title.readable().copy(
            sizeSp = 20f,
            weight = PlayerTitleWeight.EXTRABOLD,
            textCase = PlayerTitleTextCase.UPPERCASE,
            outlineWidthDp = 1f,
        ),
        episodeTitle = defaults.episodeTitle.readable().copy(
            sizeSp = 16.25f,
            weight = PlayerTitleWeight.MEDIUM,
        ),
        date = clockMetaLine.copy(visible = false),
        clock = defaults.clock.readable().copy(
            sizeSp = 20.75f,
            weight = PlayerTitleWeight.EXTRABOLD,
            outlineWidthDp = 1f,
        ),
        endsAt = clockMetaLine,
        titlePanel = panel.copy(
            alignment = PlayerTitlePanelAlignment.START,
            contentAlignment = PlayerTitlePanelAlignment.START,
        ),
        clockPanel = panel.copy(
            alignment = PlayerTitlePanelAlignment.END,
            contentAlignment = PlayerTitlePanelAlignment.END,
            horizontalPaddingDp = 16,
        ),
    ).useFont("barlow")
}
