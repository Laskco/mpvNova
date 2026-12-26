package app.mpvnova.player

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import androidx.appcompat.widget.TooltipCompat
import app.mpvnova.player.databinding.ShellPaneNetworkBinding
import app.mpvnova.player.network.DiscoveredLanServer
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkModels
import app.mpvnova.player.network.NetworkProtocol
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer

private const val FULL_H_PAD_DP = 24
private const val FULL_TOP_PAD_DP = 22
private const val FULL_BOT_PAD_DP = 18
private const val COMPACT_H_PAD_DP = 12
private const val COMPACT_V_PAD_DP = 12
private const val COMPACT_CONTROLS_TOP_DP = 6
private const val BROWSER_BOTTOM_PAD_DP = 8
private const val FULL_CONTROLS_START_DP = 16
private const val SERVER_BODY_TOP_MARGIN_DP = 16
private const val PINNED_BODY_TOP_MARGIN_DP = 8
private const val BROWSER_BODY_TOP_MARGIN_DP = 6
private const val NETWORK_TITLE_MIN_WIDTH_DP = 180

internal data class NetworkPaneRenderState(
    val activeServer: NetworkServer?,
    val currentPath: String,
    val folderLabels: Map<String, String>,
    val savedServers: List<NetworkServer>,
    val discoveredServers: List<DiscoveredLanServer>,
    val rawEntries: List<NetworkEntry>,
    val folderCounts: Map<String, Int>,
    val filterMode: StorageFilterMode,
    val sortMode: StorageSortMode,
    val searchQuery: String,
    val isLoading: Boolean,
    val showLoadingSpinner: Boolean,
    val lastError: String?,
    val isScanning: Boolean,
)

internal class NetworkPaneRenderActions(
    val onResetScrollbar: () -> Unit,
    val onAddServer: () -> Unit,
    val onToggleScan: () -> Unit,
    val onReload: (NetworkServer) -> Unit,
    val onEditServer: (NetworkServer) -> Unit,
    val onNavigateUp: () -> Unit,
    val onClearSearch: () -> Unit,
)

internal fun renderNetworkPane(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    val server = state.activeServer
    val browsing = server != null
    binding.shellNetworkItemCount.isVisible = browsing && !state.isLoading && state.lastError == null
    binding.shellNetworkAddBtn.isVisible = !browsing
    binding.shellNetworkScanBtn.isVisible = !browsing
    binding.shellNetworkReorderBtn.isVisible = !browsing && state.savedServers.size > 1
    val canGoUp = browsing && state.currentPath.isNotEmpty()
    binding.shellNetworkServersBtn.isVisible = browsing
    binding.shellNetworkUpBtn.isVisible = canGoUp
    binding.shellNetworkTitleGroup.isVisible = !browsing
    binding.shellNetworkLocation.isVisible = browsing
    binding.shellNetworkActionLabel.isVisible = browsing
    binding.shellNetworkSearchBtn.isVisible = browsing
    binding.shellNetworkSearchDivider.isVisible = canGoUp
    binding.shellNetworkSortBtn.isVisible = browsing
    binding.shellNetworkFilterBtn.isVisible = browsing
    binding.shellNetworkRefreshDivider.isVisible = browsing
    binding.shellNetworkRefreshBtn.isVisible = browsing
    if (server == null) {
        renderNetworkServerList(ctx, binding, adapter, state, actions)
    } else {
        renderNetworkBrowser(ctx, binding, adapter, server, state, actions)
    }
    val canJump = browsing && !state.isLoading && binding.shellNetworkList.isVisible && adapter.itemCount > 1
    binding.shellNetworkTopDivider.isVisible = canJump
    binding.shellNetworkTopBtn.isVisible = canJump
    binding.shellNetworkBottomBtn.isVisible = canJump
}

private fun renderNetworkServerList(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    val rows = buildServerListRows(state.savedServers, state.discoveredServers)
    binding.shellNetworkLoadingState.isVisible = false
    if (rows.isEmpty()) {
        val scanLabel = if (state.isScanning) R.string.network_scanning_lan else R.string.network_scan_lan
        adapter.submit(emptyList())
        actions.onResetScrollbar()
        bindNetworkStatusCard(
            binding,
            R.string.network_empty_title,
            ctx.getString(R.string.network_empty_body),
            R.string.network_add_server,
            actions.onAddServer,
            scanLabel,
            actions.onToggleScan,
        )
    } else {
        binding.shellNetworkStatusCard.isVisible = false
        binding.shellNetworkList.isVisible = true
        adapter.submit(rows)
    }
}

private fun networkItemCount(ctx: Context, count: Int): String =
    ctx.getString(if (count == 1) R.string.shell_recent_count_one else R.string.shell_recent_count_other, count)

private fun networkEntryDetails(
    ctx: Context,
    entry: NetworkEntry,
    meta: String,
    folderCounts: Map<String, Int>,
): String {
    if (!entry.isDirectory) return meta
    val size = folderCounts[NetworkModels.normalizeRelativePath(entry.path)] ?: return meta
    val items = networkItemCount(ctx, size)
    return if (meta.isBlank()) items else ctx.getString(R.string.network_folder_summary, items, meta)
}

private fun bindNetworkLocation(
    binding: ShellPaneNetworkBinding,
    server: NetworkServer,
    state: NetworkPaneRenderState,
) {
    val path = state.currentPath
    val opaque = server.protocol == NetworkProtocol.JELLYFIN || server.protocol == NetworkProtocol.DLNA
    val folder = state.folderLabels[path] ?: path.substringAfterLast('/').takeUnless { opaque }
    val title = folder?.takeIf { it.isNotBlank() } ?: server.displayTitle()
    val iconRes = if (path.isEmpty()) R.drawable.ic_network_server else R.drawable.ic_network_folder
    binding.shellNetworkLocationIcon.setImageResource(iconRes)
    if (binding.shellNetworkFolder.text.toString() != title) binding.shellNetworkFolder.text = title
}

private fun renderNetworkBrowser(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    server: NetworkServer,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    bindNetworkLocation(binding, server, state)
    if (state.isLoading) {
        if (state.showLoadingSpinner) {
            binding.shellNetworkList.isVisible = false
            actions.onResetScrollbar()
            binding.shellNetworkStatusCard.isVisible = false
            binding.shellNetworkLoadingState.isVisible = true
        }
        return
    }
    binding.shellNetworkLoadingState.isVisible = false
    val err = state.lastError
    if (err != null) {
        adapter.submit(emptyList())
        actions.onResetScrollbar()
        bindNetworkStatusCard(
            binding,
            R.string.network_error_title,
            err,
            R.string.network_retry,
            { actions.onReload(server) },
            R.string.network_edit_server,
            { actions.onEditServer(server) },
        )
        return
    }
    val sorted = NetworkRepository.filterAndSort(state.rawEntries, state.filterMode, state.sortMode)
    val visible = if (state.searchQuery.isEmpty()) {
        sorted
    } else {
        sorted.filter { it.name.contains(state.searchQuery, ignoreCase = true) }
    }
    binding.shellNetworkItemCount.text = networkItemCount(ctx, visible.size)
    if (visible.isEmpty()) {
        renderNetworkBrowserEmpty(ctx, binding, adapter, server, state, actions)
    } else {
        binding.shellNetworkStatusCard.isVisible = false
        binding.shellNetworkList.isVisible = true
        adapter.submit(
            visible.map { entry ->
                val status = resolveNetworkEntryWatchStatus(server, entry)
                val meta = adapter.formatEntryMeta(ctx, entry)
                val details = networkEntryDetails(ctx, entry, meta, state.folderCounts)
                NetworkListRow.RemoteEntry(entry, status, details)
            },
        )
    }
}

internal fun resolveNetworkEntryWatchStatus(server: NetworkServer, entry: NetworkEntry): WatchedStatus? {
    if (entry.isDirectory) return null
    val local = WatchedStatusStore.lookupNetworkFile(server.id, entry.path)
    if (local != null) return local
    return if (entry.played || entry.resumePositionMs > 0L) {
        WatchedStatus(
            positionMs = entry.resumePositionMs,
            durationMs = entry.durationMs,
            completed = entry.played,
            updatedAtMs = 0L,
        )
    } else {
        null
    }
}

private fun renderNetworkBrowserEmpty(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    adapter: ShellNetworkListAdapter,
    server: NetworkServer,
    state: NetworkPaneRenderState,
    actions: NetworkPaneRenderActions,
) {
    adapter.submit(emptyList())
    actions.onResetScrollbar()
    if (state.searchQuery.isNotEmpty()) {
        bindNetworkStatusCard(
            binding,
            R.string.shell_search_empty_title,
            ctx.getString(R.string.shell_search_empty_body, state.searchQuery),
            R.string.shell_search_clear,
            actions.onClearSearch,
            null,
            {},
        )
    } else {
        bindNetworkStatusCard(
            binding,
            R.string.network_folder_empty_title,
            ctx.getString(R.string.network_folder_empty_body),
            R.string.network_refresh,
            { actions.onReload(server) },
            if (state.currentPath.isNotEmpty()) R.string.network_folder_up else null,
            actions.onNavigateUp,
        )
    }
}

internal fun updateNetworkBodyTopMargin(
    ctx: Context,
    body: View,
    isServerList: Boolean,
    hasPins: Boolean,
) {
    val bodyMarginDp = when {
        !isServerList -> BROWSER_BODY_TOP_MARGIN_DP
        hasPins -> PINNED_BODY_TOP_MARGIN_DP
        else -> SERVER_BODY_TOP_MARGIN_DP
    }
    (body.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
        val px = bodyMarginDp.dpToPx(ctx)
        if (lp.topMargin != px) {
            lp.topMargin = px
            body.layoutParams = lp
        }
    }
}

private fun buildServerListRows(
    savedServers: List<NetworkServer>,
    discoveredServers: List<DiscoveredLanServer>,
): List<NetworkListRow> {
    val savedHostKeys = savedServers.map { "${it.protocol.wireValue}|${it.host}|${it.effectivePort()}" }.toSet()
    return buildList {
        savedServers.forEach { add(NetworkListRow.SavedServer(it)) }
        discoveredServers.filterNot { it.stableKey in savedHostKeys }
            .forEach { add(NetworkListRow.DiscoveredServer(it)) }
    }
}

internal fun applyNetworkScanChip(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    scanning: Boolean,
    isServerListVisible: Boolean,
) {
    val labelRes = if (scanning) R.string.network_scanning_lan else R.string.network_scan_lan
    binding.shellNetworkScanBtn.setText(labelRes)
    if (isServerListVisible && binding.shellNetworkStatusSecondaryBtn.isVisible) {
        binding.shellNetworkStatusSecondaryBtn.setText(labelRes)
    }
    val color = if (scanning) {
        resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
    } else {
        resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
    }
    binding.shellNetworkScanBtn.setTextColor(color)
    binding.shellNetworkScanBtn.isActivated = scanning
}

internal fun applyNetworkSortAndFilterChips(
    ctx: Context,
    binding: ShellPaneNetworkBinding,
    sortMode: StorageSortMode,
    filterMode: StorageFilterMode,
    searchQuery: String,
    searchBarOpen: Boolean,
) {
    val (value, label) = when (sortMode) {
        StorageSortMode.NAME_ASC -> R.string.network_sort_by_name to R.string.shell_sort_name
        StorageSortMode.DATE_DESC -> R.string.network_sort_by_date to R.string.shell_sort_date
        StorageSortMode.SIZE_DESC -> R.string.network_sort_by_size to R.string.shell_sort_size
    }
    binding.shellNetworkSortBtn.setText(value)
    binding.shellNetworkSortBtn.contentDescription = ctx.getString(label)
    binding.shellNetworkFilterBtn.setText(filterMode.labelRes())
    binding.shellNetworkFilterBtn.contentDescription =
        ctx.getString(R.string.network_filter_label, ctx.getString(filterMode.labelRes()))
    binding.shellNetworkFilterBtn.isActivated = filterMode != StorageFilterMode.ALL
    binding.shellNetworkSearchBtn.contentDescription = if (searchQuery.isNotEmpty()) {
        ctx.getString(R.string.shell_search_chip_active, searchQuery)
    } else {
        ctx.getString(R.string.shell_search_chip)
    }
    binding.shellNetworkSearchBtn.isActivated = searchBarOpen || searchQuery.isNotEmpty()
    listOf(binding.shellNetworkSortBtn, binding.shellNetworkFilterBtn, binding.shellNetworkSearchBtn).forEach {
        TooltipCompat.setTooltipText(it, it.contentDescription)
    }
    updateNetworkActionLabel(binding)
}

internal fun updateNetworkActionLabel(binding: ShellPaneNetworkBinding) {
    val focused = binding.shellNetworkControlsContainer.findFocus()
    binding.shellNetworkActionLabel.text = focused?.contentDescription
}

private fun bindNetworkStatusCard(
    binding: ShellPaneNetworkBinding,
    titleRes: Int,
    bodyText: String,
    primaryLabelRes: Int,
    onPrimary: () -> Unit,
    secondaryLabelRes: Int?,
    onSecondary: () -> Unit,
) {
    binding.shellNetworkList.isVisible = false
    binding.shellNetworkStatusCard.isVisible = true
    binding.shellNetworkStatusTitle.setText(titleRes)
    binding.shellNetworkStatusBody.text = bodyText
    binding.shellNetworkStatusPrimaryBtn.setText(primaryLabelRes)
    binding.shellNetworkStatusPrimaryBtn.setOnClickListener { onPrimary() }
    binding.shellNetworkStatusSecondaryBtn.isVisible = secondaryLabelRes != null
    if (secondaryLabelRes != null) {
        binding.shellNetworkStatusSecondaryBtn.setText(secondaryLabelRes)
        binding.shellNetworkStatusSecondaryBtn.setOnClickListener { onSecondary() }
    }
}

internal fun applyCompactNetworkLayout(
    ctx: Context,
    b: ShellPaneNetworkBinding,
    compact: Boolean,
    browsing: Boolean,
) {
    val hPad = (if (compact) COMPACT_H_PAD_DP else FULL_H_PAD_DP).dpToPx(ctx)
    val topPad = (if (compact || browsing) COMPACT_V_PAD_DP else FULL_TOP_PAD_DP).dpToPx(ctx)
    val botPad = when {
        browsing -> BROWSER_BOTTOM_PAD_DP
        compact -> COMPACT_V_PAD_DP
        else -> FULL_BOT_PAD_DP
    }.dpToPx(ctx)
    b.shellNetworkRoot.setPadding(hPad, topPad, hPad, botPad)
    val titleLp = b.shellNetworkTitleGroup.layoutParams as ConstraintLayout.LayoutParams
    val scrollLp = b.shellNetworkControlsScroll.layoutParams as ConstraintLayout.LayoutParams
    scrollLp.matchConstraintDefaultWidth = ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD
    scrollLp.topToTop = ConstraintLayout.LayoutParams.UNSET
    if (compact || browsing) {
        titleLp.matchConstraintMinWidth = 0
        titleLp.endToStart = ConstraintLayout.LayoutParams.UNSET
        titleLp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        titleLp.bottomToBottom = ConstraintLayout.LayoutParams.UNSET

        scrollLp.width = 0
        scrollLp.constrainedWidth = false
        scrollLp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        scrollLp.topToBottom = R.id.shellNetworkTitleGroup
        scrollLp.topMargin = if (browsing) 0 else COMPACT_CONTROLS_TOP_DP.dpToPx(ctx)
    } else {
        titleLp.matchConstraintMinWidth = NETWORK_TITLE_MIN_WIDTH_DP.dpToPx(ctx)
        titleLp.endToEnd = ConstraintLayout.LayoutParams.UNSET
        titleLp.endToStart = R.id.shellNetworkControlsScroll
        titleLp.bottomToBottom = R.id.shellNetworkControlsScroll

        scrollLp.width = ViewGroup.LayoutParams.WRAP_CONTENT
        scrollLp.constrainedWidth = true
        scrollLp.startToStart = ConstraintLayout.LayoutParams.UNSET
        scrollLp.topToBottom = ConstraintLayout.LayoutParams.UNSET
        scrollLp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        scrollLp.topMargin = 0
    }
    scrollLp.startToEnd = ConstraintLayout.LayoutParams.UNSET
    scrollLp.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
    scrollLp.marginStart = 0
    titleLp.marginEnd = if (compact || browsing) 0 else FULL_CONTROLS_START_DP.dpToPx(ctx)
    b.shellNetworkTitleGroup.layoutParams = titleLp
    b.shellNetworkControlsScroll.layoutParams = scrollLp
}
