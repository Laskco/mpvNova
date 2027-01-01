package app.mpvnova.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkProtocol
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import app.mpvnova.player.network.NetworkStreamProxy
import java.io.File

internal const val EXTRA_NETWORK_AUTO_PREV_URLS = "app.mpvnova.player.extra.NETWORK_AUTO_PREV_URLS"
internal const val EXTRA_NETWORK_AUTO_NEXT_URLS = "app.mpvnova.player.extra.NETWORK_AUTO_NEXT_URLS"
private const val MAX_NETWORK_QUEUE_DIRECTION = 64
private const val MAX_PROXY_REGISTRATION_BUDGET = 400

internal data class NetworkPlaylistQueues(
    val precedingUrls: ArrayList<String> = arrayListOf(),
    val followingUrls: ArrayList<String> = arrayListOf(),
)

internal object ShellPlaybackLauncher {
    fun launchLocalFile(
        context: Context,
        file: File,
        sourceLabel: String,
        playFromStart: Boolean = false,
        launch: (Intent) -> Unit,
    ) {
        val autoNext = file.canQueueFromSelectedDirectory()
        val intent = Intent().apply {
            putExtra("filepath", file.absolutePath)
            putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.STORAGE.wireValue)
            putExtra(EXTRA_RECENT_SOURCE_LABEL, sourceLabel)
            putExtra(EXTRA_RECENT_DISPLAY_TITLE, file.name)
            if (playFromStart) {
                putExtra("from_start", true)
                putExtra(EXTRA_KEEP_NETWORK_PROGRESS, true)
            }
            if (autoNext) {
                component = localAutoNextComponent(context)
            } else {
                setClass(context, MPVActivity::class.java)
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
        queuedPrecedingUrls: ArrayList<String> = arrayListOf(),
        queuedFollowingUrls: ArrayList<String> = arrayListOf(),
        playFromStart: Boolean = false,
        launch: (Intent) -> Unit,
    ) {
        val networkValues = context.networkOverrides()
        NetworkStreamProxy.setStreamTimeoutSeconds(
            networkValues[NetworkSetting.TIMEOUT]?.toIntOrNull(),
        )
        NetworkStreamProxy.setHttpAcceleratorConfig(context.currentHttpAcceleratorConfig(networkValues))
        val sidecarUrls = sidecarSubtitles.map { sub ->
            NetworkStreamProxy.registerFile(server, sub.path, sub.name)
        } + extraSubtitleUrls
        val proxyUrl = NetworkStreamProxy.registerFile(
            server = server,
            relativePath = entry.path,
            fileName = entry.name,
            sidecarSubUrls = sidecarUrls,
        )
        NetworkStreamProxy.prewarmAcceleratedStreamAsync(proxyUrl)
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
            if (queuedPrecedingUrls.isNotEmpty()) {
                putStringArrayListExtra(EXTRA_NETWORK_AUTO_PREV_URLS, queuedPrecedingUrls)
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
            launchRecentNetworkItem(context, item, target, playFromStart, onUnavailable, launch)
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
            isLocal ->
                intent.component = localAutoNextComponent(context)
            else ->
                intent.setClass(context, MPVActivity::class.java)
        }
        intent.putExtra(EXTRA_RECENT_ORIGIN, item.origin.wireValue)
        intent.putExtra(EXTRA_RECENT_SOURCE_LABEL, item.sourceLabel)
        intent.putExtra(EXTRA_RECENT_DISPLAY_TITLE, item.title)
        if (playFromStart) {
            intent.putExtra("from_start", true)
        }
        launch(intent)
    }

    @Suppress("LongParameterList")
    private fun launchRecentNetworkItem(
        context: Context,
        item: RecentHistoryItem,
        target: String,
        playFromStart: Boolean,
        onUnavailable: (() -> Unit)?,
        launch: (Intent) -> Unit,
    ) {
        val appContext = context.applicationContext
        val autoNextEnabled = PreferenceManager.getDefaultSharedPreferences(appContext)
            .getBoolean(PREF_LOCAL_AUTO_NEXT, true)
        NetworkRepository.runBackground {
            val resolved = runCatching { NetworkRepository.resolveProxyUrlForRef(appContext, target) }.getOrNull()
            if (resolved == null) {
                NetworkRepository.postMain {
                    Toast.makeText(context, R.string.network_recent_unavailable, Toast.LENGTH_SHORT).show()
                    onUnavailable?.invoke()
                }
                return@runBackground
            }
            val queues = if (autoNextEnabled) {
                buildRecentNetworkQueues(appContext, resolved)
            } else {
                NetworkPlaylistQueues()
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resolved.proxyUrl)).apply {
                setClass(appContext, MPVActivity::class.java)
                putExtra("title", item.title)
                putExtra(EXTRA_RECENT_ORIGIN, RecentOrigin.NETWORK.wireValue)
                putExtra(EXTRA_RECENT_LAUNCH_TARGET, resolved.networkRef)
                putExtra(EXTRA_RECENT_SOURCE_LABEL, resolved.server.displayTitle())
                putExtra(EXTRA_RECENT_DISPLAY_TITLE, item.title)
                if (playFromStart) putExtra("from_start", true)
                if (queues.precedingUrls.isNotEmpty()) {
                    putStringArrayListExtra(EXTRA_NETWORK_AUTO_PREV_URLS, queues.precedingUrls)
                }
                if (queues.followingUrls.isNotEmpty()) {
                    putStringArrayListExtra(EXTRA_NETWORK_AUTO_NEXT_URLS, queues.followingUrls)
                }
            }
            NetworkRepository.postMain { launch(intent) }
        }
    }
}

private fun buildRecentNetworkQueues(
    appContext: Context,
    resolved: NetworkRepository.ResolvedNetworkPlayback,
): NetworkPlaylistQueues {
    if (!isPathBrowsableProtocol(resolved.server.protocol)) return NetworkPlaylistQueues()
    val normalizedPath = NetworkModels.normalizeRelativePath(resolved.relativePath)
    val parentPath = normalizedPath.substringBeforeLast('/', "")
    val rawEntries = runCatching {
        NetworkRepository.listDirectoryBlocking(resolved.server, parentPath)
    }.getOrNull().orEmpty()
    if (rawEntries.size <= 1) return NetworkPlaylistQueues()
    val selected = rawEntries.firstOrNull {
        !it.isDirectory && NetworkModels.normalizeRelativePath(it.path) == normalizedPath
    } ?: return NetworkPlaylistQueues()
    val browserPrefs = appContext.getSharedPreferences("network_browser", Context.MODE_PRIVATE)
    val legacySort = PreferenceManager.getDefaultSharedPreferences(appContext)
        .getString("network_file_sort_mode", StorageSortMode.NAME_ASC.prefValue)
    val sortMode = StorageSortMode.fromPrefValue(browserPrefs.getString("sort:${resolved.server.id}", legacySort))
    val subtitleIndex = NetworkRepository.buildSidecarSubtitleIndex(rawEntries)
    return buildNetworkPlaylistQueues(
        server = resolved.server,
        selected = selected,
        rawEntries = rawEntries,
        subtitleIndex = subtitleIndex,
        filterMode = StorageFilterMode.ALL,
        sortMode = sortMode,
        initialSidecarCount = 0,
    )
}

private fun isPathBrowsableProtocol(protocol: NetworkProtocol): Boolean =
    protocol != NetworkProtocol.DLNA && protocol != NetworkProtocol.JELLYFIN

@Suppress("LongParameterList")
internal fun buildNetworkPlaylistQueues(
    server: NetworkServer,
    selected: NetworkEntry,
    rawEntries: List<NetworkEntry>,
    subtitleIndex: List<NetworkRepository.SidecarSubtitleEntry>,
    filterMode: StorageFilterMode,
    sortMode: StorageSortMode,
    initialSidecarCount: Int,
): NetworkPlaylistQueues {
    val ordered = filterPlayableNetworkSiblings(selected, rawEntries, filterMode, sortMode)
    if (ordered.size <= 1) return NetworkPlaylistQueues()
    val selectedNormPath = NetworkModels.normalizeRelativePath(selected.path)
    val startIdx = ordered.indexOfFirst {
        it.path == selected.path || NetworkModels.normalizeRelativePath(it.path) == selectedNormPath
    }
    if (startIdx < 0) return NetworkPlaylistQueues()

    var registeredBudget = 1 + initialSidecarCount
    val following = ArrayList<String>()
    val nextEnd = (startIdx + 1 + MAX_NETWORK_QUEUE_DIRECTION).coerceAtMost(ordered.size)
    for (i in (startIdx + 1) until nextEnd) {
        val url = registerSiblingEntry(server, ordered[i], rawEntries, subtitleIndex, registeredBudget) { cost ->
            registeredBudget += cost
        } ?: break
        following.add(url)
    }

    val precedingReversed = ArrayList<String>()
    val prevStart = (startIdx - MAX_NETWORK_QUEUE_DIRECTION).coerceAtLeast(0)
    for (i in (startIdx - 1) downTo prevStart) {
        val url = registerSiblingEntry(server, ordered[i], rawEntries, subtitleIndex, registeredBudget) { cost ->
            registeredBudget += cost
        } ?: break
        precedingReversed.add(url)
    }
    precedingReversed.reverse()
    return NetworkPlaylistQueues(precedingUrls = precedingReversed, followingUrls = following)
}

private fun filterPlayableNetworkSiblings(
    selected: NetworkEntry,
    rawEntries: List<NetworkEntry>,
    filterMode: StorageFilterMode,
    sortMode: StorageSortMode,
): List<NetworkEntry> {
    val selectedExt = selected.extensionLower()
    val isVideoFamily = selectedExt in Utils.VIDEO_EXTENSIONS
    val isAudioFamily = selectedExt in Utils.AUDIO_EXTENSIONS
    val fallbackPlayable = !isVideoFamily && !isAudioFamily && NetworkRepository.isPlayableMediaEntry(selected)
    if (!isVideoFamily && !isAudioFamily && !fallbackPlayable) return emptyList()
    val effectiveFilter = if (fallbackPlayable) StorageFilterMode.ALL else filterMode
    return NetworkRepository.filterAndSort(rawEntries, effectiveFilter, sortMode).filter { candidate ->
        !candidate.isDirectory && when {
            isVideoFamily -> candidate.extensionLower() in Utils.VIDEO_EXTENSIONS
            isAudioFamily -> candidate.extensionLower() in Utils.AUDIO_EXTENSIONS
            else -> NetworkRepository.isPlayableMediaEntry(candidate)
        }
    }
}

private inline fun registerSiblingEntry(
    server: NetworkServer,
    entry: NetworkEntry,
    rawEntries: List<NetworkEntry>,
    subtitleIndex: List<NetworkRepository.SidecarSubtitleEntry>,
    currentBudget: Int,
    onConsumeBudget: (Int) -> Unit,
): String? {
    val subEntries = NetworkRepository.findMatchingSidecarSubtitles(entry, rawEntries, subtitleIndex)
    val cost = 1 + subEntries.size
    if (currentBudget + cost > MAX_PROXY_REGISTRATION_BUDGET) return null
    val subUrls = subEntries.map { sub -> NetworkStreamProxy.registerFile(server, sub.path, sub.name) }
    val proxyUrl = NetworkStreamProxy.registerFile(
        server = server,
        relativePath = entry.path,
        fileName = entry.name,
        sidecarSubUrls = subUrls,
    )
    onConsumeBudget(cost)
    return proxyUrl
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
    )
}
