package app.mpvnova.player

import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.DialogSettingsChoiceBinding
import app.mpvnova.player.preferences.styleAsTvPanel

private const val PASSTHROUGH_CODEC_LIST_MAX_HEIGHT_DP = 320f

internal fun MPVActivity.audioPassthroughModeDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    return when (audioPassthroughMode(prefs)) {
        AUDIO_PASSTHROUGH_AUTO -> getString(R.string.audio_passthrough_mode_auto_short)
        AUDIO_PASSTHROUGH_MANUAL -> getString(R.string.audio_passthrough_mode_manual_short)
        else -> getString(R.string.status_off)
    }
}

internal fun MPVActivity.audioPassthroughCodecsDrawerValue(): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val selected = audioPassthroughSelectedCodecs(prefs)
    return if (selected.isEmpty()) {
        getString(R.string.pref_audio_passthrough_codecs_none)
    } else {
        getString(
            R.string.audio_passthrough_codecs_count,
            selected.size,
            AUDIO_PASSTHROUGH_ALL_CODECS.size,
        )
    }
}

internal fun MPVActivity.pickAudioPassthroughMode() {
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val current = audioPassthroughMode(prefs)
    val entries = resources.getStringArray(R.array.audio_passthrough_mode_entries)
    val choices = listOf(
        PlayerPanelChoice(
            value = AUDIO_PASSTHROUGH_OFF,
            title = entries.getOrElse(0) { getString(R.string.status_off) },
            detail = getString(R.string.audio_passthrough_mode_off_detail),
        ),
        PlayerPanelChoice(
            value = AUDIO_PASSTHROUGH_AUTO,
            title = entries.getOrElse(1) { getString(R.string.audio_passthrough_mode_auto_short) },
            detail = getString(R.string.audio_passthrough_mode_auto_detail),
        ),
        PlayerPanelChoice(
            value = AUDIO_PASSTHROUGH_MANUAL,
            title = entries.getOrElse(2) { getString(R.string.audio_passthrough_mode_manual_short) },
            detail = getString(R.string.audio_passthrough_mode_manual_detail),
        ),
    )
    openPlayerChoicePanel(
        eyebrowRes = R.string.drawer_section_audio,
        titleRes = R.string.pref_audio_passthrough_mode_title,
        summaryRes = R.string.audio_passthrough_drawer_summary,
        choices = choices,
        selectedValue = current,
        dismissOnSelection = true,
    ) { value ->
        prefs.edit().putString(PREF_AUDIO_PASSTHROUGH_MODE, value).apply()
        reconcileAudioPassthroughRouteOrPreference(fromUserChange = true)
        showToast(
            getString(R.string.audio_passthrough_title),
            audioPassthroughModeDrawerValue(),
        )
    }
}

internal fun MPVActivity.pickAudioPassthroughCodecs() {
    val restore = keepPlaybackForDialog()
    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
    val entries = resources.getStringArray(R.array.audio_passthrough_codec_entries)
    val values = resources.getStringArray(R.array.audio_passthrough_codec_values)
    val selected = LinkedHashSet(audioPassthroughSelectedCodecs(prefs))

    val binding = DialogSettingsChoiceBinding.inflate(layoutInflater)
    binding.choiceEyebrow.setText(R.string.drawer_section_audio)
    binding.choiceEyebrow.isVisible = true
    binding.choiceTitle.setText(R.string.pref_audio_passthrough_codecs_title)
    binding.choiceMessage.setText(R.string.pref_audio_passthrough_codecs_summary)
    binding.choiceMessage.isVisible = true
    binding.choiceListCard.isVisible = entries.isNotEmpty()
    binding.choiceScroll.maxHeightPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        PASSTHROUGH_CODEC_LIST_MAX_HEIGHT_DP,
        resources.displayMetrics,
    ).toInt()

    val dialog = AlertDialog.Builder(this).setView(binding.root).create()
    var firstRow: View? = null
    for (index in entries.indices) {
        val codec = values.getOrNull(index) ?: continue
        val row = layoutInflater.inflate(R.layout.dialog_setting_option_item, binding.choiceRows, false)
        row.findViewById<TextView>(R.id.optionTitleText).text = entries[index]
        row.findViewById<TextView>(R.id.optionDetailText).isVisible = false
        val checkView = row.findViewById<ImageView>(R.id.optionCheck)
        fun updateCheck() {
            val isChecked = codec in selected
            checkView.visibility = if (isChecked) View.VISIBLE else View.INVISIBLE
            row.isSelected = isChecked
        }
        updateCheck()
        row.setOnClickListener {
            if (!selected.remove(codec)) {
                selected.add(codec)
            }
            updateCheck()
        }
        if (firstRow == null) firstRow = row
        binding.choiceRows.addView(row)
    }
    binding.choiceCancelBtn.setOnClickListener { dialog.dismiss() }
    binding.choiceConfirmBtn.isVisible = true
    binding.choiceConfirmBtn.setOnClickListener {
        prefs.edit().putStringSet(PREF_AUDIO_PASSTHROUGH_CODECS, LinkedHashSet(selected)).apply()
        reconcileAudioPassthroughRouteOrPreference(fromUserChange = true)
        showToast(
            getString(R.string.pref_audio_passthrough_codecs_title),
            audioPassthroughCodecsDrawerValue(),
        )
        dialog.dismiss()
    }
    dialog.setOnDismissListener {
        restore()
        reopenDrawerIfPending()
    }
    showPlayerDialog(dialog)
    dialog.styleAsTvPanel(applyDepth = true, registerAsStackedChild = false)
    firstRow?.post { firstRow.requestFocus() }
}
