package app.mpvnova.player

import android.os.Build
import java.util.Locale

internal fun MPVActivity.decoderRawItems(currentMode: String): MutableList<Pair<CharSequence, String>> {
    val items = mutableListOf(
        decoderItem(MPVView.DECODER_MODE_AUTO_SAFE, currentMode),
    )
    if (supportsGpuNextDirect()) {
        items.add(decoderItem(MPVView.DECODER_MODE_GNEXT_DIRECT, currentMode))
    }
    items.add(decoderItem(MPVView.DECODER_MODE_GNEXT, currentMode))
    items.add(decoderItem(MPVView.DECODER_MODE_SHIELD_H10P, currentMode))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        items.add(decoderItem(MPVView.DECODER_MODE_HW_PLUS, currentMode))
    }
    items.add(decoderItem(MPVView.DECODER_MODE_HW, currentMode))
    items.add(decoderItem(MPVView.DECODER_MODE_SW, currentMode))
    items.add(decoderItem(MPVView.DECODER_MODE_MPV_CONF, currentMode))
    return items
}

private fun MPVActivity.decoderItem(mode: String, currentMode: String): Pair<CharSequence, String> {
    val label = decoderMenuLabel(mode, mode == currentMode)
    return label to mode
}

internal fun List<Pair<CharSequence, String>>.toDecoderPickerItems(
    currentMode: String
): List<MediaPickerDialog.Item> {
    return map {
        MediaPickerDialog.Item(
            label = it.first,
            tag = it.second,
            selected = it.second == currentMode,
            enabled = it.second != MPVView.DECODER_MODE_GNEXT_DIRECT || canSelectGpuNextDirect(),
        )
    }
}

internal fun normalizedHwdecOption(): String {
    return (
        mpvGetPropertyString("hwdec")
            ?: mpvGetPropertyString("options/hwdec")
            ?: ""
        ).trim().lowercase(Locale.US)
}
