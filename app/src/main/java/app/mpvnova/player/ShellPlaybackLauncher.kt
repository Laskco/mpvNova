package app.mpvnova.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.KeyEvent
import android.view.View
import androidx.core.content.ContextCompat
import java.io.File

internal object ShellPlaybackLauncher {
    fun launchLocalFile(
        context: Context,
        file: File,
        sourceLabel: String,
        launch: (Intent) -> Unit,
    ) {
        val autoNext = file.canQueueFromSelectedDirectory()
        val intent = Intent().apply {
            putExtra("filepath", file.absolutePath)
            putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.STORAGE.wireValue)
            putExtra(EXTRA_RECENT_SOURCE_LABEL, sourceLabel)
            putExtra(EXTRA_RECENT_DISPLAY_TITLE, file.name)
            if (autoNext) {
                component = localAutoNextComponent(context)
            } else {
                setClass(context, MPVActivity::class.java)
            }
        }
        launch(intent)
    }

    fun launchDocumentUri(
        context: Context,
        uri: Uri,
        sourceLabel: String,
        treeUri: Uri?,
        displayTitle: String?,
        launch: (Intent) -> Unit,
    ) {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            component = localAutoNextComponent(context)
            putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.OPEN_FOLDER.wireValue)
            putExtra(EXTRA_RECENT_SOURCE_LABEL, sourceLabel)
            if (!displayTitle.isNullOrBlank()) {
                putExtra(EXTRA_RECENT_DISPLAY_TITLE, displayTitle)
            }
            if (treeUri != null) {
                putExtra(EXTRA_RECENT_TREE_URI, treeUri.toString())
            }
        }
        launch(intent)
    }

    fun launchUrl(
        context: Context,
        rawUrl: String,
        sourceLabel: String? = null,
        launch: (Intent) -> Unit,
    ) {
        val target = rawUrl.trim()
        if (target.isEmpty()) return
        val localCandidate = target.startsWith('/') && File(target).canQueueFromSelectedDirectory()
        val lower = target.lowercase()
        val useActionViewUri = lower.contains("://") || lower.startsWith("data:")
        val intent = if (useActionViewUri) {
            Intent(Intent.ACTION_VIEW, Uri.parse(target))
        } else {
            Intent().putExtra("filepath", target)
        }
        if (localCandidate) {
            intent.component = localAutoNextComponent(context)
        } else {
            intent.setClass(context, MPVActivity::class.java)
        }
        intent.putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.OPEN_URL.wireValue)
        intent.putExtra(
            EXTRA_RECENT_SOURCE_LABEL,
            sourceLabel?.takeIf { it.isNotBlank() }
                ?: recentDefaultSourceLabel(RecentOrigin.OPEN_URL, target),
        )
        launch(intent)
    }

    fun launchRecentItem(
        context: Context,
        item: RecentHistoryItem,
        playFromStart: Boolean = false,
        launch: (Intent) -> Unit,
    ) {
        val target = item.launchTarget
        val lower = target.lowercase()
        val useActionViewUri = lower.startsWith("content://") ||
            (item.origin == RecentOrigin.OPEN_URL && (lower.contains("://") || lower.startsWith("data:")))
        val isLocal = item.origin == RecentOrigin.STORAGE && File(target).canQueueFromSelectedDirectory()
        val intent = if (useActionViewUri) {
            Intent(Intent.ACTION_VIEW, Uri.parse(target))
        } else {
            Intent().putExtra("filepath", target)
        }
        when {
            isLocal || item.origin == RecentOrigin.OPEN_FOLDER ->
                intent.component = localAutoNextComponent(context)
            else ->
                intent.setClass(context, MPVActivity::class.java)
        }
        intent.putExtra(EXTRA_RECENT_ORIGIN, item.origin.wireValue)
        intent.putExtra(EXTRA_RECENT_SOURCE_LABEL, item.sourceLabel)
        intent.putExtra(EXTRA_RECENT_DISPLAY_TITLE, item.title)
        if (!item.treeUri.isNullOrBlank()) {
            intent.putExtra(EXTRA_RECENT_TREE_URI, item.treeUri)
        }
        if (playFromStart) {
            intent.putExtra("from_start", true)
        }
        launch(intent)
    }
}

internal fun View.bindPaneLeftReturnToRail(onReturn: () -> Unit) {
    setOnKeyListener { _, keyCode, event ->
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN) {
            onReturn()
            true
        } else {
            false
        }
    }
}

internal fun resolveAttrOrColor(context: Context, attrRes: Int, fallbackColorRes: Int): Int =
    AppearanceTheme.resolveColorRes(context, attrRes, fallbackColorRes)

internal fun applyShellTextTreatment(root: View) {
    UiFont.applyToViewTree(root)
    AppearanceTheme.applyTextPaletteToViewTree(root)
}

internal fun Int.dpToPx(context: Context): Int =
    (this * context.resources.displayMetrics.density).toInt()

internal fun Float.dpToPx(context: Context): Int =
    (this * context.resources.displayMetrics.density).toInt()

internal fun Context.colorFromRes(resId: Int): Int = ContextCompat.getColor(this, resId)

internal fun Bundle.putShellState(state: ShellUiState) {
    putString("shell_main_section", state.mainSection.name)
    putInt("shell_active_settings_category", state.activeSettingsCategory?.index ?: -1)
    putString("shell_focus_zone", state.focusZone.name)
    putInt("shell_settings_depth", state.settingsSubFragmentDepth)
    putInt("shell_storage_depth", state.storageDirectoryDepth)
    putBoolean("shell_open_folder_active", state.openFolderTreeActive)
    putInt("shell_open_folder_depth", state.openFolderDirectoryDepth)
}

internal fun Bundle.readShellState(): ShellUiState? {
    val sectionName = getString("shell_main_section") ?: return null
    val mainSection = runCatching { MainSection.valueOf(sectionName) }.getOrDefault(MainSection.RECENT)
    val categoryIndex = getInt("shell_active_settings_category", -1)
    val activeCategory = if (mainSection == MainSection.SETTINGS && categoryIndex >= 0) {
        SettingsCategory.fromIndexOrNull(categoryIndex)
    } else {
        null
    }
    val zoneName = getString("shell_focus_zone")
    val focusZone = zoneName?.let { runCatching { FocusZone.valueOf(it) }.getOrNull() }
        ?: FocusZone.RAIL
    return ShellUiState(
        mainSection = mainSection,
        activeSettingsCategory = activeCategory,
        focusZone = focusZone,
        settingsSubFragmentDepth = if (activeCategory != null) getInt("shell_settings_depth", 0) else 0,
        storageDirectoryDepth = getInt("shell_storage_depth", 0),
        openFolderTreeActive = getBoolean("shell_open_folder_active", false),
        openFolderDirectoryDepth = getInt("shell_open_folder_depth", 0),
    )
}

internal inline fun <reified T : Parcelable> Bundle.getTypedParcelable(key: String): T? =
    androidx.core.os.BundleCompat.getParcelable(this, key, T::class.java)
