package app.mpvnova.player

internal fun MPVActivity.resetSubtitleEditorStyle() {
    val hadGray = subtitleState.resetEditorStyle()
    applyCustomSubtitleStyle()
    if (hadGray) rebuildSelectedSubtitleTracks()
    writeSubtitleStyleSettings()
}
