package app.mpvnova.player

import android.content.Context
import android.content.res.ColorStateList
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.network.DiscoveredLanServer
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkRepository
import app.mpvnova.player.network.NetworkServer
import java.text.DateFormat as JavaDateFormat
import java.util.Date

internal sealed interface NetworkListRow {
    val stableKey: String

    data class SavedServer(val server: NetworkServer) : NetworkListRow {
        override val stableKey: String = "S:${server.id}"
    }

    data class DiscoveredServer(val discovered: DiscoveredLanServer) : NetworkListRow {
        override val stableKey: String = "D:${discovered.stableKey}"
    }

    data class RemoteEntry(
        val entry: NetworkEntry,
        val watchedStatus: WatchedStatus? = null,
        val formattedMeta: String = "",
    ) : NetworkListRow {
        override val stableKey: String = "E:${entry.isDirectory}:${entry.path}"
    }
}

internal interface NetworkListCallbacks {
    fun onOpenSavedServer(server: NetworkServer)
    fun onEditSavedServer(server: NetworkServer)
    fun onDeleteSavedServer(server: NetworkServer)
    fun onAddDiscoveredServer(discovered: DiscoveredLanServer)
    fun onOpenRemoteEntry(entry: NetworkEntry)
    fun onLongClickRemoteEntry(entry: NetworkEntry) = Unit
    fun onLeftFromRow()
    fun onUpFromFirstRow(): Boolean
    fun onRightFromEntry(entry: NetworkEntry): Boolean
    fun onRowFocused()
}

internal class ShellNetworkListAdapter(
    private val callbacks: NetworkListCallbacks,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var rows: List<NetworkListRow> = emptyList()
    private var cachedAccentTint: ColorStateList? = null
    private var cachedDimTint: ColorStateList? = null
    private var cachedAccentColor: Int = 0
    private var cachedDimColor: Int = 0
    private var cachedDateFormat: JavaDateFormat? = null
    private var themeCached: Boolean = false

    private fun ensureThemeCache(ctx: Context) {
        if (themeCached) return
        cachedAccentColor = resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
        cachedDimColor = resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
        cachedAccentTint = ColorStateList.valueOf(cachedAccentColor)
        cachedDimTint = ColorStateList.valueOf(cachedDimColor)
        cachedDateFormat = DateFormat.getMediumDateFormat(ctx)
        themeCached = true
    }

    fun submit(nextRows: List<NetworkListRow>) {
        if (rows == nextRows) return
        val oldCount = rows.size
        rows = nextRows
        val newCount = rows.size
        val changedCount = minOf(oldCount, newCount)
        if (changedCount > 0) {
            notifyItemRangeChanged(0, changedCount)
        }
        if (newCount > oldCount) {
            notifyItemRangeInserted(oldCount, newCount - oldCount)
        } else if (oldCount > newCount) {
            notifyItemRangeRemoved(newCount, oldCount - newCount)
        }
    }

    override fun getItemCount(): Int = rows.size

    fun indexOfRemotePath(path: String): Int =
        rows.indexOfFirst { row -> row is NetworkListRow.RemoteEntry && row.entry.path == path }

    fun formatEntryMeta(ctx: Context, entry: NetworkEntry): String {
        ensureThemeCache(ctx)
        val sizeOrShare = when {
            entry.isShareRoot -> ctx.getString(R.string.network_share_badge)
            !entry.isDirectory && entry.sizeBytes >= 0L -> Formatter.formatShortFileSize(ctx, entry.sizeBytes)
            else -> ""
        }
        val dateText = if (entry.modifiedAtMs > 0L) {
            cachedDateFormat?.format(Date(entry.modifiedAtMs)).orEmpty()
        } else {
            ""
        }
        return when {
            sizeOrShare.isNotEmpty() && dateText.isNotEmpty() -> "$sizeOrShare  •  $dateText"
            sizeOrShare.isNotEmpty() -> sizeOrShare
            else -> dateText
        }
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is NetworkListRow.SavedServer,
        is NetworkListRow.DiscoveredServer,
        -> VIEW_TYPE_SERVER
        is NetworkListRow.RemoteEntry -> VIEW_TYPE_ENTRY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_SERVER -> ServerViewHolder(
                inflater.inflate(R.layout.shell_item_network_server, parent, false),
            )
            else -> EntryViewHolder(
                inflater.inflate(R.layout.shell_item_network_entry, parent, false),
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is NetworkListRow.SavedServer -> (holder as ServerViewHolder).bindSaved(row.server)
            is NetworkListRow.DiscoveredServer -> (holder as ServerViewHolder).bindDiscovered(row.discovered)
            is NetworkListRow.RemoteEntry ->
                (holder as EntryViewHolder).bind(row.entry, row.watchedStatus, row.formattedMeta)
        }
    }

    private inner class ServerViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val primary: View = view.findViewById(R.id.networkServerPrimary)
        private val badge: TextView = view.findViewById(R.id.networkServerBadge)
        private val title: TextView = view.findViewById(R.id.networkServerTitle)
        private val subtitle: TextView = view.findViewById(R.id.networkServerSubtitle)
        private val editBtn: ImageButton = view.findViewById(R.id.networkServerEditBtn)
        private val deleteBtn: ImageButton = view.findViewById(R.id.networkServerDeleteBtn)
        private var boundSaved: NetworkServer? = null
        private var boundDiscovered: DiscoveredLanServer? = null

        init {
            val focusListener = View.OnFocusChangeListener { _, hasFocus ->
                if (hasFocus) callbacks.onRowFocused()
            }
            primary.onFocusChangeListener = focusListener
            editBtn.onFocusChangeListener = focusListener
            deleteBtn.onFocusChangeListener = focusListener
            primary.setOnClickListener {
                boundSaved?.let(callbacks::onOpenSavedServer)
                    ?: boundDiscovered?.let(callbacks::onAddDiscoveredServer)
            }
            primary.setOnLongClickListener {
                val saved = boundSaved ?: return@setOnLongClickListener false
                callbacks.onEditSavedServer(saved)
                true
            }
            editBtn.setOnClickListener { boundSaved?.let(callbacks::onEditSavedServer) }
            deleteBtn.setOnClickListener { boundSaved?.let(callbacks::onDeleteSavedServer) }
            primary.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        callbacks.onLeftFromRow()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> bindingAdapterPosition == 0 && callbacks.onUpFromFirstRow()
                    else -> false
                }
            }
            val upListener = View.OnKeyListener { _, keyCode, event ->
                event.action == KeyEvent.ACTION_DOWN &&
                    keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                    bindingAdapterPosition == 0 &&
                    callbacks.onUpFromFirstRow()
            }
            editBtn.setOnKeyListener(upListener)
            deleteBtn.setOnKeyListener(upListener)
        }

        fun bindSaved(server: NetworkServer) {
            ensureThemeCache(itemView.context)
            boundSaved = server
            boundDiscovered = null
            badge.text = server.protocol.badgeLabel
            badge.setTextColor(cachedAccentColor)
            title.text = server.displayTitle()
            subtitle.text = server.subtitleSummary()
            editBtn.isVisible = true
            deleteBtn.isVisible = true
        }

        fun bindDiscovered(discovered: DiscoveredLanServer) {
            val ctx = itemView.context
            ensureThemeCache(ctx)
            boundSaved = null
            boundDiscovered = discovered
            badge.text = ctx.getString(R.string.network_discovered_badge)
            badge.setTextColor(cachedDimColor)
            title.text = discovered.serviceName
            subtitle.text = ctx.getString(
                R.string.network_discovered_subtitle,
                discovered.protocol.badgeLabel,
                discovered.host,
                discovered.port,
            )
            editBtn.isVisible = false
            deleteBtn.isVisible = false
        }
    }

    private inner class EntryViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val row: View = view.findViewById(R.id.networkEntryRow)
        private val icon: ImageView = view.findViewById(R.id.networkEntryIcon)
        private val name: TextView = view.findViewById(R.id.networkEntryName)
        private val meta: TextView = view.findViewById(R.id.networkEntryMeta)
        private val progressBar: ProgressBar = view.findViewById(R.id.networkEntryProgress)
        private val watchedBadge: ImageView = view.findViewById(R.id.networkEntryWatchedBadge)
        private var boundIconRes: Int = 0
        private var boundAccent: Boolean? = null
        private var boundWatchedTintApplied: Boolean = false
        private var boundEntry: NetworkEntry? = null

        init {
            row.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) callbacks.onRowFocused()
            }
            row.setOnClickListener { boundEntry?.let(callbacks::onOpenRemoteEntry) }
            row.setOnLongClickListener {
                val entry = boundEntry ?: return@setOnLongClickListener false
                if (!entry.isDirectory && !NetworkRepository.isPlayableMediaEntry(entry)) {
                    return@setOnLongClickListener false
                }
                callbacks.onLongClickRemoteEntry(entry)
                true
            }
            row.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        callbacks.onLeftFromRow()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> bindingAdapterPosition == 0 && callbacks.onUpFromFirstRow()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> boundEntry?.let(callbacks::onRightFromEntry) ?: false
                    else -> false
                }
            }
        }

        fun bind(entry: NetworkEntry, watchedStatus: WatchedStatus?, preformattedMeta: String) {
            val ctx = itemView.context
            ensureThemeCache(ctx)
            boundEntry = entry
            val ext = entry.extensionLower()
            val iconRes = when {
                entry.isDirectory -> R.drawable.ic_folder_white_48dp
                ext in Utils.VIDEO_EXTENSIONS -> R.drawable.round_play_arrow_24
                ext in Utils.AUDIO_EXTENSIONS -> R.drawable.ic_audiotrack_black_24dp
                ext in SUBTITLE_ICON_EXTS -> R.drawable.ic_subtitles_black_24dp
                else -> R.drawable.ic_file_open_48dp
            }
            if (iconRes != boundIconRes) {
                icon.setImageResource(iconRes)
                boundIconRes = iconRes
            }
            val useAccent = entry.isDirectory || ext in Utils.MEDIA_EXTENSIONS
            if (useAccent != boundAccent) {
                icon.imageTintList = if (useAccent) cachedAccentTint else cachedDimTint
                boundAccent = useAccent
            }
            name.text = entry.name

            val metaText = preformattedMeta.ifEmpty { formatEntryMeta(ctx, entry) }
            meta.isVisible = metaText.isNotEmpty()
            if (metaText.isNotEmpty()) meta.text = metaText
            bindWatchIndicator(entry, watchedStatus)
        }

        private fun bindWatchIndicator(entry: NetworkEntry, watchedStatus: WatchedStatus?) {
            if (entry.isDirectory || watchedStatus == null) {
                progressBar.isVisible = false
                watchedBadge.isVisible = false
                return
            }
            if (!boundWatchedTintApplied) {
                watchedBadge.imageTintList = cachedAccentTint
                boundWatchedTintApplied = true
            }
            when {
                watchedStatus.isWatched() -> {
                    watchedBadge.isVisible = true
                    progressBar.isVisible = false
                }
                watchedStatus.isInProgress() -> {
                    watchedBadge.isVisible = false
                    progressBar.progress = watchedStatus.progressPercent()
                    progressBar.isVisible = true
                }
                else -> {
                    watchedBadge.isVisible = false
                    progressBar.isVisible = false
                }
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_SERVER = 0
        private const val VIEW_TYPE_ENTRY = 1
        private val SUBTITLE_ICON_EXTS = setOf("srt", "ass", "ssa", "vtt", "sub", "idx", "sup")
    }
}
