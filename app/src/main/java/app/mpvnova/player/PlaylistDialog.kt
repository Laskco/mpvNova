package app.mpvnova.player

import android.net.Uri
import android.util.Log
import android.util.SparseArray
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.DialogPlaylistBinding
import app.mpvnova.player.network.NetworkStreamProxy

internal class PlaylistDialog(private val player: MPVView) {
    private lateinit var binding: DialogPlaylistBinding

    private var playlist = listOf<MPVView.PlaylistItem>()
    private val resolvedNames = SparseArray<String>()
    private var selectedIndex = -1
    private var refreshGeneration = 0

    interface Listeners {
        fun pickFile()
        fun openUrl()
        fun onItemPicked(item: MPVView.PlaylistItem)
    }

    var listeners: Listeners? = null
    var onCancelClick: (() -> Unit)? = null

    fun preinflate(layoutInflater: LayoutInflater, prewarmRowCount: Int = 0) {
        ensureBinding(layoutInflater)
        if (prewarmRowCount > 0) {
            seedRecycledViewPool(
                recyclerView = binding.list,
                viewType = 0,
                targetCount = prewarmRowCount,
                maxPoolSize = PLAYLIST_LIST_VIEW_CACHE_SIZE,
            )
        }
    }

    private fun ensureBinding(layoutInflater: LayoutInflater): Boolean {
        val firstBuild = !::binding.isInitialized
        if (firstBuild) {
            binding = DialogPlaylistBinding.inflate(layoutInflater)
            binding.list.itemAnimator = null
            binding.list.setItemViewCacheSize(PLAYLIST_LIST_VIEW_CACHE_SIZE)
            binding.list.adapter = CustomAdapter(this)
            binding.list.setHasFixedSize(true)
            TvScrollbars.bind(binding.list, binding.playlistScrollbarThumb)

            binding.fileBtn.setOnClickListener { listeners?.pickFile() }
            binding.urlBtn.setOnClickListener { listeners?.openUrl() }
            binding.cancelBtn.setOnClickListener { onCancelClick?.invoke() }

            binding.shuffleBtn.setOnClickListener {
                if (playlist.size > 1) {
                    player.changeShuffle(true)
                    refresh()
                }
            }
            binding.repeatBtn.setOnClickListener {
                player.cycleRepeat()
                refreshRepeatButton()
            }
            handleInsetsAsPadding(binding.root)
        }
        return firstBuild
    }

    fun buildView(layoutInflater: LayoutInflater): View {
        if (!ensureBinding(layoutInflater)) {
            binding.root.detachFromParent()
        }

        refresh()
        focusInitialItem()
        return binding.root
    }

    private fun focusInitialItem() {
        val selectedPos = playlist.indexOfFirst { it.index == selectedIndex }
        val focusPosition = when {
            selectedPos >= 0 -> selectedPos
            playlist.isNotEmpty() -> 0
            else -> {
                binding.fileBtn.post { binding.fileBtn.requestFocus() }
                return
            }
        }
        binding.list.post {
            binding.list.findViewHolderForAdapterPosition(focusPosition)
                ?.itemView
                ?.requestFocus()
                ?: binding.fileBtn.requestFocus()
        }
    }

    fun refresh() {
        selectedIndex = mpvGetPropertyInt("playlist-pos") ?: -1
        val oldCount = playlist.size
        playlist = player.loadPlaylist()
        resolvedNames.clear()
        val generation = ++refreshGeneration
        Log.v(TAG, "PlaylistDialog: loaded ${playlist.size} items")
        binding.playlistCountText.setTextIfChanged(currentPlaylistCountText())
        binding.list.adapter?.notifyRangeRefresh(oldCount, playlist.size)
        playlist.indexOfFirst { it.index == selectedIndex }
            .takeIf { it >= 0 }
            ?.let(binding.list::scrollToPosition)
        TvScrollbars.revealAfterLayout(binding.list, binding.playlistScrollbarThumb)

        binding.list.post {
            binding.root.requestLayout()
        }

        val context = binding.root.context
        WatchedStatusStore.ensureLoadedAsync(context, forceReload = true) {
            if (refreshGeneration == generation && playlist.isNotEmpty()) {
                binding.list.adapter?.notifyItemRangeChanged(0, playlist.size)
            }
        }

        val accent = AppearanceTheme.resolveColor(
            context,
            R.attr.mpvAccentHot,
            ContextCompat.getColor(context, R.color.accent),
        )
        val normal = ContextCompat.getColor(context, R.color.tv_text)
        val disabled = ContextCompat.getColor(context, R.color.tv_text_dim)
        val shuffleState = player.getShuffle()
        binding.shuffleBtn.apply {
            isEnabled = true
            isSelected = shuffleState
            alpha = if (playlist.size > 1) 1f else UNAVAILABLE_ACTION_ALPHA
            setImageTintColorIfChanged(
                when {
                    shuffleState -> accent
                    playlist.size > 1 -> normal
                    else -> disabled
                },
            )
        }
        refreshRepeatButton(accent, normal)
    }

    private fun currentPlaylistCountText(): String {
        val selectedPos = playlist.indexOfFirst { it.index == selectedIndex }
        return if (selectedPos >= 0) {
            "#${selectedPos + 1} / ${playlist.size}"
        } else {
            playlist.size.toString()
        }
    }

    private fun refreshRepeatButton(
        accent: Int = AppearanceTheme.resolveColor(
            binding.root.context,
            R.attr.mpvAccentHot,
            ContextCompat.getColor(binding.root.context, R.color.accent),
        ),
        normal: Int = ContextCompat.getColor(binding.root.context, R.color.tv_text),
    ) {
        val repeatState = player.getRepeat()
        binding.repeatBtn.apply {
            isSelected = repeatState > 0
            setImageTintColorIfChanged(if (repeatState > 0) accent else normal)
            setImageResource(if (repeatState == 2) R.drawable.ic_repeat_one_24dp else R.drawable.ic_repeat_24dp)
        }
    }

    private fun clickItem(position: Int) {
        val item = playlist.getOrNull(position) ?: return
        listeners?.onItemPicked(item)
    }

    private fun resolvedFilename(item: MPVView.PlaylistItem): String =
        resolvedNames[item.index] ?: resolveDisplayName(item.filename).also {
            resolvedNames.put(item.index, it)
        }

    private fun resolveDisplayName(filename: String): String {
        val proxyName = NetworkStreamProxy.lookupMetadataForProxyUrl(filename)?.fileName
            ?.takeIf { it.isNotBlank() }
        val contentName = if (proxyName == null && filename.startsWith("content://", ignoreCase = true)) {
            runCatching { Uri.parse(filename).lastPathSegment }.getOrNull()
                ?.substringAfterLast(':')
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        return proxyName ?: contentName ?: Utils.fileBasename(filename)
    }

    class CustomAdapter(private val parent: PlaylistDialog) :
        RecyclerView.Adapter<CustomAdapter.ViewHolder>() {

        class ViewHolder(private val parent: PlaylistDialog, view: View) :
            RecyclerView.ViewHolder(view) {
            private val numberView: TextView = view.findViewById(R.id.playlistNumberText)
            private val textView: TextView = view.findViewById(android.R.id.text1)
            private val subtitleView: TextView = view.findViewById(R.id.subtitleText)
            private val progressBar: ProgressBar = view.findViewById(R.id.playlistWatchProgress)
            private val playingBadge: TextView = view.findViewById(R.id.playlistPlayingBadge)
            private val watchedBadge: ImageView = view.findViewById(R.id.playlistWatchedBadge)

            init {
                view.setOnClickListener {
                    val position = bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) {
                        parent.clickItem(position)
                    }
                }
            }

            fun bind(item: MPVView.PlaylistItem, selected: Boolean) {
                val filename = parent.resolvedFilename(item)
                val title = item.title?.takeIf { it.isNotBlank() } ?: filename
                numberView.setTextIfChanged(
                    itemView.context.getString(R.string.chapter_number_format, item.index + 1),
                )
                textView.setTextIfChanged(title)
                if (itemView.isActivated != selected) itemView.isActivated = selected
                UiFont.applyWeight(textView, bold = selected)

                val subtitle = if (!item.title.isNullOrBlank() && item.title != filename) filename else ""
                subtitleView.setTextIfChanged(subtitle)
                subtitleView.setVisibilityIfChanged(if (subtitle.isEmpty()) View.GONE else View.VISIBLE)

                playingBadge.setVisibilityIfChanged(if (selected) View.VISIBLE else View.GONE)

                val watchedStatus = if (selected) null else WatchedStatusStore.lookupPlaybackTarget(item.filename)
                if (watchedStatus != null && watchedStatus.isWatched()) {
                    watchedBadge.setVisibilityIfChanged(View.VISIBLE)
                    progressBar.setVisibilityIfChanged(View.GONE)
                } else if (watchedStatus != null && watchedStatus.isInProgress()) {
                    watchedBadge.setVisibilityIfChanged(View.GONE)
                    progressBar.progress = watchedStatus.progressPercent()
                    progressBar.setVisibilityIfChanged(View.VISIBLE)
                } else {
                    watchedBadge.setVisibilityIfChanged(View.GONE)
                    progressBar.setVisibilityIfChanged(View.GONE)
                }
            }
        }

        override fun onCreateViewHolder(viewGroup: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(viewGroup.context)
                .inflate(R.layout.dialog_playlist_item, viewGroup, false)
            return ViewHolder(parent, view)
        }

        override fun onBindViewHolder(viewHolder: ViewHolder, position: Int) {
            val item = parent.playlist[position]
            viewHolder.bind(item, item.index == parent.selectedIndex)
        }

        override fun getItemCount() = parent.playlist.size
    }

    companion object {
        private const val TAG = "mpv"
        private const val UNAVAILABLE_ACTION_ALPHA = 0.55f
        private const val PLAYLIST_LIST_VIEW_CACHE_SIZE = 10
    }
}
