package app.mpvnova.player

enum class MainSection(val prefValue: String) {
    RECENT("recent"),
    STORAGE("storage"),
    NETWORK("network"),
    OPEN_FOLDER("open_folder"),
    OPEN_URL("open_url"),
    SETTINGS("settings");

    companion object {
        fun fromStartupTarget(target: StartupTabTarget): MainSection = when (target) {
            StartupTabTarget.RECENT -> RECENT
            StartupTabTarget.STORAGE -> STORAGE
            StartupTabTarget.NETWORK -> NETWORK
            StartupTabTarget.OPEN_FOLDER -> OPEN_FOLDER
            StartupTabTarget.OPEN_URL -> OPEN_URL
            StartupTabTarget.SETTINGS -> SETTINGS
        }
    }
}

enum class FocusZone { RAIL, PANE }

enum class SettingsCategory(val index: Int) {
    APPEARANCE(0),
    GENERAL(1),
    VIDEO(2),
    NETWORK(3),
    PLAYER_UI(4),
    DEVELOPER(5),
    ADVANCED(6),
    SUPPORT_DIAGNOSTICS(7),
    APP_UPDATES(8),
    RELEASE_NOTES_HISTORY(9),
    SUPPORT_MPVNOVA(10),
    ABOUT_MPVNOVA(11);

    companion object {
        fun fromIndexOrNull(index: Int): SettingsCategory? =
            entries.firstOrNull { it.index == index }
    }
}

enum class StorageSortMode(val prefValue: String) {
    NAME_ASC("name_asc"),
    DATE_DESC("date_desc"),
    SIZE_DESC("size_desc");

    fun next(): StorageSortMode = when (this) {
        NAME_ASC -> DATE_DESC
        DATE_DESC -> SIZE_DESC
        SIZE_DESC -> NAME_ASC
    }

    companion object {
        fun fromPrefValue(value: String?): StorageSortMode =
            entries.firstOrNull { it.prefValue == value } ?: NAME_ASC
    }
}

enum class StorageFilterMode(val prefValue: String) {
    ALL("all"),
    VIDEO("video"),
    AUDIO("audio"),
    MEDIA("media");

    fun next(): StorageFilterMode = when (this) {
        ALL -> VIDEO
        VIDEO -> AUDIO
        AUDIO -> MEDIA
        MEDIA -> ALL
    }

    fun labelRes(): Int = when (this) {
        ALL -> R.string.shell_filter_all
        VIDEO -> R.string.shell_filter_video
        AUDIO -> R.string.shell_filter_audio
        MEDIA -> R.string.shell_filter_media
    }

    fun matchesExtension(ext: String): Boolean = when (this) {
        ALL -> true
        VIDEO -> ext in Utils.VIDEO_EXTENSIONS
        AUDIO -> ext in Utils.AUDIO_EXTENSIONS
        MEDIA -> ext in Utils.MEDIA_EXTENSIONS
    }

    fun toFileFilter(): java.io.FileFilter? = if (this == ALL) {
        null
    } else {
        java.io.FileFilter { file ->
            file.isDirectory || matchesExtension(file.extension.lowercase())
        }
    }

    fun toDocumentPredicate(): androidx.core.util.Predicate<`is`.xyz.filepicker.DocumentPickerFragment.Document>? =
        if (this == ALL) {
            null
        } else {
            androidx.core.util.Predicate { doc ->
                if (doc.isDirectory) {
                    true
                } else {
                    val ext = doc.displayName.substringAfterLast('.', "").lowercase()
                    matchesExtension(ext)
                }
            }
        }

    companion object {
        const val PREF_KEY = "storage_file_filter_mode"
        const val LEGACY_BOOLEAN_KEY = "MainActivity_filter_state"

        fun readFromPrefs(prefs: android.content.SharedPreferences): StorageFilterMode {
            val saved = prefs.getString(PREF_KEY, null)
            if (saved != null) {
                return fromPrefValueOrDefault(saved)
            }
            return if (prefs.getBoolean(LEGACY_BOOLEAN_KEY, false)) MEDIA else ALL
        }

        fun fromPrefValueOrDefault(value: String?): StorageFilterMode =
            entries.firstOrNull { it.prefValue == value } ?: ALL

        fun writeToPrefs(prefs: android.content.SharedPreferences, mode: StorageFilterMode) {
            prefs.edit()
                .putString(PREF_KEY, mode.prefValue)
                .putBoolean(LEGACY_BOOLEAN_KEY, mode != ALL)
                .apply()
        }
    }
}

data class ShellUiState(
    val mainSection: MainSection = MainSection.RECENT,
    val activeSettingsCategory: SettingsCategory? = null,
    val focusZone: FocusZone = FocusZone.RAIL,
    val settingsSubFragmentDepth: Int = 0,
    val storageDirectoryDepth: Int = 0,
    val networkServerActive: Boolean = false,
    val networkDirectoryDepth: Int = 0,
    val openFolderTreeActive: Boolean = false,
    val openFolderDirectoryDepth: Int = 0,
)

enum class ShellNavAction {
    DPAD_UP,
    DPAD_DOWN,
    DPAD_LEFT,
    DPAD_RIGHT,
    CONFIRM,
    BACK,
}

sealed interface ShellEffect {
    data object None : ShellEffect
    data object ExitApp : ShellEffect
    data object PopSettingsSubScreen : ShellEffect
    data class CloseSettingsCategory(val closedCategory: SettingsCategory) : ShellEffect
    data object StorageGoUp : ShellEffect
    data object NetworkGoUp : ShellEffect
    data object CloseNetworkServer : ShellEffect
    data object OpenFolderGoUp : ShellEffect
    data object CloseOpenFolderTree : ShellEffect
    data class PersistLastUsedMainTab(val section: MainSection) : ShellEffect
}

data class ShellTransition(
    val state: ShellUiState,
    val effect: ShellEffect = ShellEffect.None,
    val consumed: Boolean = true,
)

object ShellNavigationState {
    fun initialState(target: StartupTabTarget): ShellUiState = ShellUiState(
        mainSection = MainSection.fromStartupTarget(target),
        activeSettingsCategory = null,
        focusZone = FocusZone.RAIL,
    )

    fun onKey(
        state: ShellUiState,
        action: ShellNavAction,
        atPaneLeftEdge: Boolean = true,
    ): ShellTransition = when (state.focusZone) {
        FocusZone.RAIL -> reduceMainRail(state, action)
        FocusZone.PANE -> reducePane(state, action, atPaneLeftEdge)
    }

    fun selectMainSection(
        state: ShellUiState,
        section: MainSection,
        enter: Boolean = false,
    ): ShellTransition {
        val sectionChanged = state.mainSection != section
        val persistEffect = if (sectionChanged) {
            ShellEffect.PersistLastUsedMainTab(section)
        } else {
            ShellEffect.None
        }
        val nextState = state.copy(
            mainSection = section,
            activeSettingsCategory = null,
            focusZone = if (enter) FocusZone.PANE else FocusZone.RAIL,
            settingsSubFragmentDepth = 0,
            storageDirectoryDepth = if (sectionChanged) 0 else state.storageDirectoryDepth,
            networkServerActive = if (sectionChanged) false else state.networkServerActive,
            networkDirectoryDepth = if (sectionChanged) 0 else state.networkDirectoryDepth,
            openFolderTreeActive = if (sectionChanged) false else state.openFolderTreeActive,
            openFolderDirectoryDepth = if (sectionChanged) 0 else state.openFolderDirectoryDepth,
        )
        return ShellTransition(nextState, persistEffect)
    }

    fun openSettingsCategory(
        state: ShellUiState,
        category: SettingsCategory,
    ): ShellTransition {
        val nextState = state.copy(
            mainSection = MainSection.SETTINGS,
            activeSettingsCategory = category,
            focusZone = FocusZone.PANE,
            settingsSubFragmentDepth = 0,
        )
        return ShellTransition(nextState)
    }

    fun closeSettingsCategory(state: ShellUiState): ShellTransition {
        val closed = state.activeSettingsCategory ?: return ShellTransition(state)
        val nextState = state.copy(
            mainSection = MainSection.SETTINGS,
            activeSettingsCategory = null,
            focusZone = FocusZone.PANE,
            settingsSubFragmentDepth = 0,
        )
        return ShellTransition(nextState, ShellEffect.CloseSettingsCategory(closed))
    }

    fun enterPane(state: ShellUiState): ShellUiState = state.copy(focusZone = FocusZone.PANE)

    fun returnToRail(state: ShellUiState): ShellUiState = state.copy(
        focusZone = FocusZone.RAIL,
        activeSettingsCategory = null,
        settingsSubFragmentDepth = 0,
    )

    fun pushSettingsSubScreen(state: ShellUiState): ShellUiState = state.copy(
        focusZone = FocusZone.PANE,
        settingsSubFragmentDepth = state.settingsSubFragmentDepth + 1,
    )

    fun popSettingsSubScreen(state: ShellUiState): ShellUiState = state.copy(
        settingsSubFragmentDepth = (state.settingsSubFragmentDepth - 1).coerceAtLeast(0),
    )

    fun withStorageDirectoryDepth(state: ShellUiState, depth: Int): ShellUiState =
        state.copy(storageDirectoryDepth = depth.coerceAtLeast(0))

    fun withNetworkBrowserState(
        state: ShellUiState,
        active: Boolean,
        depth: Int = 0,
    ): ShellUiState = state.copy(
        networkServerActive = active,
        networkDirectoryDepth = if (active) depth.coerceAtLeast(0) else 0,
    )

    fun withOpenFolderTree(
        state: ShellUiState,
        active: Boolean,
        depth: Int = 0,
    ): ShellUiState = state.copy(
        openFolderTreeActive = active,
        openFolderDirectoryDepth = if (active) depth.coerceAtLeast(0) else 0,
    )

    private fun reduceMainRail(state: ShellUiState, action: ShellNavAction): ShellTransition {
        val sections = MainSection.entries
        return when (action) {
            ShellNavAction.DPAD_UP -> {
                val nextIndex = (state.mainSection.ordinal - 1).coerceAtLeast(0)
                selectMainSection(state, sections[nextIndex], enter = false)
            }
            ShellNavAction.DPAD_DOWN -> {
                val nextIndex = (state.mainSection.ordinal + 1).coerceAtMost(sections.lastIndex)
                selectMainSection(state, sections[nextIndex], enter = false)
            }
            ShellNavAction.DPAD_RIGHT, ShellNavAction.CONFIRM ->
                ShellTransition(enterPane(state))
            ShellNavAction.DPAD_LEFT -> ShellTransition(state)
            ShellNavAction.BACK -> ShellTransition(state, ShellEffect.ExitApp)
        }
    }

    private fun reducePane(
        state: ShellUiState,
        action: ShellNavAction,
        atPaneLeftEdge: Boolean,
    ): ShellTransition = when (action) {
        ShellNavAction.BACK -> reducePaneBack(state)
        ShellNavAction.DPAD_LEFT -> reducePaneLeft(state, atPaneLeftEdge)
        ShellNavAction.DPAD_UP,
        ShellNavAction.DPAD_DOWN,
        ShellNavAction.DPAD_RIGHT,
        ShellNavAction.CONFIRM,
        -> ShellTransition(state, ShellEffect.None, consumed = false)
    }

    private fun reducePaneBack(state: ShellUiState): ShellTransition = when {
        state.mainSection == MainSection.SETTINGS && state.settingsSubFragmentDepth > 0 ->
            ShellTransition(popSettingsSubScreen(state), ShellEffect.PopSettingsSubScreen)
        state.mainSection == MainSection.SETTINGS && state.activeSettingsCategory != null ->
            closeSettingsCategory(state)
        state.mainSection == MainSection.STORAGE && state.storageDirectoryDepth > 0 ->
            ShellTransition(
                state.copy(storageDirectoryDepth = state.storageDirectoryDepth - 1),
                ShellEffect.StorageGoUp,
            )
        state.mainSection == MainSection.NETWORK && state.networkServerActive ->
            if (state.networkDirectoryDepth > 0) {
                ShellTransition(
                    state.copy(networkDirectoryDepth = state.networkDirectoryDepth - 1),
                    ShellEffect.NetworkGoUp,
                )
            } else {
                ShellTransition(
                    state.copy(networkServerActive = false, networkDirectoryDepth = 0),
                    ShellEffect.CloseNetworkServer,
                )
            }
        state.mainSection == MainSection.OPEN_FOLDER && state.openFolderTreeActive ->
            if (state.openFolderDirectoryDepth > 0) {
                ShellTransition(
                    state.copy(openFolderDirectoryDepth = state.openFolderDirectoryDepth - 1),
                    ShellEffect.OpenFolderGoUp,
                )
            } else {
                ShellTransition(
                    state.copy(openFolderTreeActive = false, openFolderDirectoryDepth = 0),
                    ShellEffect.CloseOpenFolderTree,
                )
            }
        else -> ShellTransition(returnToRail(state))
    }

    private fun reducePaneLeft(state: ShellUiState, atPaneLeftEdge: Boolean): ShellTransition {
        if (!atPaneLeftEdge) {
            return ShellTransition(state, ShellEffect.None, consumed = false)
        }
        return when {
            state.mainSection == MainSection.SETTINGS &&
                (state.settingsSubFragmentDepth > 0 || state.activeSettingsCategory != null) ->
                ShellTransition(state, ShellEffect.None, consumed = true)
            else -> ShellTransition(returnToRail(state))
        }
    }
}
