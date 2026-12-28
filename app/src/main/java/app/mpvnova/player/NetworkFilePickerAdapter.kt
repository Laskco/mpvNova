package app.mpvnova.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.network.NETWORK_SUBTITLE_EXTENSIONS
import app.mpvnova.player.network.NetworkEntry
import app.mpvnova.player.network.NetworkServer
import java.text.DateFormat as JavaDateFormat
import java.util.Date

internal sealed interface NetworkPickerRow {
    data class ServerRow(val server: NetworkServer) : NetworkPickerRow
    data class EntryRow(val entry: NetworkEntry, val meta: String) : NetworkPickerRow
}

internal class NetworkFilePickerAdapter(
    private val onServerClick: (NetworkServer) -> Unit,
    private val onEntryClick: (NetworkEntry) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<NetworkPickerRow> = emptyList()
    private var cachedAccentTint: ColorStateList? = null
    private var cachedDimTint: ColorStateList? = null
    private var cachedDateFormat: JavaDateFormat? = null
    private var themeCached = false

    @SuppressLint("NotifyDataSetChanged")
    fun submit(nextRows: List<NetworkPickerRow>) {
        if (rows == nextRows) return
        val oldType = rows.firstOrNull()?.let { it::class }
        val newType = nextRows.firstOrNull()?.let { it::class }
        if (oldType != null && newType != null && oldType != newType) {
            rows = nextRows
            notifyDataSetChanged()
            return
        }
        val oldCount = rows.size
        rows = nextRows
        val newCount = rows.size
        val changed = minOf(oldCount, newCount)
        if (changed > 0) notifyItemRangeChanged(0, changed)
        if (newCount > oldCount) {
            notifyItemRangeInserted(oldCount, newCount - oldCount)
        } else if (oldCount > newCount) {
            notifyItemRangeRemoved(newCount, oldCount - newCount)
        }
    }

    fun indexOfEntryPath(path: String): Int =
        rows.indexOfFirst { row -> row is NetworkPickerRow.EntryRow && row.entry.path == path }

    fun indexOfServerId(serverId: String): Int =
        rows.indexOfFirst { row -> row is NetworkPickerRow.ServerRow && row.server.id == serverId }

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

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is NetworkPickerRow.ServerRow -> VIEW_TYPE_SERVER
        is NetworkPickerRow.EntryRow -> VIEW_TYPE_ENTRY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val view = when (viewType) {
            VIEW_TYPE_SERVER -> inflater.inflate(R.layout.shell_item_network_server, parent, false)
            else -> inflater.inflate(R.layout.shell_item_network_entry, parent, false)
        }
        UiFont.applyToViewTree(view)
        AppearanceTheme.applyTextPaletteToViewTree(view)
        return when (viewType) {
            VIEW_TYPE_SERVER -> ServerViewHolder(view)
            else -> EntryViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is NetworkPickerRow.ServerRow -> (holder as ServerViewHolder).bind(row.server)
            is NetworkPickerRow.EntryRow -> (holder as EntryViewHolder).bind(row.entry, row.meta)
        }
    }

    private fun ensureThemeCache(ctx: Context) {
        if (themeCached) return
        val accent = resolveAttrOrColor(ctx, R.attr.mpvAccentHot, R.color.tv_purple_hot)
        val dim = resolveAttrOrColor(ctx, R.attr.mpvTextDim, R.color.tv_text_dim)
        cachedAccentTint = ColorStateList.valueOf(accent)
        cachedDimTint = ColorStateList.valueOf(dim)
        cachedDateFormat = DateFormat.getMediumDateFormat(ctx)
        themeCached = true
    }

    private inner class ServerViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val primary: View = view.findViewById(R.id.networkServerPrimary)
        private val badge: TextView = view.findViewById(R.id.networkServerBadge)
        private val title: TextView = view.findViewById(R.id.networkServerTitle)
        private val subtitle: TextView = view.findViewById(R.id.networkServerSubtitle)
        private var bound: NetworkServer? = null

        init {
            view.findViewById<ImageButton>(R.id.networkServerEditBtn).isVisible = false
            view.findViewById<ImageButton>(R.id.networkServerDeleteBtn).isVisible = false
            primary.setOnClickListener { bound?.let(onServerClick) }
        }

        fun bind(server: NetworkServer) {
            bound = server
            badge.text = server.protocol.badgeLabel
            title.text = server.displayTitle()
            subtitle.text = server.subtitleSummary()
        }
    }

    private inner class EntryViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.networkEntryIcon)
        private val name: TextView = view.findViewById(R.id.networkEntryName)
        private val meta: TextView = view.findViewById(R.id.networkEntryMeta)
        private var bound: NetworkEntry? = null

        init {
            view.setOnClickListener { bound?.let(onEntryClick) }
        }

        fun bind(entry: NetworkEntry, formattedMeta: String) {
            bound = entry
            ensureThemeCache(itemView.context)
            val ext = entry.extensionLower()
            val iconRes = when {
                entry.isDirectory -> R.drawable.ic_network_folder
                ext in NETWORK_SUBTITLE_EXTENSIONS -> R.drawable.ic_media_subtitles
                ext in Utils.AUDIO_EXTENSIONS -> R.drawable.ic_media_audio
                ext in Utils.VIDEO_EXTENSIONS -> R.drawable.ic_media_video
                else -> R.drawable.ic_media_file
            }
            icon.setImageResource(iconRes)
            icon.imageTintList = if (entry.isDirectory || ext in NETWORK_SUBTITLE_EXTENSIONS ||
                ext in Utils.AUDIO_EXTENSIONS
            ) {
                cachedAccentTint
            } else {
                cachedDimTint
            }
            name.text = entry.name
            meta.isVisible = formattedMeta.isNotEmpty()
            meta.text = formattedMeta
        }
    }

    private companion object {
        const val VIEW_TYPE_SERVER = 0
        const val VIEW_TYPE_ENTRY = 1
    }
}
