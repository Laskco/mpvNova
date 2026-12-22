package app.mpvnova.player

internal fun PlayerUiPreset.labelRes() = when (this) {
    PlayerUiPreset.DEFAULT -> R.string.player_ui_preset_default
    PlayerUiPreset.MINIMAL -> R.string.player_ui_preset_minimal
    PlayerUiPreset.CINEMA -> R.string.player_ui_preset_cinema
    PlayerUiPreset.COMPACT -> R.string.player_ui_preset_compact
    PlayerUiPreset.FLOATING -> R.string.player_ui_preset_floating
    PlayerUiPreset.EDGE_TO_EDGE -> R.string.player_ui_preset_edge_to_edge
    PlayerUiPreset.TRANSPARENT -> R.string.player_ui_preset_transparent
    PlayerUiPreset.FLOATING_PILL -> R.string.player_ui_preset_floating_pill
    PlayerUiPreset.THEATER -> R.string.player_ui_preset_theater
    PlayerUiPreset.STUDIO -> R.string.player_ui_preset_studio
    PlayerUiPreset.COUCH -> R.string.player_ui_preset_couch
    PlayerUiPreset.ANIME -> R.string.player_ui_preset_anime
    PlayerUiPreset.SLIM_GLASS -> R.string.player_ui_preset_slim_glass
    PlayerUiPreset.OLED_STEALTH -> R.string.player_ui_preset_oled_stealth
    PlayerUiPreset.BROADCAST -> R.string.player_ui_preset_broadcast
    PlayerUiPreset.ZEN -> R.string.player_ui_preset_zen
    PlayerUiPreset.SLEEK -> R.string.player_ui_preset_sleek
    PlayerUiPreset.CUSTOM -> R.string.player_ui_preset_custom
}

internal fun PlayerUiPreset.summaryRes() = when (this) {
    PlayerUiPreset.DEFAULT -> R.string.player_ui_preset_default_summary
    PlayerUiPreset.MINIMAL -> R.string.player_ui_preset_minimal_summary
    PlayerUiPreset.CINEMA -> R.string.player_ui_preset_cinema_summary
    PlayerUiPreset.COMPACT -> R.string.player_ui_preset_compact_summary
    PlayerUiPreset.FLOATING -> R.string.player_ui_preset_floating_summary
    PlayerUiPreset.EDGE_TO_EDGE -> R.string.player_ui_preset_edge_to_edge_summary
    PlayerUiPreset.TRANSPARENT -> R.string.player_ui_preset_transparent_summary
    PlayerUiPreset.FLOATING_PILL -> R.string.player_ui_preset_floating_pill_summary
    PlayerUiPreset.THEATER -> R.string.player_ui_preset_theater_summary
    PlayerUiPreset.STUDIO -> R.string.player_ui_preset_studio_summary
    PlayerUiPreset.COUCH -> R.string.player_ui_preset_couch_summary
    PlayerUiPreset.ANIME -> R.string.player_ui_preset_anime_summary
    PlayerUiPreset.SLIM_GLASS -> R.string.player_ui_preset_slim_glass_summary
    PlayerUiPreset.OLED_STEALTH -> R.string.player_ui_preset_oled_stealth_summary
    PlayerUiPreset.BROADCAST -> R.string.player_ui_preset_broadcast_summary
    PlayerUiPreset.ZEN -> R.string.player_ui_preset_zen_summary
    PlayerUiPreset.SLEEK -> R.string.player_ui_preset_sleek_summary
    PlayerUiPreset.CUSTOM -> R.string.player_ui_preset_default_summary
}

internal fun PlayerPanelSurface.labelRes() = when (this) {
    PlayerPanelSurface.GLASS -> R.string.player_ui_surface_glass
    PlayerPanelSurface.FLAT -> R.string.player_ui_surface_flat
    PlayerPanelSurface.TRANSPARENT -> R.string.player_ui_surface_transparent
}

internal fun PlayerPanelDensity.labelRes() = when (this) {
    PlayerPanelDensity.COMPACT -> R.string.player_ui_density_compact
    PlayerPanelDensity.STANDARD -> R.string.player_ui_density_standard
    PlayerPanelDensity.COMFORTABLE -> R.string.player_ui_density_comfortable
}

internal fun PlayerSeekbarSize.labelRes() = when (this) {
    PlayerSeekbarSize.THIN -> R.string.player_ui_seekbar_thin
    PlayerSeekbarSize.STANDARD -> R.string.player_ui_seekbar_standard
    PlayerSeekbarSize.THICK -> R.string.player_ui_seekbar_thick
}

internal fun PlayerSeekbarPosition.labelRes() = when (this) {
    PlayerSeekbarPosition.ABOVE -> R.string.player_ui_seekbar_position_above
    PlayerSeekbarPosition.BELOW -> R.string.player_ui_seekbar_position_below
}

internal fun PlayerSeekbarThumbSize.labelRes() = when (this) {
    PlayerSeekbarThumbSize.SMALL -> R.string.player_ui_thumb_small
    PlayerSeekbarThumbSize.STANDARD -> R.string.player_ui_thumb_standard
    PlayerSeekbarThumbSize.LARGE -> R.string.player_ui_thumb_large
}

internal fun PlayerSeekbarThumbShape.labelRes() = when (this) {
    PlayerSeekbarThumbShape.RING -> R.string.player_ui_thumb_ring
    PlayerSeekbarThumbShape.SOLID -> R.string.player_ui_thumb_solid
    PlayerSeekbarThumbShape.DIAMOND -> R.string.player_ui_thumb_diamond
    PlayerSeekbarThumbShape.PILL -> R.string.player_ui_thumb_pill
}

internal fun MPVActivity.playerSeekbarThumbColorLabel(color: PlayerSeekbarThumbColor): String = when (color) {
    PlayerSeekbarThumbColor.APP_COLOR -> getString(R.string.player_title_style_value_app_color)
    PlayerSeekbarThumbColor.BLACK -> getString(R.string.player_title_style_value_black)
    else -> appearanceColorChoices.firstOrNull { it.value == color.appearanceValue }
        ?.let { choice -> getString(choice.labelRes) }
        ?: getString(R.string.appearance_theme_white)
}

internal fun PlayerTimePosition.labelRes() = when (this) {
    PlayerTimePosition.START -> R.string.player_ui_time_position_start
    PlayerTimePosition.END -> R.string.player_ui_time_position_end
}

internal fun PlayerChapterMarkerShape.labelRes() = when (this) {
    PlayerChapterMarkerShape.TICKS -> R.string.player_bar_marker_ticks
    PlayerChapterMarkerShape.DOTS -> R.string.player_bar_marker_dots
}

internal fun PlayerTimeMode.labelRes() = when (this) {
    PlayerTimeMode.PLAYER_DEFAULT -> R.string.player_bar_player_default
    PlayerTimeMode.ELAPSED_TOTAL -> R.string.player_bar_elapsed_total
    PlayerTimeMode.ELAPSED_REMAINING -> R.string.player_bar_elapsed_remaining
    PlayerTimeMode.REMAINING_ONLY -> R.string.player_bar_remaining_only
}

internal fun PlayerTimePresentation.labelRes() = when (this) {
    PlayerTimePresentation.PILL -> R.string.player_ui_time_presentation_pill
    PlayerTimePresentation.OUTLINE -> R.string.player_ui_time_presentation_outline
    PlayerTimePresentation.PLAIN -> R.string.player_ui_time_presentation_plain
}

internal fun PlayerButtonTreatment.labelRes() = when (this) {
    PlayerButtonTreatment.MINIMAL -> R.string.player_ui_buttons_minimal
    PlayerButtonTreatment.SOFT -> R.string.player_ui_buttons_soft
    PlayerButtonTreatment.BLOCK -> R.string.player_ui_buttons_block
}

internal fun PlayerControlAlignment.labelRes() = when (this) {
    PlayerControlAlignment.START -> R.string.player_ui_alignment_start
    PlayerControlAlignment.CENTER -> R.string.player_ui_alignment_center
    PlayerControlAlignment.END -> R.string.player_ui_alignment_end
}

internal fun PlayerControlSize.labelRes() = when (this) {
    PlayerControlSize.COMPACT -> R.string.player_ui_control_size_compact
    PlayerControlSize.STANDARD -> R.string.player_ui_control_size_standard
    PlayerControlSize.LARGE -> R.string.player_ui_control_size_large
}
