package app.mpvnova.player

import android.content.res.ColorStateList
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.network.DiscoveredLanServer
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkServer
import java.util.Date

internal sealed interface NetworkListRow {
    val stableKey: String

    data class SavedServer(val server: NetworkServer) : NetworkListRow {
        override val stableKey: String = "S:${server.id}"
    }

    data class DiscoveredServer(val discovered: DiscoveredLanServer) : NetworkListRow {
        override val stableKey: String = "D:${discovered.stableKey}"
    }

    data class RemoteEntry(val entry: NetworkEntry) : NetworkListRow {
        override val stableKey: String = "E:${entry.isDirectory}:${entry.path}"
    }
}

internal interface NetworkListCallbacks {
    fun onOpenSavedServer(server: NetworkServer)
    fun onEditSavedServer(server: NetworkServer)
    fun onDeleteSavedServer(server: NetworkServer)
    fun onAddDiscoveredServer(discovered: DiscoveredLanServer)
    fun onOpenRemoteEntry(entry: NetworkEntry)
    fun onLeftFromRow()
    fun onUpFromFirstRow(): Boolean
    fun onRowFocused()
}

internal class ShellNetworkListAdapter(
    private val callbacks: NetworkListCallbacks,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var rows: List<NetworkListRow> = emptyList()
    private var rowStableIds: LongArray = LongArray(0)
    private val idMap = HashMap<String, Long>()
    private var nextStableId = 1L

    init {
        setHasStableIds(true)
    }

    fun submit(nextRows: List<NetworkListRow>) {
        if (rows == nextRows) return
        rows = nextRows
        val seenThisPass = HashMap<String, Int>(nextRows.size)
        rowStableIds = LongArray(nextRows.size) { index ->
            val baseKey = nextRows[index].stableKey
            val occurrence = seenThisPass[baseKey] ?: 0
            seenThisPass[baseKey] = occurrence + 1
            val uniqueKey = if (occurrence == 0) baseKey else "$baseKey#$occurrence"
            idMap.getOrPut(uniqueKey) { nextStableId++ }
        }
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long = rowStableIds[position]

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
            is NetworkListRow.RemoteEntry -> (holder as EntryViewHolder).bind(row.entry)
        }
    }

    private inner class ServerViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val primary: View = view.findViewById(R.id.networkServerPrimary)
        private val badge: TextView = view.findViewById(R.id.networkServerBadge)
        private val title: TextView = view.findViewById(R.id.networkServerTitle)
        private val subtitle: TextView = view.findViewById(R.id.networkServerSubtitle)
        private val editBtn: ImageButton = view.findViewById(R.id.networkServerEditBtn)
        private val deleteBtn: ImageButton = view.findViewById(R.id.networkServerDeleteBtn)

        init {
            applyShellTextTreatment(view)
            primary.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) callbacks.onRowFocused()
            }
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
            editBtn.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) callbacks.onRowFocused()
            }
            deleteBtn.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) callbacks.onRowFocused()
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
            val ctx = itemView.context
            badge.text = server.protocol.badgeLabel
            badge.setTextColor(resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot))
            title.text = server.displayTitle()
            subtitle.text = server.subtitleSummary()
            editBtn.isVisible = true
            deleteBtn.isVisible = true
            primary.setOnClickListener { callbacks.onOpenSavedServer(server) }
            primary.setOnLongClickListener {
                callbacks.onEditSavedServer(server)
                true
            }
            editBtn.setOnClickListener { callbacks.onEditSavedServer(server) }
            deleteBtn.setOnClickListener { callbacks.onDeleteSavedServer(server) }
        }

        fun bindDiscovered(discovered: DiscoveredLanServer) {
            val ctx = itemView.context
            badge.text = ctx.getString(R.string.network_discovered_badge)
            badge.setTextColor(resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim))
            title.text = discovered.serviceName
            subtitle.text = ctx.getString(
                R.string.network_discovered_subtitle,
                discovered.protocol.badgeLabel,
                discovered.host,
                discovered.port,
            )
            editBtn.isVisible = false
            deleteBtn.isVisible = false
            editBtn.setOnClickListener(null)
            deleteBtn.setOnClickListener(null)
            primary.setOnClickListener { callbacks.onAddDiscoveredServer(discovered) }
            primary.setOnLongClickListener(null)
        }
    }

    private inner class EntryViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val row: View = view.findViewById(R.id.networkEntryRow)
        private val icon: ImageView = view.findViewById(R.id.networkEntryIcon)
        private val name: TextView = view.findViewById(R.id.networkEntryName)
        private val meta: TextView = view.findViewById(R.id.networkEntryMeta)

        init {
            applyShellTextTreatment(view)
            row.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) callbacks.onRowFocused()
            }
            row.setOnKeyListener { _, keyCode, event ->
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
        }

        fun bind(entry: NetworkEntry) {
            val ctx = itemView.context
            val ext = entry.extensionLower()
            val iconRes = when {
                entry.isDirectory -> R.drawable.ic_folder_white_48dp
                ext in Utils.VIDEO_EXTENSIONS -> R.drawable.round_play_arrow_24
                ext in Utils.AUDIO_EXTENSIONS -> R.drawable.ic_audiotrack_black_24dp
                ext in SUBTITLE_ICON_EXTS -> R.drawable.ic_subtitles_black_24dp
                else -> R.drawable.ic_file_open_48dp
            }
            val tintColor = if (entry.isDirectory || ext in Utils.MEDIA_EXTENSIONS) {
                resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
            } else {
                resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
            }
            icon.setImageResource(iconRes)
            icon.imageTintList = ColorStateList.valueOf(tintColor)
            name.text = entry.name

            val metaParts = buildList {
                if (entry.isShareRoot) {
                    add(ctx.getString(R.string.network_share_badge))
                } else if (!entry.isDirectory && entry.sizeBytes >= 0L) {
                    add(Formatter.formatShortFileSize(ctx, entry.sizeBytes))
                }
                if (entry.modifiedAtMs > 0L) {
                    add(DateFormat.getMediumDateFormat(ctx).format(Date(entry.modifiedAtMs)))
                }
            }
            meta.isVisible = metaParts.isNotEmpty()
            meta.text = metaParts.joinToString("  •  ")
            row.setOnClickListener { callbacks.onOpenRemoteEntry(entry) }
        }
    }

    companion object {
        private const val VIEW_TYPE_SERVER = 0
        private const val VIEW_TYPE_ENTRY = 1
        private val SUBTITLE_ICON_EXTS = setOf("srt", "ass", "ssa", "vtt", "sub", "idx", "sup")
    }
}
