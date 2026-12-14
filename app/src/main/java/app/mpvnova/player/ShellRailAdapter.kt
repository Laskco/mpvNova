package app.mpvnova.player

import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView

internal data class SettingsCategoryDescriptor(
    val category: SettingsCategory,
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    @param:DrawableRes val iconRes: Int,
)

internal object ShellSettingsCatalog {
    val entries: List<SettingsCategoryDescriptor> = listOf(
        SettingsCategoryDescriptor(
            SettingsCategory.APPEARANCE,
            R.string.pref_header_appearance,
            R.string.pref_header_appearance_summary,
            R.drawable.round_palette_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.GENERAL,
            R.string.pref_header_general,
            R.string.pref_header_general_summary,
            R.drawable.round_tune_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.VIDEO,
            R.string.pref_header_video,
            R.string.pref_header_video_summary,
            R.drawable.round_play_arrow_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.NETWORK,
            R.string.network_title,
            R.string.network_summary,
            R.drawable.round_link_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.PLAYER_UI,
            R.string.pref_header_ui,
            R.string.pref_header_ui_summary,
            R.drawable.round_video_settings_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.DEVELOPER,
            R.string.pref_header_developer,
            R.string.pref_header_developer_summary,
            R.drawable.round_code_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.ADVANCED,
            R.string.pref_header_advanced,
            R.string.pref_header_advanced_summary,
            R.drawable.round_settings_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.SUPPORT_DIAGNOSTICS,
            R.string.pref_header_support,
            R.string.pref_header_support_summary,
            R.drawable.round_help_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.APP_UPDATES,
            R.string.pref_check_updates_title,
            R.string.pref_check_updates_summary,
            R.drawable.round_update_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.RELEASE_NOTES_HISTORY,
            R.string.pref_release_history_title,
            R.string.pref_release_history_summary,
            R.drawable.round_history_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.SUPPORT_MPVNOVA,
            R.string.pref_support_mpvnova_title,
            R.string.pref_support_mpvnova_summary,
            R.drawable.round_favorite_24,
        ),
        SettingsCategoryDescriptor(
            SettingsCategory.ABOUT_MPVNOVA,
            R.string.pref_header_about_mpv,
            R.string.pref_header_about_mpv_summary,
            R.drawable.round_info_24,
        ),
    )

    fun descriptorFor(category: SettingsCategory): SettingsCategoryDescriptor =
        entries.first { it.category == category }
}

internal object ShellMainCatalog {
    data class MainDescriptor(
        val section: MainSection,
        @param:StringRes val titleRes: Int,
        @param:DrawableRes val iconRes: Int,
    )

    val entries: List<MainDescriptor> = listOf(
        MainDescriptor(MainSection.RECENT, R.string.shell_nav_recent, R.drawable.round_history_24),
        MainDescriptor(MainSection.STORAGE, R.string.shell_nav_storage, R.drawable.ic_sd_card_white_24dp),
        MainDescriptor(MainSection.NETWORK, R.string.shell_nav_network, R.drawable.ic_network_lan_24dp),
        MainDescriptor(MainSection.OPEN_FOLDER, R.string.shell_nav_open_folder, R.drawable.ic_folder_white_48dp),
        MainDescriptor(MainSection.OPEN_URL, R.string.shell_nav_open_url, R.drawable.round_link_24),
        MainDescriptor(MainSection.SETTINGS, R.string.shell_nav_settings, R.drawable.round_settings_24),
    )
}

internal sealed interface ShellRailRow {
    data class MainItem(val descriptor: ShellMainCatalog.MainDescriptor) : ShellRailRow
    data object Divider : ShellRailRow
}

internal interface ShellRailCallbacks {
    fun onMainFocused(section: MainSection)
    fun onMainClicked(section: MainSection)
    fun onMainLongClicked(section: MainSection): Boolean
    fun onRailDpadRight(section: MainSection)
    fun onRailDpadDownFromEnd(): Boolean
}

internal class ShellRailAdapter(
    private val callbacks: ShellRailCallbacks,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val rows: List<ShellRailRow> = buildList {
        ShellMainCatalog.entries.forEach { entry ->
            if (entry.section == MainSection.SETTINGS) add(ShellRailRow.Divider)
            add(ShellRailRow.MainItem(entry))
        }
    }
    private var activeMainSection: MainSection = MainSection.RECENT
    private var suppressActiveHighlight: Boolean = false
    var suppressFocusCallbacks: Boolean = false

    fun submitMain(active: MainSection) {
        if (activeMainSection == active) return
        val previousPos = positionForMainSection(activeMainSection)
        activeMainSection = active
        val nextPos = positionForMainSection(active)
        if (previousPos >= 0) notifyItemChanged(previousPos, PAYLOAD_ACTIVE_STATE)
        if (nextPos >= 0 && nextPos != previousPos) notifyItemChanged(nextPos, PAYLOAD_ACTIVE_STATE)
    }

    fun setActiveHighlightSuppressed(suppressed: Boolean) {
        if (suppressActiveHighlight == suppressed) return
        suppressActiveHighlight = suppressed
        val activePos = positionForMainSection(activeMainSection)
        if (activePos >= 0) notifyItemChanged(activePos, PAYLOAD_ACTIVE_STATE)
    }

    fun setInitialActive(active: MainSection) {
        activeMainSection = active
        notifyItemRangeChanged(0, rows.size, PAYLOAD_ACTIVE_STATE)
    }

    fun positionForMainSection(section: MainSection): Int =
        rows.indexOfFirst { it is ShellRailRow.MainItem && it.descriptor.section == section }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is ShellRailRow.MainItem -> VIEW_TYPE_MAIN
        ShellRailRow.Divider -> VIEW_TYPE_DIVIDER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_MAIN -> MainViewHolder(
                inflater.inflate(R.layout.shell_rail_main_item, parent, false),
            )
            else -> DividerViewHolder(
                inflater.inflate(R.layout.shell_rail_divider, parent, false),
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is ShellRailRow.MainItem -> (holder as MainViewHolder).bind(row.descriptor)
            ShellRailRow.Divider -> Unit
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.contains(PAYLOAD_ACTIVE_STATE)) {
            val row = rows[position]
            if (row is ShellRailRow.MainItem) {
                (holder as MainViewHolder).updateActiveStyle(row.descriptor)
            }
            return
        }
        onBindViewHolder(holder, position)
    }

    private inner class DividerViewHolder(view: View) : RecyclerView.ViewHolder(view)

    private inner class MainViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.shellRailItemIcon)
        private val label: TextView = view.findViewById(R.id.shellRailItemLabel)

        init {
            UiFont.applyToTextView(label)
        }

        fun updateActiveStyle(descriptor: ShellMainCatalog.MainDescriptor) {
            val active = !suppressActiveHighlight && descriptor.section == activeMainSection
            itemView.isActivated = active
            val context = itemView.context
            val iconColor = if (active) {
                resolveAttrOrColor(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
            } else {
                resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
            }
            val textColor = if (active) {
                resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
            } else {
                resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
            }
            icon.imageTintList = ColorStateList.valueOf(iconColor)
            label.setTextColor(textColor)
        }

        fun bind(descriptor: ShellMainCatalog.MainDescriptor) {
            icon.setImageResource(descriptor.iconRes)
            label.setText(descriptor.titleRes)
            updateActiveStyle(descriptor)

            itemView.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && !suppressFocusCallbacks) {
                    callbacks.onMainFocused(descriptor.section)
                }
            }
            itemView.setOnClickListener {
                callbacks.onMainClicked(descriptor.section)
            }
            itemView.setOnLongClickListener {
                callbacks.onMainLongClicked(descriptor.section)
            }
            itemView.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        callbacks.onRailDpadRight(descriptor.section)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> true
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (descriptor.section == MainSection.SETTINGS) {
                        callbacks.onRailDpadDownFromEnd()
                    } else {
                        false
                    }
                    else -> false
                }
            }
        }
    }

    private companion object {
        const val VIEW_TYPE_MAIN = 0
        const val VIEW_TYPE_DIVIDER = 1
        const val PAYLOAD_ACTIVE_STATE = "active_state"
    }
}
