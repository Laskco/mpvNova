package app.mpvnova.player

import app.mpvnova.player.databinding.DialogPlayerDrawerBinding
import app.mpvnova.player.databinding.DialogPlayerPickerBinding

internal class PlayerDialogCache {
    var drawerBinding: DialogPlayerDrawerBinding? = null
    var drawerHandlersBound = false
    var playerPickerBinding: DialogPlayerPickerBinding? = null
    var speedPickerDialog: SpeedPickerDialog? = null
    var subDelayDialog: SubDelayPanelDialog? = null
    var audioDelayDialog: AudioDelayDialog? = null
    var audioPickerDialog: MediaPickerDialog? = null
    var subtitlePickerDialog: MediaPickerDialog? = null
    var decoderPickerDialog: MediaPickerDialog? = null
    var preferredDecoderPickerDialog: MediaPickerDialog? = null
    var subtitleStyleDialog: SubtitleStyleDialog? = null
    var playlistDialog: PlaylistDialog? = null
    val videoAdjustmentDialogs = mutableMapOf<String, VideoAdjustmentDialog>()
    var playerBrightnessDialog: VideoAdjustmentDialog? = null
    var cachedActiveFilterColor: Int? = null

    fun invalidateAll() {
        drawerBinding = null
        drawerHandlersBound = false
        playerPickerBinding = null
        speedPickerDialog = null
        subDelayDialog = null
        audioDelayDialog = null
        audioPickerDialog = null
        subtitlePickerDialog = null
        decoderPickerDialog = null
        preferredDecoderPickerDialog = null
        subtitleStyleDialog = null
        playlistDialog = null
        videoAdjustmentDialogs.clear()
        playerBrightnessDialog = null
        cachedActiveFilterColor = null
    }
}
