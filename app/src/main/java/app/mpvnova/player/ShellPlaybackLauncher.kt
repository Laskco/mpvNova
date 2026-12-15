package app.mpvnova.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import app.mpvnova.player.network.NetworkStreamProxy
import java.io.File

internal const val EXTRA_NETWORK_AUTO_NEXT_URLS = "app.mpvnova.player.extra.NETWORK_AUTO_NEXT_URLS"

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

    @Suppress("LongParameterList")
    fun launchNetworkFile(
        context: Context,
        server: NetworkServer,
        entry: NetworkEntry,
        sidecarSubtitles: List<NetworkEntry> = emptyList(),
        extraSubtitleUrls: List<String> = emptyList(),
        queuedFollowingUrls: ArrayList<String> = arrayListOf(),
        playFromStart: Boolean = false,
        launch: (Intent) -> Unit,
    ) {
        val sidecarUrls = sidecarSubtitles.map { sub ->
            NetworkStreamProxy.registerFile(server, sub.path, sub.name)
        } + extraSubtitleUrls
        val proxyUrl = NetworkStreamProxy.registerFile(
            server = server,
            relativePath = entry.path,
            fileName = entry.name,
            sidecarSubUrls = sidecarUrls,
        )
        val networkRef = NetworkModels.encodeNetworkRef(server.id, entry.path)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(proxyUrl)).apply {
            setClass(context, MPVActivity::class.java)
            putExtra("title", entry.name)
            putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.NETWORK.wireValue)
            putExtra(EXTRA_RECENT_LAUNCH_TARGET, networkRef)
            putExtra(EXTRA_RECENT_SOURCE_LABEL, server.displayTitle())
            putExtra(EXTRA_RECENT_DISPLAY_TITLE, entry.name)
            if (playFromStart) {
                putExtra("from_start", true)
            }
            if (sidecarUrls.isNotEmpty()) {
                val subUris = sidecarUrls.map(Uri::parse).toTypedArray()
                putExtra("subs", subUris)
                putExtra("subs.enable", arrayOf(subUris.first()))
            }
            if (queuedFollowingUrls.isNotEmpty()) {
                putStringArrayListExtra(EXTRA_NETWORK_AUTO_NEXT_URLS, queuedFollowingUrls)
            }
        }
        launch(intent)
    }

    fun launchRecentItem(
        context: Context,
        item: RecentHistoryItem,
        playFromStart: Boolean = false,
        onUnavailable: (() -> Unit)? = null,
        launch: (Intent) -> Unit,
    ) {
        val target = item.launchTarget
        if (item.origin == RecentOrigin.NETWORK || NetworkModels.isNetworkRef(target)) {
            NetworkRepository.resolveProxyUrlForRefAsync(context, target) { resolved ->
                if (resolved == null) {
                    Toast.makeText(context, R.string.network_recent_unavailable, Toast.LENGTH_SHORT).show()
                    onUnavailable?.invoke()
                    return@resolveProxyUrlForRefAsync
                }
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resolved.proxyUrl)).apply {
                    setClass(context, MPVActivity::class.java)
                    putExtra("title", item.title)
                    putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.NETWORK.wireValue)
                    putExtra(EXTRA_RECENT_LAUNCH_TARGET, resolved.networkRef)
                    putExtra(EXTRA_RECENT_SOURCE_LABEL, resolved.server.displayTitle())
                    putExtra(EXTRA_RECENT_DISPLAY_TITLE, item.title)
                    if (playFromStart) {
                        putExtra("from_start", true)
                    }
                }
                launch(intent)
            }
            return
        }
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
    putBoolean("shell_network_active", state.networkServerActive)
    putInt("shell_network_depth", state.networkDirectoryDepth)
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
        networkServerActive = getBoolean("shell_network_active", false),
        networkDirectoryDepth = getInt("shell_network_depth", 0),
        openFolderTreeActive = getBoolean("shell_open_folder_active", false),
        openFolderDirectoryDepth = getInt("shell_open_folder_depth", 0),
    )
}
