package app.mpvnova.player.preferences

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import app.mpvnova.player.inflateSoftwareFallbacksPanel
import app.mpvnova.player.readSoftwareFallbackState
import app.mpvnova.player.softwareFallbackDetailSummary

class SoftwareFallbacksDialogPreference(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {

    override fun onAttached() {
        super.onAttached()
        updateSummary()
    }

    override fun onClick() {
        lateinit var dialog: AlertDialog
        val binding = inflateSoftwareFallbacksPanel(
            context = context,
            onDone = { dialog.dismiss() },
            onStateChanged = { updateSummary() },
        )
        dialog = AlertDialog.Builder(context)
            .setView(binding.root)
            .create()
        dialog.show()
        dialog.styleAsTvPanel()
        binding.fallbackOptions.getChildAt(0)?.requestFocus()
    }

    private fun updateSummary() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        summary = softwareFallbackDetailSummary(context, prefs.readSoftwareFallbackState())
    }
}
