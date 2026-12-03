package app.mpvnova.player.preferences

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.XmlRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.Preference.SummaryProvider
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.AppearanceTheme
import app.mpvnova.player.PREF_DPAD_UP_JUMPS_TO_TOP_CONTROLS
import app.mpvnova.player.PREF_TOP_ACTIONS_IN_PLAYERBAR
import app.mpvnova.player.PlayerUiCustomizationStore
import app.mpvnova.player.R
import app.mpvnova.player.SEEK_STEP_DEFAULT_SEC
import app.mpvnova.player.SEEK_STEP_MAX_SEC
import app.mpvnova.player.SEEK_STEP_MIN_SEC
import app.mpvnova.player.TvWeightedLinearLayoutManager
import app.mpvnova.player.UiFont
import app.mpvnova.player.UiScale
import app.mpvnova.player.databinding.ActivitySettingsBinding
import app.mpvnova.player.openDocumentChooser
import com.google.android.material.color.DynamicColors

private val THEME_RECREATE_KEYS = setOf(
    "material_you_theming",
    UiFont.PREF_KEY,
    UiScale.PREF_KEY,
) + AppearanceTheme.RECREATE_PREF_KEYS

private const val STATE_HERO_TITLE = "hero_title"
private const val STATE_HERO_SUBTITLE = "hero_subtitle"

class PreferenceActivity : AppCompatActivity(),
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
    SharedPreferences.OnSharedPreferenceChangeListener,
    FragmentManager.OnBackStackChangedListener {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var preferences: SharedPreferences
    private val updateManagerDelegate = lazy { AppUpdateManager(this) }
    private val updateManager by updateManagerDelegate
    private var currentTitle: CharSequence? = null
    private var currentSubtitle: CharSequence? = null
    private var lastNavigatedPosition: Int = -1
    private var recreateScheduled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        AppearanceTheme.applyPreferences(this)
        super.onCreate(savedInstanceState)

        preferences = PreferenceManager.getDefaultSharedPreferences(this)
        preferences.registerOnSharedPreferenceChangeListener(this)
        if (preferences.getBoolean("material_you_theming", false)) {
            DynamicColors.applyToActivityIfAvailable(this)
        }
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        binding.toolbar.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(
                left = systemBars.left,
                top = 0,
                right = systemBars.right,
                bottom = systemBars.bottom,
            )
            binding.toolbar.updatePadding(top = systemBars.top)
            insets
        }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.main, SettingsFragment())
                .commit()
        }
        currentTitle = savedInstanceState?.getCharSequence(STATE_HERO_TITLE)
            ?: getString(R.string.settings_hero_title)
        currentSubtitle = savedInstanceState?.getCharSequence(STATE_HERO_SUBTITLE)
            ?: getString(R.string.settings_root_subtitle)
        updateChrome()
    }

    override fun onBackStackChanged() {
        val page = supportFragmentManager.findFragmentById(R.id.main)
        if (page is SettingsFragment) {
            currentTitle = getString(R.string.settings_hero_title)
            currentSubtitle = getString(R.string.settings_root_subtitle)
            val position = lastNavigatedPosition
            if (position >= 0) {
                binding.root.post {
                    val frag = supportFragmentManager.findFragmentById(R.id.main)
                    if (frag is PreferenceFragmentCompat) {
                        frag.listView?.let { rv ->
                            rv.scrollToPosition(position)
                            rv.post {
                                rv.findViewHolderForAdapterPosition(position)
                                    ?.itemView?.requestFocus()
                            }
                        }
                    }
                }
            }
        } else {
            currentTitle = page?.arguments?.getCharSequence(STATE_HERO_TITLE) ?: currentTitle
            currentSubtitle = page?.arguments?.getCharSequence(STATE_HERO_SUBTITLE) ?: currentSubtitle
        }
        updateChrome()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putCharSequence(STATE_HERO_TITLE, currentTitle)
        outState.putCharSequence(STATE_HERO_SUBTITLE, currentSubtitle)
    }

    // Registered start/stop (not create/save) so the hero title and focus
    // restore keep working after a Home-and-return without recreation.
    override fun onStart() {
        super.onStart()
        supportFragmentManager.addOnBackStackChangedListener(this)
    }

    override fun onStop() {
        supportFragmentManager.removeOnBackStackChangedListener(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (updateManagerDelegate.isInitialized()) {
            updateManager.resumePendingInstallIfAllowed()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        handleSupportExportPermissionResult(requestCode, grantResults)
    }

    override fun onDestroy() {
        super.onDestroy()
        preferences.unregisterOnSharedPreferenceChangeListener(this)
        clearPendingSupportExportFlow()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (key !in THEME_RECREATE_KEYS) return
        if (key == "material_you_theming" && sharedPreferences.getBoolean(key, false)) {
            DynamicColors.applyToActivityIfAvailable(this)
        }
        if (recreateScheduled) return
        recreateScheduled = true
        binding.root.post {
            recreateScheduled = false
            if (!isFinishing && !isDestroyed) recreate()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: Preference,
    ): Boolean {
        val fragment = supportFragmentManager.fragmentFactory.instantiate(
            classLoader,
            pref.fragment ?: return false,
        ).apply {
            arguments = Bundle(pref.extras).apply {
                putCharSequence(STATE_HERO_TITLE, pref.title)
                putCharSequence(STATE_HERO_SUBTITLE, pref.summary ?: pref.title)
            }
        }

        val screen = caller.preferenceScreen
        for (i in 0 until screen.preferenceCount) {
            if (screen.getPreference(i) === pref) {
                lastNavigatedPosition = i
                break
            }
        }

        supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.main, fragment)
            .addToBackStack(null)
            .commit()

        currentTitle = pref.title ?: getString(R.string.settings_hero_title)
        currentSubtitle = pref.summary ?: pref.title
        updateChrome()
        return true
    }

    private fun updateChrome() {
        binding.heroTitle.text = currentTitle ?: getString(R.string.settings_hero_title)
        binding.heroSubtitle.text = currentSubtitle ?: getString(R.string.settings_root_subtitle)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (binding.toolbar.findViewById<View>(R.id.settings_back_focus_target) != null) return
        binding.toolbar.post {
            if (binding.toolbar.findViewById<View>(R.id.settings_back_focus_target) != null) return@post
            val navButton = (0 until binding.toolbar.childCount)
                .asSequence()
                .map(binding.toolbar::getChildAt)
                .filterIsInstance<ImageButton>()
                .firstOrNull { it.drawable != null }
                ?: return@post
            navButton.id = R.id.settings_back_focus_target
            navButton.isFocusable = true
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

        override fun onCreateLayoutManager(): RecyclerView.LayoutManager =
            TvWeightedLinearLayoutManager(requireContext())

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
                else -> super.onDisplayPreferenceDialog(preference)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            setDivider(null)
            setDividerHeight(0)
            configureStyledPreferenceListView()
        }
    }

    class VerticalSpaceDecoration(private val verticalSpace: Int) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(
            outRect: Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State,
        ) {
            if (parent.getChildAdapterPosition(view) > 0) {
                outRect.top = verticalSpace
            }
        }
    }

    class SettingsFragment : StyledPreferenceFragment(R.xml.preferences_root) {
        override fun onPreferencesLoaded() {
            findPreference<Preference>("check_for_updates")?.setOnPreferenceClickListener {
                (activity as? PreferenceActivity)?.updateManager?.checkForUpdates()
                true
            }
            findPreference<Preference>("release_history")?.setOnPreferenceClickListener {
                (activity as? PreferenceActivity)?.updateManager?.showReleaseHistory()
                true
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
        }
    }

    class GeneralPreference : StyledPreferenceFragment(R.xml.pref_general) {
        override fun onPreferencesLoaded() {
            bindSeekStepPreference()
        }

        private fun bindSeekStepPreference() {
            val seekStepPref = findPreference<ListPreference>("seek_step_seconds") ?: return
            seekStepPref.summaryProvider = SummaryProvider<ListPreference> { pref ->
                seekStepSummary(pref.value)
            }
            seekStepPref.setOnPreferenceChangeListener { _, newValue ->
                if (newValue == "custom") {
                    showCustomSeekStepDialog(seekStepPref)
                    false
                } else {
                    true
                }
            }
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
        override fun onPreferencesLoaded() {
            bindTmdbPreferences()
            findPreference<Preference>("reset_player_ui_settings")?.setOnPreferenceClickListener {
                showSettingsConfirmationDialog(
                    title = getString(R.string.pref_reset_player_ui_confirm_title),
                    message = getString(R.string.pref_reset_player_ui_confirm_message),
                    confirmText = getString(R.string.pref_reset_player_ui_confirm_action),
                ) {
                    activity?.let(SupportActions::resetPlayerUiSettings)
                }
                true
            }
            bindTopControlsNavigation()
            bindSeekDisplayExclusivity()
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
    }
}
