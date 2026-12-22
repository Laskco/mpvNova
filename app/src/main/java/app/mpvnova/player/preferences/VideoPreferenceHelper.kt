package app.mpvnova.player.preferences

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.FilePickerDialogFragment
import app.mpvnova.player.PREF_VIDEO_DEINTERLACE
import app.mpvnova.player.PREF_VIDEO_FILTER_PRESET
import app.mpvnova.player.R
import app.mpvnova.player.ShaderImportRequest
import app.mpvnova.player.ShaderManagerDialog
import app.mpvnova.player.UiFont
import app.mpvnova.player.UserShaderManager
import app.mpvnova.player.Utils
import app.mpvnova.player.VideoDeinterlaceMode
import app.mpvnova.player.VideoFilterPreset
import app.mpvnova.player.effectiveVideoFilterPresetId
import app.mpvnova.player.shaderImportUrisFromResult
import app.mpvnova.player.videoDeinterlaceMode
import app.mpvnova.player.writeVideoFilterPreset
import java.io.File

internal class VideoPreferenceHelper(
    private val fragment: PreferenceFragmentCompat,
) {
    private var shaderImportCallback: ((ShaderImportRequest) -> Unit)? = null
    private val shaderDocumentPicker =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            shaderImportCallback?.invoke(ShaderImportRequest(uri?.let(::listOf).orEmpty(), standalone = true))
            shaderImportCallback = null
        }

    fun bindPreferences() {
        registerPickerResultListeners()
        bindVideoFilterPresetPreference()
        bindDeinterlacePreference()
        bindShaderManagerPreference()
    }

    private fun registerPickerResultListeners() {
        val fm = fragment.childFragmentManager
        fm.setFragmentResultListener(REQUEST_SHADER_FILES, fragment) { _, bundle ->
            val (resultCode, data) = FilePickerDialogFragment.toActivityResult(bundle)
            shaderImportCallback?.invoke(
                ShaderImportRequest(shaderImportUrisFromResult(resultCode, data), standalone = true),
            )
            shaderImportCallback = null
        }
        fm.setFragmentResultListener(REQUEST_SHADER_FOLDER, fragment) { _, bundle ->
            val (resultCode, data) = FilePickerDialogFragment.toActivityResult(bundle)
            val folder = shaderImportUrisFromResult(resultCode, data)
                .singleOrNull()
                ?.path
                ?.let(::File)
            val uris = folder?.let { selected ->
                UserShaderManager.rememberFolder(fragment.requireContext(), Uri.fromFile(selected))
                UserShaderManager.shaderUrisInDirectory(selected)
            }.orEmpty()
            shaderImportCallback?.invoke(ShaderImportRequest(uris, standalone = false))
            shaderImportCallback = null
        }
    }

    private fun bindVideoFilterPresetPreference() {
        val preference = fragment.findPreference<Preference>(PREF_VIDEO_FILTER_PRESET) ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext())
        fun selectedPreset(): VideoFilterPreset? = VideoFilterPreset.fromPref(
            effectiveVideoFilterPresetId(prefs),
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

    private fun bindDeinterlacePreference() {
        val preference = fragment.findPreference<Preference>(PREF_VIDEO_DEINTERLACE) ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(fragment.requireContext())
        fun updateSummary() {
            preference.summary = fragment.getString(prefs.videoDeinterlaceMode().titleRes)
        }
        updateSummary()
        preference.setOnPreferenceClickListener {
            val selected = prefs.videoDeinterlaceMode()
            fragment.requireActivity().showSettingsChoiceDialog(
                title = fragment.getString(R.string.pref_video_deinterlace_title),
                items = VideoDeinterlaceMode.entries.map { mode ->
                    SettingsChoiceItem(
                        title = fragment.getString(mode.titleRes),
                        detail = fragment.getString(mode.detailRes),
                        checked = mode == selected,
                    ) {
                        prefs.edit().putString(PREF_VIDEO_DEINTERLACE, mode.prefValue).apply()
                        updateSummary()
                    }
                },
                message = fragment.getString(R.string.pref_video_deinterlace_summary),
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

    private fun requestShaderImport(callback: (ShaderImportRequest) -> Unit) {
        fragment.showSettingsChoiceDialog(
            fragment.getString(R.string.shader_import_choose_source),
            listOf(
                SettingsChoiceItem(title = fragment.getString(R.string.action_pick_file_old)) {
                    shaderImportCallback = callback
                    FilePickerDialogFragment.show(
                        fragmentManager = fragment.childFragmentManager,
                        title = fragment.getString(R.string.shader_import_files),
                        mode = FilePickerDialogFragment.MODE_SHADER_FILE_PICKER,
                        requestKey = REQUEST_SHADER_FILES,
                    )
                },
                SettingsChoiceItem(title = fragment.getString(R.string.action_open_url)) {
                    showShaderUrlDialog(callback)
                },
                SettingsChoiceItem(title = fragment.getString(R.string.action_open_doc)) {
                    shaderImportCallback = callback
                    try {
                        shaderDocumentPicker.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        shaderImportCallback = null
                        Toast.makeText(
                            fragment.requireContext(),
                            R.string.storage_browser_unavailable,
                            Toast.LENGTH_LONG,
                        ).show()
                        callback(ShaderImportRequest(emptyList(), standalone = true))
                    }
                },
                SettingsChoiceItem(title = fragment.getString(R.string.shader_import_folder)) {
                    shaderImportCallback = callback
                    FilePickerDialogFragment.show(
                        fragmentManager = fragment.childFragmentManager,
                        title = fragment.getString(R.string.shader_import_folder),
                        mode = FilePickerDialogFragment.MODE_FOLDER_PICKER,
                        requestKey = REQUEST_SHADER_FOLDER,
                    )
                },
            ),
        )
    }

    private fun showShaderUrlDialog(callback: (ShaderImportRequest) -> Unit) {
        val helper = Utils.OpenUrlDialog(fragment.requireContext())
        with(helper) {
            builder.setPositiveButton(R.string.dialog_ok) { _, _ ->
                val intent = Intent().putExtra("path", helper.text)
                callback(
                    ShaderImportRequest(
                        shaderImportUrisFromResult(Activity.RESULT_OK, intent),
                        standalone = true,
                    ),
                )
            }
            builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
            create().apply {
                show()
                styleAsTvPanel()
                window?.decorView?.let { decor ->
                    UiFont.applyToViewTree(decor)
                    AppearanceTheme.applyTextPaletteToViewTree(decor)
                }
            }
        }
    }

    private companion object {
        const val REQUEST_SHADER_FILES = "mpvnova.shader_files_picker"
        const val REQUEST_SHADER_FOLDER = "mpvnova.shader_folder_picker"
    }
}
