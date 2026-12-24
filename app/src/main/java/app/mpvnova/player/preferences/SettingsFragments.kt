package app.mpvnova.player.preferences

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.XmlRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.Preference.SummaryProvider
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.AUDIO_PASSTHROUGH_MANUAL
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.PREF_AUDIO_PASSTHROUGH_CODECS
import app.mpvnova.player.PREF_AUDIO_PASSTHROUGH_MODE
import app.mpvnova.player.PREF_DPAD_UP_JUMPS_TO_TOP_CONTROLS
import app.mpvnova.player.PREF_TOP_ACTIONS_IN_PLAYERBAR
import app.mpvnova.player.PlayerUiCustomizationStore
import app.mpvnova.player.R
import app.mpvnova.player.SEEK_STEP_DEFAULT_SEC
import app.mpvnova.player.SEEK_STEP_MAX_SEC
import app.mpvnova.player.SEEK_STEP_MIN_SEC
import app.mpvnova.player.SubtitleProviderSettings
import app.mpvnova.player.TvWeightedLinearLayoutManager
import app.mpvnova.player.UiFont
import app.mpvnova.player.UiScale
import app.mpvnova.player.openDocumentChooser

private object PreferenceFocusMemory {
    var pendingKey: String? = null

    fun consumeIfMatches(key: String): String? {
        val current = pendingKey ?: return null
        if (current != key) return null
        pendingKey = null
        return current
    }
}

interface SettingsHostNavigator {
    val settingsDepth: Int
    val hasSettingsBackTarget: Boolean
    val isSettingsPaneFocused: Boolean
    fun navigateSettingsBack(): Boolean
    fun returnFocusToRail()
    fun popSettingsSubScreen(): Boolean
}

internal fun Fragment.resetSettingsScrollbarThumb() {
    activity?.findViewById<View>(R.id.settingsScrollbarThumb)?.let { thumb ->
        app.mpvnova.player.TvScrollbars.resetThumb(thumb)
        thumb.scaleY = 1f
    }
}

abstract class StyledPreferenceFragment(
    @param:XmlRes private val preferencesRes: Int,
) : PreferenceFragmentCompat() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(preferencesRes, rootKey)
        styleCategoryHeaders()
        onPreferencesLoaded()
    }

    protected fun reloadPreferences() {
        setPreferencesFromResource(preferencesRes, null)
        styleCategoryHeaders()
        onPreferencesLoaded()
    }

    override fun onCreateLayoutManager(): RecyclerView.LayoutManager =
        TvWeightedLinearLayoutManager(requireContext()).apply {
            revealNonFocusableTopHeader = true
        }

    private fun styleCategoryHeaders() {
        val screen = preferenceScreen ?: return
        for (index in 0 until screen.preferenceCount) {
            (screen.getPreference(index) as? PreferenceCategory)?.layoutResource =
                R.layout.preference_category_header
        }
    }

    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
        createStyledPreferenceAdapter(preferenceScreen)

    protected open fun onPreferencesLoaded() = Unit

    override fun onDisplayPreferenceDialog(preference: Preference) {
        when (preference) {
            is ListPreference -> showStyledListPreferenceDialog(preference)
            is EditTextPreference -> showStyledEditTextPreferenceDialog(preference)
            is MultiSelectListPreference -> showStyledMultiSelectListPreferenceDialog(preference)
            else -> super.onDisplayPreferenceDialog(preference)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setDivider(null)
        setDividerHeight(0)
        configureStyledPreferenceListView()
    }

    override fun onDestroyView() {
        resetSettingsScrollbarThumb()
        super.onDestroyView()
    }

    protected fun restorePreferenceRowFocus(key: String) {
        val rv = listView ?: return
        val allowFocus = (activity as? SettingsHostNavigator)?.isSettingsPaneFocused ?: true
        if (!allowFocus) return
        rv.post {
            val adapter = rv.adapter as? StyledPreferenceAdapter ?: return@post
            val position = adapter.positionForKey(key)
            if (position == RecyclerView.NO_POSITION) return@post
            rv.scrollToPosition(position)
            rv.post {
                rv.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            }
        }
    }
}

class AppearancePreference : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = inflater.inflate(R.layout.fragment_appearance, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindAppearancePreferences(view)
        UiFont.applyToViewTree(view)
        AppearanceTheme.applyTextPaletteToViewTree(view)
    }

    override fun onDestroyView() {
        resetSettingsScrollbarThumb()
        super.onDestroyView()
    }

    fun focusInitialTarget(): Boolean {
        val root = view ?: return false
        return focusAppearanceInitialTarget(root)
    }
}

class GeneralPreference : StyledPreferenceFragment(R.xml.pref_general) {
    override fun onPreferencesLoaded() {
        bindSeekStepPreference()
        bindAudioPassthroughPreferences()
        refreshOnlineSubtitlesSummary()
    }

    override fun onResume() {
        super.onResume()
        refreshOnlineSubtitlesSummary()
        refreshAudioPassthroughPreferences()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            refreshOnlineSubtitlesSummary()
            refreshAudioPassthroughPreferences()
        }
    }

    private fun bindAudioPassthroughPreferences() {
        val modePref = findPreference<ListPreference>(PREF_AUDIO_PASSTHROUGH_MODE) ?: return
        val codecsPref = findPreference<MultiSelectListPreference>(PREF_AUDIO_PASSTHROUGH_CODECS) ?: return
        modePref.setOnPreferenceChangeListener { _, newValue ->
            updateAudioPassthroughCodecsState(codecsPref, newValue as? String)
            true
        }
        codecsPref.setOnPreferenceChangeListener { _, newValue ->
            @Suppress("UNCHECKED_CAST")
            val selected = newValue as? Set<String>
            updateAudioPassthroughCodecsState(codecsPref, modePref.value, selected)
            true
        }
        updateAudioPassthroughCodecsState(codecsPref, modePref.value)
    }

    private fun refreshAudioPassthroughPreferences() {
        val modePref = findPreference<ListPreference>(PREF_AUDIO_PASSTHROUGH_MODE) ?: return
        val codecsPref = findPreference<MultiSelectListPreference>(PREF_AUDIO_PASSTHROUGH_CODECS) ?: return
        updateAudioPassthroughCodecsState(codecsPref, modePref.value)
    }

    private fun updateAudioPassthroughCodecsState(
        codecsPref: MultiSelectListPreference,
        mode: String?,
        overrideSelected: Set<String>? = null,
    ) {
        val isManual = mode == AUDIO_PASSTHROUGH_MANUAL
        codecsPref.isEnabled = isManual
        if (!isManual) {
            codecsPref.summary = getString(R.string.pref_audio_passthrough_codecs_summary)
            return
        }
        val selected = overrideSelected ?: codecsPref.values
        val entries = codecsPref.entries
        val entryValues = codecsPref.entryValues
        val labels = if (entries != null && entryValues != null) {
            entryValues.indices
                .filter { entryValues[it].toString() in selected }
                .map { entries[it].toString() }
        } else {
            emptyList()
        }
        codecsPref.summary = if (labels.isEmpty()) {
            getString(R.string.pref_audio_passthrough_codecs_none)
        } else {
            labels.joinToString(", ")
        }
    }

    private fun refreshOnlineSubtitlesSummary() {
        val pref = findPreference<Preference>("pref_sub_opensubtitles") ?: return
        pref.summary = SubtitleProviderSettings.configuredSummary(requireContext())
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        val listPref = preference as? ListPreference
        if (listPref?.key == "seek_step_seconds") {
            showSeekStepChoiceDialog(listPref)
            return
        }
        super.onDisplayPreferenceDialog(preference)
    }

    private fun bindSeekStepPreference() {
        val seekStepPref = findPreference<ListPreference>("seek_step_seconds") ?: return
        seekStepPref.summaryProvider = SummaryProvider<ListPreference> { pref ->
            seekStepSummary(pref.value)
        }
    }

    private fun showSeekStepChoiceDialog(pref: ListPreference) {
        val entries = pref.entries ?: return
        val values = pref.entryValues ?: return
        val presetValues = values.map { it.toString() }.filter { it != "custom" }
        val items = entries.indices.map { index ->
            val value = values[index].toString()
            if (value == "custom") {
                SettingsChoiceItem(title = entries[index], checked = pref.value !in presetValues) {
                    showCustomSeekStepDialog(pref)
                }
            } else {
                SettingsChoiceItem(title = entries[index], checked = pref.value == value) {
                    if (pref.callChangeListener(value)) {
                        pref.value = value
                    }
                }
            }
        }
        showSettingsChoiceDialog(
            title = pref.dialogTitle ?: pref.title ?: "",
            items = items,
            message = pref.dialogMessage,
        )
    }

    private fun seekStepSummary(value: String?): String {
        val seconds = value?.toIntOrNull()?.coerceIn(SEEK_STEP_MIN_SEC, SEEK_STEP_MAX_SEC)
            ?: SEEK_STEP_DEFAULT_SEC
        return getString(R.string.seek_step_seconds_value, seconds)
    }

    private fun showCustomSeekStepDialog(pref: ListPreference) {
        showSettingsInputDialog(
            title = getString(R.string.pref_seek_step_custom_title),
            message = getString(R.string.pref_seek_step_custom_message),
            initialValue = (pref.value?.toIntOrNull() ?: SEEK_STEP_DEFAULT_SEC).toString(),
            inputType = InputType.TYPE_CLASS_NUMBER,
        ) { value ->
            val seconds = value.toIntOrNull()
                ?.coerceIn(SEEK_STEP_MIN_SEC, SEEK_STEP_MAX_SEC)
                ?: SEEK_STEP_DEFAULT_SEC
            pref.value = seconds.toString()
        }
    }
}

class ScreensaverPreference : StyledPreferenceFragment(R.xml.pref_screensaver) {
    private val screensaverLogoPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            onScreensaverLogoPicked(uri)
        }

    override fun onPreferencesLoaded() {
        bindScreensaverPreferences { screensaverLogoPicker.launch(arrayOf("image/*")) }
    }

    // Route the mode/idle-time pickers through the app-styled choice dialog.
    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (!handleScreensaverPreferenceDialog(preference)) {
            super.onDisplayPreferenceDialog(preference)
        }
    }
}

class VideoPreference : StyledPreferenceFragment(R.xml.pref_video) {
    private val videoPreferenceHelper = VideoPreferenceHelper(this)

    override fun onPreferencesLoaded() {
        videoPreferenceHelper.bindPreferences()
    }
}

class UIPreference : StyledPreferenceFragment(R.xml.pref_ui) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val allowPaneFocus = (activity as? SettingsHostNavigator)?.isSettingsPaneFocused ?: true
        val pendingKey = PreferenceFocusMemory.consumeIfMatches(UiScale.PREF_KEY)
        if (pendingKey != null && allowPaneFocus) {
            restorePreferenceRowFocus(pendingKey)
        }
    }

    override fun onPreferencesLoaded() {
        bindUiScaleFocusMemory()
        bindTmdbPreferences()
        findPreference<Preference>("reset_player_ui_settings")?.setOnPreferenceClickListener {
            showSettingsConfirmationDialog(
                title = getString(R.string.pref_reset_player_ui_confirm_title),
                message = getString(R.string.pref_reset_player_ui_confirm_message),
                confirmText = getString(R.string.pref_reset_player_ui_confirm_action),
            ) {
                activity?.let { host ->
                    val previousScale = UiScale.currentScalePercent(host)
                    SupportActions.resetPlayerUiSettings(host)
                    if (isAdded && previousScale == UiScale.DEFAULT_SCALE_PERCENT) {
                        reloadPreferences()
                        restorePreferenceRowFocus("reset_player_ui_settings")
                    }
                }
            }
            true
        }
        bindTopControlsNavigation()
        bindSeekDisplayExclusivity()
    }

    private fun bindUiScaleFocusMemory() {
        findPreference<ListPreference>(UiScale.PREF_KEY)?.setOnPreferenceChangeListener { pref, newValue ->
            val changed = (pref as? ListPreference)?.value != newValue?.toString()
            val allowPaneFocus = (activity as? SettingsHostNavigator)?.isSettingsPaneFocused ?: true
            if (changed && allowPaneFocus) {
                PreferenceFocusMemory.pendingKey = UiScale.PREF_KEY
            }
            true
        }
    }

    private fun bindTopControlsNavigation() {
        val placement = findPreference<SwitchPreferenceCompat>(PREF_TOP_ACTIONS_IN_PLAYERBAR)
        val jump = findPreference<SwitchPreferenceCompat>(PREF_DPAD_UP_JUMPS_TO_TOP_CONTROLS)
        val preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())

        fun sync(moveToPlayerBar: Boolean) {
            if (moveToPlayerBar) {
                jump?.isChecked = false
                preferences.edit()
                    .putBoolean(PREF_DPAD_UP_JUMPS_TO_TOP_CONTROLS, false)
                    .apply()
            }
            jump?.isEnabled = !moveToPlayerBar
        }

        sync(placement?.isChecked == true)
        placement?.setOnPreferenceChangeListener { _, newValue ->
            sync(newValue == true)
            true
        }
    }

    // The two seek-display options are mutually exclusive: turning one on greys out the other.
    private fun bindSeekDisplayExclusivity() {
        val hide = findPreference<SwitchPreferenceCompat>("hide_controls_while_seeking")
        val minimal = findPreference<SwitchPreferenceCompat>("minimal_seekbar_while_seeking")
        val minimalForced = !PlayerUiCustomizationStore.read(
            PreferenceManager.getDefaultSharedPreferences(requireContext()),
        ).seekbarVisible
        if (minimalForced) {
            hide?.isChecked = false
            minimal?.isChecked = true
        }
        hide?.isEnabled = minimal?.isChecked != true
        minimal?.isEnabled = !minimalForced && hide?.isChecked != true
        hide?.setOnPreferenceChangeListener { _, newValue ->
            minimal?.isEnabled = !minimalForced && newValue != true
            true
        }
        minimal?.setOnPreferenceChangeListener { _, newValue ->
            if (minimalForced && newValue != true) return@setOnPreferenceChangeListener false
            hide?.isEnabled = newValue != true
            true
        }
    }
}

class DeveloperPreference : StyledPreferenceFragment(R.xml.pref_developer)

class AdvancePreference : StyledPreferenceFragment(R.xml.pref_advanced) {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        migrateAdvancePreferences()
        super.onCreatePreferences(savedInstanceState, rootKey)
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (!handleAdvancePreferenceDialog(preference)) {
            super.onDisplayPreferenceDialog(preference)
        }
    }

    override fun onPreferencesLoaded() {
        bindAdvancePreferences()
    }
}

class SupportPreference : StyledPreferenceFragment(R.xml.pref_support) {
    private val backupImporter =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data.takeIf { result.resultCode == AppCompatActivity.RESULT_OK }
            if (uri != null) activity?.let { FullBackupActions.confirmImport(it, uri) }
        }

    override fun onPreferencesLoaded() {
        findPreference<Preference>("copy_debug_info")?.setOnPreferenceClickListener {
            activity?.let(SupportActions::copyDebugInfo)
            true
        }
        findPreference<Preference>("export_config_bundle")?.setOnPreferenceClickListener {
            activity?.let(SupportActions::exportConfigBundle)
            true
        }
        findPreference<Preference>("export_full_backup")?.setOnPreferenceClickListener {
            activity?.let(FullBackupActions::exportWithDestinationFlow)
            true
        }
        findPreference<Preference>("import_full_backup")?.setOnPreferenceClickListener {
            activity?.let { host ->
                backupImporter.launch(
                    openDocumentChooser(
                        host,
                        arrayOf(FullBackupActions.MIME_TYPE, "application/octet-stream"),
                    ),
                )
            }
            true
        }
        findPreference<Preference>("open_source_licenses")?.setOnPreferenceClickListener {
            activity?.showOpenSourceLicensesDialog()
            true
        }
        findPreference<Preference>("privacy_summary")?.setOnPreferenceClickListener {
            activity?.showPrivacySummaryDialog()
            true
        }
    }

    companion object {
        fun handleSupportExportPermissionResult(
            requestCode: Int,
            grantResults: IntArray,
        ) = app.mpvnova.player.preferences.handleSupportExportPermissionResult(
            requestCode,
            grantResults,
        )

        fun clearPendingSupportExportFlow() =
            app.mpvnova.player.preferences.clearPendingSupportExportFlow()
    }
}
