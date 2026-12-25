package app.mpvnova.player

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.ShellPaneNetworkBinding
import app.mpvnova.player.network.DiscoveredLanServer
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import org.json.JSONException
import org.json.JSONObject

private const val NETWORK_LIST_PREFETCH_COUNT = 12
private const val NETWORK_LIST_VIEW_CACHE_SIZE = 20
private const val PIN_CHIP_HEIGHT_DP = 40
private const val PIN_CHIP_GAP_DP = 6
private const val PIN_CHIP_TEXT_SIZE_SP = 12f

private val UNREACHABLE_ERROR_MARKERS = listOf(
    "timed out",
    "timeout",
    "refused",
    "unreachable",
    "unknown host",
    "unable to resolve",
    "no route",
    "failed to connect",
    "connection reset",
    "authentication failed",
    "login failed",
    "http 401",
    "http 403",
    "api key",
)

internal enum class NetworkRailReturnTarget { LIST, HEADER, PIN }

internal fun saveRememberedDirectory(
    prefs: SharedPreferences,
    serverId: String,
    currentPath: String,
    folderLabels: Map<String, String>,
) {
    val chain = JSONObject()
    var cursor = currentPath
    while (cursor.isNotEmpty()) {
        folderLabels[cursor]?.takeIf { it.isNotBlank() }?.let { chain.put(cursor, it) }
        val parent = NetworkModels.parentRelativePath(cursor)
        if (parent == cursor) break
        cursor = parent
    }
    val editor = prefs.edit().putString("path:$serverId", currentPath)
    val leaf = folderLabels[currentPath]
    if (leaf != null) editor.putString("label:$serverId", leaf) else editor.remove("label:$serverId")
    if (chain.length() > 0) {
        editor.putString("labels:$serverId", chain.toString())
    } else {
        editor.remove("labels:$serverId")
    }
    editor.apply()
}

internal fun restoreFolderLabels(
    prefs: SharedPreferences,
    serverId: String,
    path: String,
    target: MutableMap<String, String>,
) {
    val rawJson = prefs.getString("labels:$serverId", null)
    if (!rawJson.isNullOrBlank()) {
        try {
            val obj = JSONObject(rawJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key, "").takeIf { it.isNotBlank() }
                if (value != null) target[key] = value
            }
        } catch (_: JSONException) {
            // Fall back to legacy single-label key below.
        }
    }
    if (path.isNotEmpty() && path !in target) {
        prefs.getString("label:$serverId", null)?.takeIf { it.isNotBlank() }?.let { target[path] = it }
    }
}

internal fun isServerUnreachableError(message: String): Boolean {
    val lower = message.lowercase()
    return UNREACHABLE_ERROR_MARKERS.any { marker -> marker in lower }
}

internal fun configureNetworkRecycler(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
) {
    val lm = TvWeightedLinearLayoutManager(ctx).apply {
        initialPrefetchItemCount = NETWORK_LIST_PREFETCH_COUNT
    }
    binding.shellNetworkList.setHasFixedSize(true)
    binding.shellNetworkList.layoutManager = lm
    binding.shellNetworkList.itemAnimator = null
    binding.shellNetworkList.setItemViewCacheSize(NETWORK_LIST_VIEW_CACHE_SIZE)
    binding.shellNetworkList.adapter = adapter
}

internal fun showLanScanToast(ctx: Context, count: Int) {
    val msg = if (count > 0) {
        ctx.getString(R.string.network_scan_found_count, count)
    } else {
        ctx.getString(R.string.network_scan_none_found)
    }
    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
}

@Suppress("LongParameterList")
internal fun bindNetworkControlClicks(
    binding: ShellPaneNetworkBinding,
    onAdd: () -> Unit,
    onScan: () -> Unit,
    onReorder: () -> Unit,
    onServers: () -> Unit,
    onUp: () -> Unit,
    onSort: () -> Unit,
    onFilter: () -> Unit,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
) {
    binding.shellNetworkAddBtn.setOnClickListener { onAdd() }
    binding.shellNetworkScanBtn.setOnClickListener { onScan() }
    binding.shellNetworkReorderBtn.setOnClickListener { onReorder() }
    binding.shellNetworkServersBtn.setOnClickListener { onServers() }
    binding.shellNetworkUpBtn.setOnClickListener { onUp() }
    binding.shellNetworkSortBtn.setOnClickListener { onSort() }
    binding.shellNetworkFilterBtn.setOnClickListener { onFilter() }
    binding.shellNetworkSearchBtn.setOnClickListener { onSearch() }
    binding.shellNetworkRefreshBtn.setOnClickListener { onRefresh() }
}

internal fun handleNetworkBodyKey(
    keyCode: Int,
    event: KeyEvent,
    releaseBodyFocus: () -> Unit,
    onLeftToRail: () -> Unit,
    onUpToHeader: () -> Boolean,
): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN) return false
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            releaseBodyFocus()
            onLeftToRail()
            true
        }
        KeyEvent.KEYCODE_DPAD_UP -> {
            releaseBodyFocus()
            onUpToHeader()
        }
        else -> false
    }
}

internal fun prefillFromDiscovered(discovered: DiscoveredLanServer): NetworkServer {
    val defaultPortForScheme = NetworkServer(
        name = "",
        protocol = discovered.protocol,
        host = discovered.host,
        useHttps = discovered.useHttps,
    ).effectivePort()
    return NetworkServer(
        name = discovered.serviceName,
        protocol = discovered.protocol,
        host = discovered.host,
        port = discovered.port.takeIf { it != defaultPortForScheme },
        basePath = discovered.basePath,
        useHttps = discovered.useHttps,
        createdAtMs = 0L,
    )
}

internal fun findNetworkRowFocusTarget(list: TvNativeScrollbarRecyclerView, position: Int): View? {
    val itemView = list.findViewHolderForAdapterPosition(position)?.itemView
        ?: if (position == 0) list.getChildAt(0) else null
    return itemView?.findViewById<View>(R.id.networkServerPrimary)
        ?: itemView?.findViewById<View>(R.id.networkEntryRow)
}

internal fun focusNetworkListRowAt(
    list: TvNativeScrollbarRecyclerView,
    adapterCount: () -> Int,
    position: Int,
    deferAfterLayout: Boolean,
    canFocus: () -> Boolean,
    releaseBodyFocus: () -> Unit,
): Boolean {
    val count = adapterCount()
    if (count <= 0) return false
    val clamped = position.coerceIn(0, count - 1)
    if (!deferAfterLayout) {
        releaseBodyFocus()
        if (findNetworkRowFocusTarget(list, clamped)?.requestFocus() == true) return true
        list.scrollToPosition(clamped)
    }
    // Wait until pending scroll offsets and adapter changes have been applied.
    list.doOnPreDraw {
        releaseBodyFocus()
        val liveCount = adapterCount()
        if (!canFocus() || !list.isVisible || liveCount == 0) return@doOnPreDraw
        val liveClamped = position.coerceIn(0, liveCount - 1)
        val rowFocusTarget = findNetworkRowFocusTarget(list, liveClamped)
        if (rowFocusTarget != null) {
            rowFocusTarget.requestFocus()
        } else {
            list.scrollToPosition(liveClamped)
            list.post {
                if (canFocus()) findNetworkRowFocusTarget(list, liveClamped)?.requestFocus()
            }
        }
    }
    list.invalidate()
    return true
}

@Suppress("LongParameterList")
internal fun populateNetworkPinnedChips(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    visible: Boolean,
    savedServers: List<NetworkServer>,
    pinnedFolders: List<PinnedNetworkFolder>,
    onOpenPin: (PinnedNetworkFolder) -> Unit,
    onUnpin: (PinnedNetworkFolder) -> Unit,
    onLeftToRail: () -> Unit,
    onUpToHeader: () -> Boolean,
    onDownToBody: () -> Boolean,
    onFocused: (Int) -> Unit,
) {
    val serverIds = savedServers.mapTo(HashSet(savedServers.size)) { it.id }
    val validPins = if (visible) pinnedFolders.filter { it.serverId in serverIds } else emptyList()
    val hasPins = validPins.isNotEmpty()
    binding.shellNetworkPinnedScroll.isVisible = hasPins
    if (!hasPins) binding.shellNetworkPinnedScrollbarTrack.isVisible = false
    else binding.shellNetworkPinnedScroll.requestLayout()
    updateNetworkBodyTopMargin(ctx, binding.shellNetworkBody, isServerList = visible, hasPins = hasPins)
    val container = binding.shellNetworkPinnedRow
    val desiredKeys = validPins.map { "${it.stableKey}|${it.label}" }
    if (container.tag == desiredKeys) return
    container.tag = desiredKeys
    container.removeAllViews()
    if (validPins.isEmpty()) return

    val chipHeight = PIN_CHIP_HEIGHT_DP.dpToPx(ctx)
    val chipGap = PIN_CHIP_GAP_DP.dpToPx(ctx)
    val accentColor = resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
    validPins.forEachIndexed { index, pin ->
        val chip = ShellChipButton(ctx).apply {
            text = pin.label
            isFocusable = true
            isClickable = true
            minHeight = chipHeight
            minimumHeight = chipHeight
            textSize = PIN_CHIP_TEXT_SIZE_SP
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setBackgroundResource(R.drawable.bg_shell_chip)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                chipHeight,
            ).apply {
                if (index < validPins.lastIndex) marginEnd = chipGap
            }
            setOnClickListener { onOpenPin(pin) }
            setOnLongClickListener { onUnpin(pin); true }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocused(index) }
            setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (index == 0) {
                        onLeftToRail()
                        true
                    } else {
                        false
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (index == validPins.lastIndex) onUpToHeader() else false
                    KeyEvent.KEYCODE_DPAD_UP -> onUpToHeader()
                    KeyEvent.KEYCODE_DPAD_DOWN -> onDownToBody()
                    else -> false
                }
            }
        }
        container.addView(chip)
    }
    applyShellTextTreatment(container)
}

@Suppress("LongParameterList")
internal fun launchNetworkRemoteFileAsync(
    host: MainActivity,
    server: NetworkServer,
    entry: NetworkEntry,
    rawEntries: List<NetworkEntry>,
    filterMode: StorageFilterMode,
    sortMode: StorageSortMode,
    playFromStart: Boolean,
    extraSubtitleUrls: List<String> = emptyList(),
    isStillActive: () -> Boolean,
    onFailed: () -> Unit,
) {
    val appContext = host.applicationContext
    val autoNextEnabled = PreferenceManager.getDefaultSharedPreferences(appContext)
        .getBoolean(PREF_LOCAL_AUTO_NEXT, true)
    NetworkRepository.runBackground {
        val prepared = runCatching {
            val subtitleIndex = NetworkRepository.buildSidecarSubtitleIndex(rawEntries)
            val sidecarSubs = NetworkRepository.findMatchingSidecarSubtitles(entry, rawEntries, subtitleIndex)
            val queues = if (autoNextEnabled) {
                buildNetworkPlaylistQueues(
                    server = server,
                    selected = entry,
                    rawEntries = rawEntries,
                    subtitleIndex = subtitleIndex,
                    filterMode = filterMode,
                    sortMode = sortMode,
                    initialSidecarCount = sidecarSubs.size,
                )
            } else {
                NetworkPlaylistQueues()
            }
            var builtIntent: Intent? = null
            ShellPlaybackLauncher.launchNetworkFile(
                context = appContext,
                server = server,
                entry = entry,
                sidecarSubtitles = sidecarSubs,
                extraSubtitleUrls = extraSubtitleUrls,
                queuedPrecedingUrls = queues.precedingUrls,
                queuedFollowingUrls = queues.followingUrls,
                playFromStart = playFromStart,
            ) { intent ->
                if (playFromStart) intent.putExtra(EXTRA_KEEP_NETWORK_PROGRESS, true)
                builtIntent = intent
            }
            builtIntent
        }.getOrNull()
        NetworkRepository.postMain {
            if (prepared != null && isStillActive()) {
                host.launchPlayerIntent(prepared)
            } else {
                onFailed()
            }
        }
    }
}

internal fun networkHeaderChips(binding: ShellPaneNetworkBinding): List<View> = listOf(
    binding.shellNetworkAddBtn,
    binding.shellNetworkScanBtn,
    binding.shellNetworkReorderBtn,
    binding.shellNetworkServersBtn,
    binding.shellNetworkUpBtn,
    binding.shellNetworkTopBtn,
    binding.shellNetworkBottomBtn,
    binding.shellNetworkSortBtn,
    binding.shellNetworkFilterBtn,
    binding.shellNetworkSearchBtn,
    binding.shellNetworkRefreshBtn,
)

internal fun firstVisibleNetworkHeaderChip(binding: ShellPaneNetworkBinding): View? =
    networkHeaderChips(binding).firstOrNull { it.isVisible }

internal fun bindHeaderNavigationListeners(
    binding: ShellPaneNetworkBinding,
    onLeftFromHeader: () -> Unit,
    onLeftToRail: () -> Unit,
    onDownFromHeader: () -> Boolean,
    onUpFromStatusCard: () -> Boolean,
    onFocused: () -> Unit,
) {
    val headerChips = networkHeaderChips(binding)
    headerChips.forEach { chip ->
        if (chip.contentDescription != null) TooltipCompat.setTooltipText(chip, chip.contentDescription)
        chip.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val visibleChips = headerChips.filter { it.isVisible }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (chip === visibleChips.firstOrNull()) {
                        onLeftFromHeader()
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (chip === visibleChips.lastOrNull() && visibleChips.size > 1) {
                        visibleChips.first().requestFocus()
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> onDownFromHeader()
                else -> false
            }
        }
    }
    binding.shellNetworkStatusPrimaryBtn.setOnKeyListener { _, keyCode, event ->
        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onLeftToRail()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> onUpFromStatusCard()
            else -> false
        }
    }
    binding.shellNetworkStatusSecondaryBtn.setOnKeyListener { _, keyCode, event ->
        event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP && onUpFromStatusCard()
    }
    (headerChips + listOf(binding.shellNetworkStatusPrimaryBtn, binding.shellNetworkStatusSecondaryBtn))
        .forEach { chip ->
            chip.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) onFocused()
                updateNetworkActionLabel(binding)
            }
        }
}
