package app.mpvnova.player

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import java.io.File
import app.mpvnova.player.preferences.SettingsChoiceItem
import app.mpvnova.player.preferences.showSettingsChoiceDialog

internal fun MPVActivity.openShaderManagerPanel() {
    val restore = keepPlaybackForDialog()
    ShaderManagerDialog(
        activity = this,
        requestImport = { callback ->
            showShaderImportChoices(callback)
        },
        onChanged = { player.reconcileManagedShaders() },
        onDismiss = {
            restore()
            reopenDrawerIfPending()
        },
    ).show()
}

private fun MPVActivity.showShaderImportChoices(callback: (ShaderImportRequest) -> Unit) {
    val choices = listOf(
        SettingsChoiceItem(title = getString(R.string.action_pick_file_old)) {
            openFilePickerFor(
                getString(R.string.shader_import_files),
                FilePickerDialogFragment.MODE_SHADER_FILE_PICKER,
                useCurrentMediaPath = false,
            ) { resultCode, data ->
                callback(ShaderImportRequest(shaderImportUrisFromResult(resultCode, data), standalone = true))
            }
        },
        SettingsChoiceItem(title = getString(R.string.action_open_url)) {
            openUrlDialogForResult { resultCode, data ->
                callback(ShaderImportRequest(shaderImportUrisFromResult(resultCode, data), standalone = true))
            }
        },
        SettingsChoiceItem(title = getString(R.string.action_open_doc)) {
            pendingActivityResultCallback = { resultCode, data ->
                callback(ShaderImportRequest(shaderImportUrisFromResult(resultCode, data), standalone = true))
            }
            try {
                documentResultLauncher.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                pendingActivityResultCallback = null
                Toast.makeText(this, R.string.storage_browser_unavailable, Toast.LENGTH_LONG).show()
                callback(ShaderImportRequest(emptyList(), standalone = true))
            }
        },
        SettingsChoiceItem(title = getString(R.string.shader_import_folder)) {
            openFilePickerFor(
                getString(R.string.shader_import_folder),
                FilePickerDialogFragment.MODE_FOLDER_PICKER,
                useCurrentMediaPath = false,
            ) { resultCode, data ->
                val folder = shaderImportUrisFromResult(resultCode, data)
                    .singleOrNull()
                    ?.path
                    ?.let(::File)
                val uris = folder?.let { selected ->
                    UserShaderManager.rememberFolder(this, Uri.fromFile(selected))
                    UserShaderManager.shaderUrisInDirectory(selected)
                }.orEmpty()
                callback(ShaderImportRequest(uris, standalone = false))
            }
        },
    )
    showSettingsChoiceDialog(
        getString(R.string.shader_import_choose_source),
        choices,
    )
}
