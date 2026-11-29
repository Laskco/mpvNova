package app.mpvnova.player.preferences

import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.FilePickerActivity
import app.mpvnova.player.PREF_VIDEO_FILTER_PRESET
import app.mpvnova.player.R
import app.mpvnova.player.ShaderManagerDialog
import app.mpvnova.player.UserShaderManager
import app.mpvnova.player.VideoFilterPreset
import app.mpvnova.player.shaderImportUrisFromResult
import app.mpvnova.player.writeVideoFilterPreset
import java.io.File

internal class VideoPreferenceHelper(
    private val fragment: PreferenceFragmentCompat,
) {
    private var shaderImportCallback: ((List<Uri>) -> Unit)? = null
    private val shaderFilesPicker =
        fragment.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            shaderImportCallback?.invoke(
                shaderImportUrisFromResult(result.resultCode, result.data),
            )
            shaderImportCallback = null
        }
    private val shaderDocumentPicker =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            shaderImportCallback?.invoke(uri?.let(::listOf).orEmpty())
            shaderImportCallback = null
        }
    private val shaderFolderPicker =
        fragment.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val folder = shaderImportUrisFromResult(result.resultCode, result.data)
                .singleOrNull()
                ?.path
                ?.let(::File)
            val uris = folder?.let { selected ->
                UserShaderManager.rememberFolder(fragment.requireContext(), Uri.fromFile(selected))
                UserShaderManager.shaderUrisInDirectory(selected)
            }.orEmpty()
            shaderImportCallback?.invoke(uris)
            shaderImportCallback = null
        }

    fun bindPreferences() {
        bindVideoFilterPresetPreference()
        bindShaderManagerPreference()
    }

    private fun bindVideoFilterPresetPreference() {
        val preference = fragment.findPreference<Preference>(PREF_VIDEO_FILTER_PRESET) ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext())
        fun selectedPreset(): VideoFilterPreset? = VideoFilterPreset.fromPref(
            prefs.getString(PREF_VIDEO_FILTER_PRESET, VideoFilterPreset.NONE.prefValue),
        )
        fun updateSummary() {
            val preset = selectedPreset()
            preference.summary = if (preset != null) {
                fragment.getString(preset.titleRes)
            } else {
                fragment.getString(R.string.video_filter_preset_custom)
            }
        }
        updateSummary()
        preference.setOnPreferenceClickListener {
            val selected = selectedPreset()
            fragment.showSettingsChoiceDialog(
                fragment.getString(R.string.video_filter_presets_title),
                VideoFilterPreset.entries.map { preset ->
                    SettingsChoiceItem(
                        title = fragment.getString(preset.titleRes),
                        detail = fragment.getString(preset.detailRes),
                        checked = preset == selected,
                    ) {
                        writeVideoFilterPreset(prefs, preset)
                        updateSummary()
                    }
                },
            )
            true
        }
    }

    private fun bindShaderManagerPreference() {
        val shaderPreference = fragment.findPreference<Preference>("managed_shaders") ?: return
        fun updateSummary() {
            val context = fragment.requireContext()
            val shaders = UserShaderManager.shaders(context)
            shaderPreference.summary = if (UserShaderManager.isEnabled(context)) {
                fragment.getString(R.string.shader_status, shaders.count { it.enabled }, shaders.size)
            } else {
                fragment.getString(R.string.shader_status_manager_off, shaders.size)
            }
        }
        updateSummary()
        shaderPreference.setOnPreferenceClickListener {
            ShaderManagerDialog(
                activity = fragment.requireActivity() as AppCompatActivity,
                requestImport = ::requestShaderImport,
                onChanged = { if (fragment.isAdded) updateSummary() },
            ).show()
            true
        }
    }

    private fun requestShaderImport(callback: (List<Uri>) -> Unit) {
        val context = fragment.requireContext()
        fragment.showSettingsChoiceDialog(
            fragment.getString(R.string.shader_import_choose_source),
            listOf(
                SettingsChoiceItem(title = fragment.getString(R.string.action_pick_file_old)) {
                    shaderImportCallback = callback
                    shaderFilesPicker.launch(
                        Intent(context, FilePickerActivity::class.java)
                            .putExtra("title", fragment.getString(R.string.shader_import_files))
                            .putExtra("skip", FilePickerActivity.SHADER_FILE_PICKER),
                    )
                },
                SettingsChoiceItem(title = fragment.getString(R.string.action_open_url)) {
                    shaderImportCallback = callback
                    shaderFilesPicker.launch(
                        Intent(context, FilePickerActivity::class.java)
                            .putExtra("title", fragment.getString(R.string.shader_import_files))
                            .putExtra("skip", FilePickerActivity.URL_DIALOG),
                    )
                },
                SettingsChoiceItem(title = fragment.getString(R.string.action_open_doc)) {
                    shaderImportCallback = callback
                    shaderDocumentPicker.launch(arrayOf("*/*"))
                },
                SettingsChoiceItem(title = fragment.getString(R.string.shader_import_folder)) {
                    shaderImportCallback = callback
                    shaderFolderPicker.launch(
                        Intent(context, FilePickerActivity::class.java)
                            .putExtra("title", fragment.getString(R.string.shader_import_folder))
                            .putExtra("skip", FilePickerActivity.FOLDER_PICKER),
                    )
                },
            ),
        )
    }
}
