package app.mpvnova.player

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.updateLayoutParams
import androidx.preference.PreferenceManager

internal fun MPVActivity.applyPlayerUiCustomization(force: Boolean = false) {
    val style = playerUiCustomization.normalized()
    playerUiCustomization = style
    enforceMinimalSeekOverlayForHiddenSeekbar(style)
    val prev = appliedPlayerUiCustomization
    val layoutOwnerChanged = force ||
        appliedTopActionsInPlayerBar != topActionsInPlayerBar ||
        appliedControlsAtBottom != controlsAtBottom
    if (prev == style && !layoutOwnerChanged) {
        applyPlayerControlOrderAndVisibility(style)
        return
    }
    if (prev == null || force) {
        applyAllCustomizationSections(style, force)
    } else {
        applyDiffedCustomizationSections(prev, style, layoutOwnerChanged)
    }
    appliedPlayerUiCustomization = style
    appliedTopActionsInPlayerBar = topActionsInPlayerBar
    appliedControlsAtBottom = controlsAtBottom
}

private fun MPVActivity.applyAllCustomizationSections(
    style: PlayerUiCustomization,
    force: Boolean,
) {
    applyPlayerPanelSurface(style)
    applyPlayerPanelLayout(style)
    applyPlayerControlOrderAndVisibility(style, forceThemeRefresh = force)
    applyPlayerControlLayout(style)
    applyPlayerTimeLayout(style)
    applyPlayerControlDecoration(style.iconTextOutlineEnabled)
}

private fun MPVActivity.applyDiffedCustomizationSections(
    prev: PlayerUiCustomization,
    style: PlayerUiCustomization,
    layoutOwnerChanged: Boolean,
) {
    if (prev.hasPanelSurfaceDiff(style)) applyPlayerPanelSurface(style)
    if (layoutOwnerChanged || prev.hasPanelLayoutDiff(style)) applyPlayerPanelLayout(style)
    applyPlayerControlOrderAndVisibility(style, forceThemeRefresh = false)
    if (layoutOwnerChanged || prev.hasControlLayoutDiff(style)) applyPlayerControlLayout(style)
    if (prev.hasTimeLayoutDiff(style)) applyPlayerTimeLayout(style)
    if (layoutOwnerChanged || prev.iconTextOutlineEnabled != style.iconTextOutlineEnabled) {
        applyPlayerControlDecoration(style.iconTextOutlineEnabled)
    }
}

private fun PlayerUiCustomization.hasPanelSurfaceDiff(other: PlayerUiCustomization): Boolean =
    surface != other.surface ||
        gradientEnabled != other.gradientEnabled ||
        panelOpacityPercent != other.panelOpacityPercent ||
        cornerRadiusDp != other.cornerRadiusDp ||
        panelOutlineEnabled != other.panelOutlineEnabled ||
        panelOutlineWidthDp != other.panelOutlineWidthDp ||
        scrimStrengthPercent != other.scrimStrengthPercent

private fun PlayerUiCustomization.hasPanelLayoutDiff(other: PlayerUiCustomization): Boolean =
    hasPanelGeometryDiff(other) || hasSeekbarGeometryDiff(other) || hasSeekbarAppearanceDiff(other)

private fun PlayerUiCustomization.hasPanelGeometryDiff(other: PlayerUiCustomization): Boolean =
    density != other.density ||
        horizontalPaddingDp != other.horizontalPaddingDp ||
        topPaddingDp != other.topPaddingDp ||
        bottomPaddingDp != other.bottomPaddingDp ||
        panelElevationDp != other.panelElevationDp ||
        widthPercent != other.widthPercent ||
        verticalOffsetDp != other.verticalOffsetDp ||
        rowSpacingDp != other.rowSpacingDp ||
        timeVisible != other.timeVisible ||
        timeTextSizeSp != other.timeTextSizeSp

private fun PlayerUiCustomization.hasSeekbarGeometryDiff(other: PlayerUiCustomization): Boolean =
    seekbarPosition != other.seekbarPosition ||
        seekbarVisible != other.seekbarVisible ||
        seekbarInsetDp != other.seekbarInsetDp ||
        seekbarSize != other.seekbarSize ||
        seekbarThumbSize != other.seekbarThumbSize ||
        seekbarThumbShape != other.seekbarThumbShape ||
        seekbarThumbGlowEnabled != other.seekbarThumbGlowEnabled ||
        seekbarThumbColor != other.seekbarThumbColor ||
        seekbarThumbCustomHex != other.seekbarThumbCustomHex ||
        seekbarThumbOutlineEnabled != other.seekbarThumbOutlineEnabled ||
        seekbarThumbOutlineColor != other.seekbarThumbOutlineColor ||
        seekbarThumbOutlineCustomHex != other.seekbarThumbOutlineCustomHex

private fun PlayerUiCustomization.hasSeekbarAppearanceDiff(other: PlayerUiCustomization): Boolean =
    chapterMarkersVisible != other.chapterMarkersVisible ||
        seekbarPlayedColor != other.seekbarPlayedColor ||
        seekbarPlayedCustomHex != other.seekbarPlayedCustomHex ||
        seekbarBufferedColor != other.seekbarBufferedColor ||
        seekbarBufferedCustomHex != other.seekbarBufferedCustomHex ||
        seekbarUnplayedColor != other.seekbarUnplayedColor ||
        seekbarUnplayedCustomHex != other.seekbarUnplayedCustomHex ||
        chapterMarkerColor != other.chapterMarkerColor ||
        chapterMarkerCustomHex != other.chapterMarkerCustomHex ||
        chapterMarkerShape != other.chapterMarkerShape ||
        chapterMarkerSizePercent != other.chapterMarkerSizePercent ||
        currentChapterEmphasis != other.currentChapterEmphasis

private fun PlayerUiCustomization.hasControlLayoutDiff(other: PlayerUiCustomization): Boolean =
    controlAlignment != other.controlAlignment ||
        controlSize != other.controlSize ||
        controlSpacingDp != other.controlSpacingDp ||
        buttonTreatment != other.buttonTreatment ||
        hasControlFocusAppearanceDiff(other)

private fun PlayerUiCustomization.hasControlFocusAppearanceDiff(other: PlayerUiCustomization): Boolean =
    buttonFocusOutlineWidthDp != other.buttonFocusOutlineWidthDp ||
        buttonFocusHighlightOpacityPercent != other.buttonFocusHighlightOpacityPercent ||
        buttonFocusEnlargementPercent != other.buttonFocusEnlargementPercent ||
        primaryPlayIconSizePercent != other.primaryPlayIconSizePercent ||
        otherIconSizePercent != other.otherIconSizePercent

private fun PlayerUiCustomization.hasTimeLayoutDiff(other: PlayerUiCustomization): Boolean =
    timePosition != other.timePosition ||
        timeControlGapDp != other.timeControlGapDp ||
        timePresentation != other.timePresentation ||
        timeMode != other.timeMode

internal fun MPVActivity.refreshPlayerUiTheme() {
    binding.playbackSeekbar.refreshTheme(this)
    binding.seekOverlayBar.refreshTheme(this)
    binding.playbackSeekbar.setBarAppearance(playerUiCustomization, this, force = true)
    binding.seekOverlayBar.setBarAppearance(playerUiCustomization, this, force = true)
    binding.seekOverlayTime.background = themedPlayerDrawable(R.drawable.bg_player_toast)
    applyPlayerUiCustomization(force = true)
}

private fun MPVActivity.enforceMinimalSeekOverlayForHiddenSeekbar(style: PlayerUiCustomization) {
    if (style.seekbarVisible || (minimalSeekbarWhileSeeking && !hideControlsWhileSeeking)) return
    minimalSeekbarWhileSeeking = true
    hideControlsWhileSeeking = false
    PreferenceManager.getDefaultSharedPreferences(applicationContext)
        .edit()
        .putBoolean(PREF_MINIMAL_SEEKBAR_WHILE_SEEKING, true)
        .putBoolean(PREF_HIDE_CONTROLS_WHILE_SEEKING, false)
        .apply()
}

internal fun MPVActivity.applyPlayerPanelLayout(style: PlayerUiCustomization = playerUiCustomization) {
    val density = resources.displayMetrics.density
    val metrics = style.density.layoutMetrics()
    val thumb = style.seekbarThumbSize.thumbStyle()
    applySeekbarPosition(style.seekbarPosition)
    binding.controls.setPadding(
        (style.horizontalPaddingDp * density).toInt(),
        (style.topPaddingDp * density).toInt(),
        (style.horizontalPaddingDp * density).toInt(),
        (style.bottomPaddingDp * density).toInt(),
    )
    binding.controls.elevation = style.panelElevationDp * density
    applySeekbarGeometry(style, density, metrics, thumb)
    binding.playbackTimeGroup.setVisibilityIfChanged(
        if (style.timeVisible) View.VISIBLE else View.GONE,
    )
    binding.playbackTimeGroup.applyTextSizeRecursively(style.timeTextSizeSp.toFloat())
    updatePlaybackTimeReservedWidths()

    binding.controls.updateLayoutParams<android.widget.RelativeLayout.LayoutParams> {
        val screenWidth = resources.displayMetrics.widthPixels
        width = if (style.widthPercent >= MAX_WIDTH_PERCENT) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            (screenWidth * style.widthPercent / MAX_PERCENT.toFloat()).toInt()
        }
        marginStart = 0
        marginEnd = 0
        val floatingBase = if (controlsAtBottom) 0f else FLOATING_CONTROLS_BOTTOM_MARGIN_DP
        bottomMargin = ((floatingBase + style.verticalOffsetDp) * density).toInt()
        addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL, android.widget.RelativeLayout.TRUE)
    }
    updateSkipButtonPlacement()
    updateUpdatePromptPlacement()
    scheduleSubtitleControlsPositionUpdate()
}

private fun MPVActivity.applySeekbarGeometry(
    style: PlayerUiCustomization,
    density: Float,
    metrics: PlayerPanelLayoutMetrics,
    thumb: PlayerSeekbarThumbStyle,
) {
    binding.controlsContentRow.updateLayoutParams<LinearLayout.LayoutParams> {
        topMargin = if (style.seekbarPosition == PlayerSeekbarPosition.ABOVE) {
            (style.rowSpacingDp * density).toInt()
        } else {
            0
        }
    }
    binding.playbackSeekbar.updateLayoutParams<LinearLayout.LayoutParams> {
        height = (maxOf(metrics.seekbarHeightDp, thumb.viewHeightDp) * density).toInt()
        marginStart = (style.seekbarInsetDp * density).toInt()
        marginEnd = (style.seekbarInsetDp * density).toInt()
        topMargin = if (style.seekbarPosition == PlayerSeekbarPosition.BELOW) {
            (style.rowSpacingDp * density).toInt()
        } else {
            0
        }
    }
    binding.playbackSeekbar.scaleY = 1f
    val track = style.seekbarSize.trackStyle()
    binding.playbackSeekbar.setTrackStyle(track.heightDp, track.drawableRes, this)
    binding.playbackSeekbar.setThumbStyle(
        this,
        PlayerSeekbarThumbSpec(
            shape = style.seekbarThumbShape,
            sizeDp = thumb.sizeDp,
            offsetDp = thumb.offsetDp,
            glowEnabled = style.seekbarThumbGlowEnabled,
            centerColor = style.seekbarThumbColor,
            outlineEnabled = style.seekbarThumbOutlineEnabled,
            outlineColor = style.seekbarThumbOutlineColor,
            centerCustomHex = style.seekbarThumbCustomHex,
            outlineCustomHex = style.seekbarThumbOutlineCustomHex,
        ),
    )
    binding.playbackSeekbar.setChapterMarkersVisible(style.chapterMarkersVisible)
    binding.playbackSeekbar.setBarAppearance(style, this)
    binding.seekOverlayBar.setBarAppearance(style, this)
    binding.playbackSeekbar.setVisibilityIfChanged(
        if (style.seekbarVisible) View.VISIBLE else View.GONE,
    )
}

private fun MPVActivity.applySeekbarPosition(position: PlayerSeekbarPosition) {
    val parent = binding.controls
    val seekbar = binding.playbackSeekbar
    val content = binding.controlsContentRow
    val currentAbove = parent.indexOfChild(seekbar) < parent.indexOfChild(content)
    if (currentAbove == (position == PlayerSeekbarPosition.ABOVE)) return
    parent.removeView(seekbar)
    val contentIndex = parent.indexOfChild(content)
    val targetIndex = if (position == PlayerSeekbarPosition.ABOVE) contentIndex else contentIndex + 1
    parent.addView(seekbar, targetIndex.coerceIn(0, parent.childCount))
}

private data class PlayerBarButtonLayoutParams(
    val iconTargetWidth: Int,
    val textTargetWidth: Int,
    val spacing: Int,
    val targetHeight: Int,
    val targetPadding: Int,
    val revision: Int,
)

private fun MPVActivity.buildPlayerBarButtonLayoutParams(
    style: PlayerUiCustomization,
    revision: Int,
): PlayerBarButtonLayoutParams {
    val metrics = style.controlSize.controlMetrics()
    val density = resources.displayMetrics.density
    return PlayerBarButtonLayoutParams(
        iconTargetWidth = (metrics.iconWidthDp * density).toInt(),
        textTargetWidth = (metrics.textWidthDp * density).toInt(),
        spacing = (style.controlSpacingDp * density).toInt(),
        targetHeight = (metrics.heightDp * density).toInt(),
        targetPadding = (metrics.paddingDp * density).toInt(),
        revision = revision,
    )
}

private fun MPVActivity.applyPlayerControlLayout(style: PlayerUiCustomization) {
    binding.controlsButtonGroup.gravity = Gravity.CENTER_VERTICAL or when (style.controlAlignment) {
        PlayerControlAlignment.START -> Gravity.START
        PlayerControlAlignment.CENTER -> Gravity.CENTER_HORIZONTAL
        PlayerControlAlignment.END -> Gravity.END
    }
    playerBarControlLayoutRevision++
    val layoutParams = buildPlayerBarButtonLayoutParams(style, playerBarControlLayoutRevision)
    for (index in 0 until binding.controlsButtonGroup.childCount) {
        val child = binding.controlsButtonGroup.getChildAt(index)
        if (child.visibility == View.GONE) continue
        applySinglePlayerControlLayout(child, style, layoutParams)
    }
}

private fun MPVActivity.applySinglePlayerControlLayout(
    child: View,
    style: PlayerUiCustomization,
    layout: PlayerBarButtonLayoutParams,
) {
    val isIcon = child is ShadowImageButton
    val targetWidth = if (isIcon) layout.iconTargetWidth else layout.textTargetWidth
    if (child.minimumWidth != targetWidth) child.minimumWidth = targetWidth
    if (child.minimumHeight != layout.targetHeight) child.minimumHeight = layout.targetHeight
    if (child.paddingLeft != layout.targetPadding ||
        child.paddingTop != layout.targetPadding ||
        child.paddingRight != layout.targetPadding ||
        child.paddingBottom != layout.targetPadding
    ) {
        child.setPadding(layout.targetPadding, layout.targetPadding, layout.targetPadding, layout.targetPadding)
    }
    child.background = playerBarButtonBackground(
        child, style, themedPlayerDrawable(style.buttonTreatment.backgroundRes(isIcon)),
    )
    child.applyHorizontalControlMargins(layout.spacing)
    child.setTag(R.id.player_bar_button_layout_style, layout.revision)
}

private fun View.applyHorizontalControlMargins(spacing: Int) {
    val params = layoutParams as? ViewGroup.MarginLayoutParams ?: return
    if (params.marginStart != spacing || params.marginEnd != spacing) {
        params.marginStart = spacing
        params.marginEnd = spacing
        layoutParams = params
    }
}

private fun MPVActivity.applyPlayerTimeLayout(style: PlayerUiCustomization) {
    val row = binding.controlsContentRow
    val controls = binding.controlsButtonGroup
    val time = binding.playbackTimeGroup
    val expected = if (style.timePosition == PlayerTimePosition.START) {
        listOf(time, controls)
    } else {
        listOf(controls, time)
    }
    val current = (0 until row.childCount).map(row::getChildAt)
    if (current != expected) {
        row.removeAllViews()
        expected.forEach(row::addView)
    }

    val gap = (style.timeControlGapDp * resources.displayMetrics.density).toInt()
    controls.updateLayoutParams<LinearLayout.LayoutParams> {
        marginStart = if (style.timePosition == PlayerTimePosition.START) gap else 0
        marginEnd = if (style.timePosition == PlayerTimePosition.END) gap else 0
    }
    applyTimePresentation(style.timePresentation)
    renderPlayerBarTime(psc.positionSec, psc.durationSec)
}

private fun MPVActivity.applyTimePresentation(presentation: PlayerTimePresentation) {
    val horizontalPadding: Int
    val verticalPadding: Int
    when (presentation) {
        PlayerTimePresentation.PILL -> {
            binding.playbackTimeGroup.background = themedPlayerDrawable(R.drawable.bg_pill_purple)
            horizontalPadding = TIME_PILL_HORIZONTAL_PADDING_DP
            verticalPadding = TIME_PILL_VERTICAL_PADDING_DP
        }
        PlayerTimePresentation.OUTLINE -> {
            binding.playbackTimeGroup.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = resources.displayMetrics.density * TIME_OUTLINE_RADIUS_DP
                setStroke(
                    resources.displayMetrics.density.toInt().coerceAtLeast(1),
                    themedColor(R.attr.mpvStrokeStrong, R.color.tv_stroke_strong),
                )
            }
            horizontalPadding = TIME_OUTLINE_HORIZONTAL_PADDING_DP
            verticalPadding = TIME_OUTLINE_VERTICAL_PADDING_DP
        }
        PlayerTimePresentation.PLAIN -> {
            binding.playbackTimeGroup.background = null
            horizontalPadding = TIME_PLAIN_HORIZONTAL_PADDING_DP
            verticalPadding = TIME_PLAIN_VERTICAL_PADDING_DP
        }
    }
    val density = resources.displayMetrics.density
    binding.playbackTimeGroup.setPadding(
        (horizontalPadding * density).toInt(),
        (verticalPadding * density).toInt(),
        (horizontalPadding * density).toInt(),
        (verticalPadding * density).toInt(),
    )
}

private fun View.applyTextSizeRecursively(sizeSp: Float) {
    when (this) {
        is TextView -> setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        is ViewGroup -> for (index in 0 until childCount) {
            getChildAt(index).applyTextSizeRecursively(sizeSp)
        }
    }
}

internal fun MPVActivity.applyPlayerControlOrderAndVisibility(
    style: PlayerUiCustomization = playerUiCustomization,
    forceThemeRefresh: Boolean = false,
) {
    val topActionsMoved = updateTopActionPlacement(forceThemeRefresh)
    val group = binding.controlsButtonGroup
    reorderPlayerBarGroupIfNeeded(group, style.controlOrder)

    val layoutRevision = playerBarControlLayoutRevision
    val needsFullRelayout = topActionsMoved && topActionsInPlayerBar && layoutRevision > 0
    var lazyLayoutParams: PlayerBarButtonLayoutParams? = null
    PlayerBarControl.entries.forEach { control ->
        val view = playerBarControlView(control)
        val visible = shouldShowPlayerBarControl(control, style)
        view.setVisibilityIfChanged(if (visible) View.VISIBLE else View.GONE)
        if (!needsFullRelayout && needsLazyPlayerControlLayout(view, group, visible, layoutRevision)) {
            val layoutParams = lazyLayoutParams
                ?: buildPlayerBarButtonLayoutParams(style, layoutRevision).also { lazyLayoutParams = it }
            applySinglePlayerControlLayout(view, style, layoutParams)
        }
    }
    if (needsFullRelayout) {
        applyPlayerControlLayout(style)
        applyPlayerControlDecoration(style.iconTextOutlineEnabled)
    }
    val controls = dpadButtons()
    if (btnSelected >= controls.size) {
        btnSelected = controls.lastIndex
        updateSelectedDpadButton(controls)
    }
}

private fun MPVActivity.shouldShowPlayerBarControl(
    control: PlayerBarControl,
    style: PlayerUiCustomization,
): Boolean {
    if (!isControlAvailableForCurrentMedia(control)) return false
    val obeysPlayerbarVisibility = topActionsInPlayerBar ||
        (control != PlayerBarControl.SETTINGS && control != PlayerBarControl.PICTURE_IN_PICTURE)
    return !obeysPlayerbarVisibility || style.isControlVisible(control)
}

private fun needsLazyPlayerControlLayout(
    view: View,
    group: ViewGroup,
    visible: Boolean,
    layoutRevision: Int,
): Boolean = visible &&
    layoutRevision > 0 &&
    view.parent === group &&
    view.getTag(R.id.player_bar_button_layout_style) != layoutRevision

private fun MPVActivity.reorderPlayerBarGroupIfNeeded(
    group: ViewGroup,
    controlOrder: List<PlayerBarControl>,
) {
    if (isPlayerBarGroupOrdered(group, controlOrder)) return

    val childCount = group.childCount
    val currentChildren = ArrayList<View>(childCount)
    for (i in 0 until childCount) currentChildren.add(group.getChildAt(i))
    val orderedChildren = ArrayList<View>(childCount)
    for (control in controlOrder) {
        val view = playerBarControlView(control)
        if (view.parent === group) orderedChildren.add(view)
    }
    for (child in currentChildren) {
        if (child !in orderedChildren) orderedChildren.add(child)
    }
    group.removeAllViews()
    orderedChildren.forEach(group::addView)
}

private fun MPVActivity.isPlayerBarGroupOrdered(
    group: ViewGroup,
    controlOrder: List<PlayerBarControl>,
): Boolean {
    val childCount = group.childCount
    var expectedIndex = 0
    for (control in controlOrder) {
        val view = playerBarControlView(control)
        if (view.parent === group) {
            if (expectedIndex >= childCount || group.getChildAt(expectedIndex) !== view) {
                return false
            }
            expectedIndex++
        }
    }
    return true
}

private fun MPVActivity.playerBarControlView(control: PlayerBarControl): View = when (control) {
    PlayerBarControl.PLAY -> binding.playBtn
    PlayerBarControl.CHAPTERS -> binding.nextChapterBtn
    PlayerBarControl.SUBTITLES -> binding.cycleSubsBtn
    PlayerBarControl.AUDIO -> binding.cycleAudioBtn
    PlayerBarControl.SETTINGS -> binding.topMenuBtn
    PlayerBarControl.PREVIOUS -> binding.prevBtn
    PlayerBarControl.NEXT -> binding.nextBtn
    PlayerBarControl.SPEED -> binding.cycleSpeedBtn
    PlayerBarControl.DECODER -> binding.cycleDecoderBtn
    PlayerBarControl.FILTERS -> binding.videoFiltersBtn
    PlayerBarControl.VERTICAL_SCALE -> binding.verticalScaleBtn
    PlayerBarControl.SUBTITLE_ADJUST -> binding.subAdjustBtn
    PlayerBarControl.SHADERS -> binding.shadersBtn
    PlayerBarControl.ASPECT_RATIO -> binding.aspectRatioBtn
    PlayerBarControl.SUBTITLE_DELAY -> binding.subDelayBtn
    PlayerBarControl.AUDIO_DELAY -> binding.audioDelayBtn
    PlayerBarControl.SCREENSHOT -> binding.screenshotBtn
    PlayerBarControl.PLAYLIST -> binding.playlistBtn
    PlayerBarControl.DEBANDING -> binding.debandingBtn
    PlayerBarControl.SUBTITLE_STYLE -> binding.subStyleBtn
    PlayerBarControl.SEARCH_SUBTITLES -> binding.searchSubtitlesBtn
    PlayerBarControl.SCREENSAVER -> binding.screensaverBtn
    PlayerBarControl.REFRESH_RATE -> binding.refreshRateBtn
    PlayerBarControl.HDR_TONE_MAPPING -> binding.hdrToneMappingBtn
    PlayerBarControl.SLEEP_TIMER -> binding.sleepTimerBtn
    PlayerBarControl.VIDEO_ZOOM -> binding.videoZoomBtn
    PlayerBarControl.AB_LOOP -> binding.abLoopBtn
    PlayerBarControl.FRAME_STEP_BACK -> binding.frameStepBackBtn
    PlayerBarControl.FRAME_STEP_FORWARD -> binding.frameStepForwardBtn
    PlayerBarControl.STATS -> binding.statsToggleBtn
    PlayerBarControl.VOICE_BOOST -> binding.voiceBoostBtn
    PlayerBarControl.VOLUME_BOOST -> binding.volumeBoostBtn
    PlayerBarControl.NIGHT_MODE -> binding.nightModeBtn
    PlayerBarControl.PICTURE_IN_PICTURE -> binding.topPiPBtn
}

private fun MPVActivity.updateTopActionPlacement(forceThemeRefresh: Boolean): Boolean {
    val target = if (topActionsInPlayerBar) binding.controlsButtonGroup else binding.topControls
    val firstAction = if (topActionsInPlayerBar) binding.topMenuBtn else binding.topPiPBtn
    val secondAction = if (topActionsInPlayerBar) binding.topPiPBtn else binding.topMenuBtn
    val movedFirst = placeTopAction(firstAction, target, forceThemeRefresh)
    val movedSecond = placeTopAction(secondAction, target, forceThemeRefresh)
    binding.topControls.setVisibilityIfChanged(
        if (!topActionsInPlayerBar && binding.controls.visibility == View.VISIBLE) View.VISIBLE else View.GONE,
    )
    return movedFirst || movedSecond
}

private fun MPVActivity.placeTopAction(action: View, target: ViewGroup, forceThemeRefresh: Boolean): Boolean {
    val moved = action.parent !== target
    if (moved) {
        action.detachFromParent()
        action.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        if (topActionsInPlayerBar) {
            if (action.isSelected) action.isSelected = false
        } else {
            if (action.isActivated) action.isActivated = false
        }
        target.addView(action)
    }
    if (!topActionsInPlayerBar && (moved || forceThemeRefresh || action.background == null)) {
        val density = resources.displayMetrics.density
        val padding = (TOP_ACTION_PADDING_DP * density).toInt()
        val sizePx = (TOP_ACTION_SIZE_DP * density).toInt()
        action.minimumWidth = sizePx
        action.minimumHeight = sizePx
        action.setPadding(padding, padding, padding, padding)
        action.background = themedPlayerDrawable(R.drawable.bg_tv_player_icon_button)
        (action as? android.widget.ImageView)?.apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            imageMatrix = null
        }
    }
    return moved
}

private fun MPVActivity.isControlAvailableForCurrentMedia(control: PlayerBarControl): Boolean {
    if (useAudioUI) {
        return when (control) {
            PlayerBarControl.PLAY,
            PlayerBarControl.CHAPTERS,
            PlayerBarControl.AUDIO,
            PlayerBarControl.SETTINGS,
            PlayerBarControl.PREVIOUS,
            PlayerBarControl.NEXT,
            PlayerBarControl.PLAYLIST,
            PlayerBarControl.SPEED,
            -> true
            else -> false
        } && dynamicPlayerControlAvailability(control)
    }
    return dynamicPlayerControlAvailability(control)
}

private fun MPVActivity.dynamicPlayerControlAvailability(control: PlayerBarControl): Boolean = when (control) {
    PlayerBarControl.CHAPTERS -> playbackSession.cachedChapters.isNotEmpty()
    PlayerBarControl.PICTURE_IN_PICTURE -> isPictureInPictureActionAvailable()
    PlayerBarControl.SEARCH_SUBTITLES -> SubtitleProviderSettings.isAnyProviderAvailable(this)
    else -> true
}

private fun MPVActivity.applyPlayerPanelSurface(style: PlayerUiCustomization) {
    val start = themedColor(R.attr.mpvOverlayStart, R.color.tv_surface)
    val center = themedColor(R.attr.mpvOverlayCenter, R.color.tv_surface)
    val end = themedColor(R.attr.mpvOverlayEnd, R.color.tv_surface)
    val flat = themedColor(R.attr.mpvSurfaceStrongEnd, R.color.tv_surface)
    val colors = when (style.surface) {
        PlayerPanelSurface.GLASS -> if (style.gradientEnabled) {
            intArrayOf(start, center, end)
        } else {
            intArrayOf(center, center)
        }.map { color -> color.withOpacity(style.panelOpacityPercent) }.toIntArray()
        PlayerPanelSurface.FLAT -> intArrayOf(flat, flat)
            .map { color -> color.withOpacity(style.panelOpacityPercent) }.toIntArray()
        PlayerPanelSurface.TRANSPARENT -> intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT)
    }
    val stroke = themedColor(R.attr.mpvStrokeStrong, R.color.tv_stroke_strong)
    binding.controls.background = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        colors,
    ).apply {
        cornerRadius = resources.displayMetrics.density * style.cornerRadiusDp
        if (style.panelOutlineEnabled) {
            setStroke(
                (resources.displayMetrics.density * style.panelOutlineWidthDp).toInt().coerceAtLeast(1),
                stroke,
            )
        }
    }
    binding.controlsScrim.background = if (style.scrimStrengthPercent > 0) {
        GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                Color.BLACK.scaleAlpha(style.scrimStrengthPercent),
                Color.TRANSPARENT,
            ),
        )
    } else {
        null
    }
    binding.controlsScrim.setVisibilityIfChanged(
        if (style.scrimStrengthPercent > 0 && binding.controls.visibility == View.VISIBLE) {
            View.VISIBLE
        } else {
            View.GONE
        },
    )
}

internal fun MPVActivity.playerControlsScrimEnabled(): Boolean =
    playerUiCustomization.scrimStrengthPercent > 0

private fun MPVActivity.applyPlayerControlDecoration(enabled: Boolean) {
    binding.controls.applyControlDecorationRecursively(enabled)
}

private fun View.applyControlDecorationRecursively(enabled: Boolean) {
    when (this) {
        is ShadowImageButton -> outlineAndShadowEnabled = enabled
        is TextView -> {
            if (enabled) {
                val density = resources.displayMetrics.density
                setShadowLayer(2f * density, 0f, density, 0xCC000000.toInt())
            } else {
                setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }
        }
        is ViewGroup -> for (index in 0 until childCount) {
            getChildAt(index).applyControlDecorationRecursively(enabled)
        }
    }
}

private fun Int.scaleAlpha(percent: Int): Int {
    val scaled = Color.alpha(this) * percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / MAX_PERCENT
    return Color.argb(scaled, Color.red(this), Color.green(this), Color.blue(this))
}

private fun Int.withOpacity(percent: Int): Int = Color.argb(
    MAX_COLOR_CHANNEL * percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / MAX_PERCENT,
    Color.red(this),
    Color.green(this),
    Color.blue(this),
)

private fun MPVActivity.themedPlayerDrawable(@DrawableRes drawableRes: Int) =
    ResourcesCompat.getDrawable(resources, drawableRes, theme)

private fun PlayerPanelDensity.layoutMetrics(): PlayerPanelLayoutMetrics = when (this) {
    PlayerPanelDensity.COMPACT -> COMPACT_LAYOUT_METRICS
    PlayerPanelDensity.STANDARD -> STANDARD_LAYOUT_METRICS
    PlayerPanelDensity.COMFORTABLE -> COMFORTABLE_LAYOUT_METRICS
}

private data class PlayerPanelLayoutMetrics(
    val seekbarHeightDp: Int,
)

private data class PlayerSeekbarThumbStyle(
    val sizeDp: Int,
    val offsetDp: Float,
    val viewHeightDp: Int,
)

private fun PlayerSeekbarThumbSize.thumbStyle() = when (this) {
    PlayerSeekbarThumbSize.SMALL -> PlayerSeekbarThumbStyle(
        SMALL_THUMB_SIZE_DP,
        SMALL_THUMB_OFFSET_DP,
        SMALL_THUMB_VIEW_HEIGHT_DP,
    )
    PlayerSeekbarThumbSize.STANDARD -> PlayerSeekbarThumbStyle(
        STANDARD_THUMB_SIZE_DP,
        STANDARD_THUMB_OFFSET_DP,
        STANDARD_THUMB_VIEW_HEIGHT_DP,
    )
    PlayerSeekbarThumbSize.LARGE -> PlayerSeekbarThumbStyle(
        LARGE_THUMB_SIZE_DP,
        LARGE_THUMB_OFFSET_DP,
        LARGE_THUMB_VIEW_HEIGHT_DP,
    )
}

private data class PlayerSeekbarTrackStyle(
    val drawableRes: Int,
    val heightDp: Float,
)

private fun PlayerSeekbarSize.trackStyle() = when (this) {
    PlayerSeekbarSize.THIN -> PlayerSeekbarTrackStyle(
        R.drawable.seekbar_progress_tv_thin,
        SEEKBAR_TRACK_THIN_DP,
    )
    PlayerSeekbarSize.STANDARD -> PlayerSeekbarTrackStyle(
        R.drawable.seekbar_progress_tv,
        SEEKBAR_TRACK_STANDARD_DP,
    )
    PlayerSeekbarSize.THICK -> PlayerSeekbarTrackStyle(
        R.drawable.seekbar_progress_tv_thick,
        SEEKBAR_TRACK_THICK_DP,
    )
}

private fun PlayerButtonTreatment.backgroundRes(isIcon: Boolean): Int = when (this) {
    PlayerButtonTreatment.MINIMAL -> if (isIcon) {
        R.drawable.bg_tv_player_icon_button
    } else {
        R.drawable.bg_tv_player_button
    }
    PlayerButtonTreatment.SOFT -> if (isIcon) {
        R.drawable.bg_player_control_soft_icon
    } else {
        R.drawable.bg_player_control_soft_text
    }
    PlayerButtonTreatment.BLOCK -> R.drawable.bg_player_control_block
}

private fun PlayerControlSize.controlMetrics(): PlayerControlMetrics = when (this) {
    PlayerControlSize.COMPACT -> COMPACT_CONTROL_METRICS
    PlayerControlSize.STANDARD -> STANDARD_CONTROL_METRICS
    PlayerControlSize.LARGE -> LARGE_CONTROL_METRICS
}

private data class PlayerControlMetrics(
    val iconWidthDp: Int,
    val textWidthDp: Int,
    val heightDp: Int,
    val paddingDp: Int,
)

private const val SEEKBAR_TRACK_THIN_DP = 4f
private const val SEEKBAR_TRACK_STANDARD_DP = 8f
private const val SEEKBAR_TRACK_THICK_DP = 14f
private const val MAX_COLOR_CHANNEL = 255
private const val TIME_PILL_HORIZONTAL_PADDING_DP = 12
private const val TIME_PILL_VERTICAL_PADDING_DP = 8
private const val TIME_OUTLINE_HORIZONTAL_PADDING_DP = 10
private const val TIME_OUTLINE_VERTICAL_PADDING_DP = 6
private const val TIME_PLAIN_HORIZONTAL_PADDING_DP = 4
private const val TIME_PLAIN_VERTICAL_PADDING_DP = 2
private const val PREF_MINIMAL_SEEKBAR_WHILE_SEEKING = "minimal_seekbar_while_seeking"
private const val PREF_HIDE_CONTROLS_WHILE_SEEKING = "hide_controls_while_seeking"
private const val TIME_OUTLINE_RADIUS_DP = 999
private const val TOP_ACTION_SIZE_DP = 48
private const val TOP_ACTION_PADDING_DP = 8
private const val SMALL_THUMB_OFFSET_DP = 12f
private const val STANDARD_THUMB_OFFSET_DP = 16f
private const val LARGE_THUMB_OFFSET_DP = 20f
private const val SMALL_THUMB_SIZE_DP = 24
private const val STANDARD_THUMB_SIZE_DP = 32
private const val LARGE_THUMB_SIZE_DP = 40
private const val SMALL_THUMB_VIEW_HEIGHT_DP = 30
private const val STANDARD_THUMB_VIEW_HEIGHT_DP = 38
private const val LARGE_THUMB_VIEW_HEIGHT_DP = 48
private val COMPACT_LAYOUT_METRICS = PlayerPanelLayoutMetrics(30)
private val STANDARD_LAYOUT_METRICS = PlayerPanelLayoutMetrics(36)
private val COMFORTABLE_LAYOUT_METRICS = PlayerPanelLayoutMetrics(44)
private val COMPACT_CONTROL_METRICS = PlayerControlMetrics(40, 48, 40, 6)
private val STANDARD_CONTROL_METRICS = PlayerControlMetrics(48, 56, 48, 8)
private val LARGE_CONTROL_METRICS = PlayerControlMetrics(58, 68, 56, 10)
