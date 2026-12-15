package app.mpvnova.player

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.databinding.ActivityMainBinding
import app.mpvnova.player.preferences.AppUpdateManager
import app.mpvnova.player.preferences.SettingsHostNavigator
import app.mpvnova.player.preferences.SupportPreference

private const val HOME_UPDATE_CHECK_DELAY_MS = 900L
private const val RAIL_HOVER_DEBOUNCE_CACHED_MS = 50L
private const val RAIL_HOVER_DEBOUNCE_COLD_MS = 280L
private const val SUB_BACKSTACK_TAG = "shell_settings_subscreen"
private const val SETTINGS_CATEGORY_TAG = "shell_settings_category"
private const val SUB_FRAGMENT_TAG = "shell_settings_subfragment"
private const val STATE_SUB_PREF_KEY = "shell_sub_pref_key"
private const val STATE_SUB_TITLE = "shell_sub_title"
private const val STATE_SUB_SUBTITLE = "shell_sub_subtitle"
private const val STATE_SUB_BACK_LABEL = "shell_sub_back_label"

private val HOME_RECREATE_PREF_KEYS = setOf(
    UiFont.PREF_KEY,
    UiScale.PREF_KEY,
) + AppearanceTheme.RECREATE_PREF_KEYS

@Suppress("TooManyFunctions", "LargeClass")
class MainActivity :
    AppCompatActivity(),
    SettingsHostNavigator,
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
    ShellRailCallbacks {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var preferences: SharedPreferences
    private lateinit var railAdapter: ShellRailAdapter

    private val updateManagerDelegate = lazy { AppUpdateManager(this) }
    private val updateManager by updateManagerDelegate
    private var checkedForUpdatesThisSession = false
    private var homeUpdateRunnable: Runnable? = null
    private var pendingPaneMountRunnable: Runnable? = null
    private var recreateScheduled = false
    private var appearanceRefreshPending = false

    private var appliedThemeCustomization = ColorThemeCustomization.DEFAULT
    private var appliedUiScale = UiScale.DEFAULT_SCALE_PERCENT
    private var appliedUiFont = UiFont.DEFAULT_VALUE

    private var shellState = ShellUiState()
    private var isCompact = false
    private var isResumedState = false
    private var lastRenderedPaneKey: String? = null
    private val subScreenStack = ArrayDeque<SubScreenHeaderEntry>()

    private val playerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
            // Playback result is persisted directly via RecentHistoryStore inside MPVActivity.
        }

    private val appearancePreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in HOME_RECREATE_PREF_KEYS) {
                if (isResumedState) {
                    scheduleRecreate()
                } else {
                    appearanceRefreshPending = true
                }
            }
        }

    override val settingsDepth: Int
        get() = shellState.settingsSubFragmentDepth

    override val isSettingsPaneFocused: Boolean
        get() = shellState.focusZone == FocusZone.PANE

    override val hasSettingsBackTarget: Boolean
        get() = shellState.mainSection == MainSection.SETTINGS &&
            shellState.activeSettingsCategory != null

    override fun onCreate(savedInstanceState: Bundle?) {
        preferences = PreferenceManager.getDefaultSharedPreferences(this)
        appliedUiScale = UiScale.currentScalePercent(this)
        AppearanceTheme.applyPreferences(this)
        appliedThemeCustomization = AppearanceTheme.currentCustomization(this)
        appliedUiFont = UiFont.currentValue(this)
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        preferences.registerOnSharedPreferenceChangeListener(appearancePreferenceListener)
        ShellSettingsHost.applyWindowInsets(binding)

        isCompact = ShellSettingsHost.isCompactConfiguration(resources.configuration)
        restoreOrInitState(savedInstanceState)
        setupRailViews()
        setupBackNavigation()
        StorageVolumesHelper.prefetchAsync(applicationContext)
        renderShellUi(mountPane = savedInstanceState == null, restoreFocus = savedInstanceState == null)
    }

    override fun onStart() {
        super.onStart()
        isResumedState = false
    }

    override fun onResume() {
        super.onResume()
        isResumedState = true
        if (hasPendingAppearanceChange()) {
            appearanceRefreshPending = false
            recreate()
            return
        }
        if (updateManagerDelegate.isInitialized()) {
            updateManager.resumePendingInstallIfAllowed()
        }
        scheduleHomeUpdateCheck()
    }

    override fun onPause() {
        isResumedState = false
        homeUpdateRunnable?.let(binding.root::removeCallbacks)
        homeUpdateRunnable = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putShellState(shellState)
        val topSub = subScreenStack.lastOrNull()
        outState.putString(STATE_SUB_PREF_KEY, topSub?.prefKey)
        outState.putCharSequence(STATE_SUB_TITLE, topSub?.title)
        outState.putCharSequence(STATE_SUB_SUBTITLE, topSub?.subtitle)
        outState.putCharSequence(STATE_SUB_BACK_LABEL, topSub?.backLabel)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nextCompact = ShellSettingsHost.isCompactConfiguration(newConfig)
        if (nextCompact != isCompact) {
            isCompact = nextCompact
            ShellSettingsHost.applyResponsiveLayout(binding, isCompact)
            syncRailFocusability()
            updateCompactRail()
            supportFragmentManager.fragments.forEach { fragment ->
                (fragment as? ShellFocusablePane)?.onCompactModeChanged(isCompact)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        SupportPreference.handleSupportExportPermissionResult(requestCode, grantResults)
    }

    override fun onDestroy() {
        homeUpdateRunnable?.let(binding.root::removeCallbacks)
        homeUpdateRunnable = null
        cancelPendingPaneMount()
        preferences.unregisterOnSharedPreferenceChangeListener(appearancePreferenceListener)
        SupportPreference.clearPendingSupportExportFlow()
        super.onDestroy()
    }

    override fun returnFocusToRail() {
        cancelPendingPaneMount()
        clearSettingsSubBackstackIfAny()
        val hadActiveCategory = shellState.activeSettingsCategory != null
        shellState = ShellNavigationState.returnToRail(shellState)
        syncRailFocusability()
        updatePaneHeaders()
        updatePaneContainerPadding()
        updateRailSelection()
        if (hadActiveCategory) {
            mountCurrentPane(focusFirstInPane = false)
        }
        if (isCompact) {
            updateCompactRail()
            return
        }
        focusActiveRailItem()
    }

    override fun navigateSettingsBack(): Boolean {
        if (shellState.mainSection != MainSection.SETTINGS) return false
        if (shellState.settingsSubFragmentDepth > 0 || supportFragmentManager.backStackEntryCount > 0) {
            return popSettingsSubScreen()
        }
        if (shellState.activeSettingsCategory != null) {
            closeSettingsCategory()
            return true
        }
        returnFocusToRail()
        return true
    }

    override fun popSettingsSubScreen(): Boolean {
        if (supportFragmentManager.backStackEntryCount == 0 && shellState.settingsSubFragmentDepth == 0) {
            return false
        }
        val popped = subScreenStack.removeLastOrNull()
        binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (supportFragmentManager.backStackEntryCount > 0) {
            if (!supportFragmentManager.isStateSaved) {
                supportFragmentManager.popBackStackImmediate()
            } else {
                supportFragmentManager.popBackStack()
            }
        }
        shellState = ShellNavigationState.popSettingsSubScreen(shellState)
        syncRailFocusability()
        updatePaneHeaders()
        updatePaneContainerPadding()
        val parentFrag = currentPaneFragment()
        ShellSettingsHost.restorePreferenceRowFocus(parentFrag, popped?.prefKey) {
            binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        return true
    }

    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: Preference,
    ): Boolean {
        if (supportFragmentManager.isStateSaved) return false
        val fragmentName = pref.fragment ?: return false
        val fragment = supportFragmentManager.fragmentFactory.instantiate(classLoader, fragmentName)
        val backLabel = subScreenStack.lastOrNull()?.title
            ?: shellState.activeSettingsCategory?.let { category ->
                getString(ShellSettingsCatalog.descriptorFor(category).titleRes)
            }
            ?: getString(R.string.shell_subscreen_back)
        subScreenStack.addLast(
            SubScreenHeaderEntry(
                prefKey = pref.key ?: pref.fragment,
                title = pref.title,
                subtitle = pref.summary,
                backLabel = backLabel,
            ),
        )
        shellState = ShellNavigationState.pushSettingsSubScreen(shellState)
        syncRailFocusability()
        binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        val tx = supportFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
        currentPaneFragment()?.let(tx::hide)
        tx.add(R.id.shellPaneContainer, fragment, SUB_FRAGMENT_TAG)
            .addToBackStack(SUB_BACKSTACK_TAG)
            .commit()
        if (!supportFragmentManager.isStateSaved) {
            supportFragmentManager.executePendingTransactions()
        }

        updatePaneHeaders()
        updatePaneContainerPadding()
        ShellSettingsHost.focusFirstInPaneWhenReady(fragment) {
            binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        return true
    }

    override fun onMainFocused(section: MainSection) {
        if (shellState.focusZone != FocusZone.RAIL || shellState.activeSettingsCategory != null) return
        if (shellState.mainSection == section) return
        val transition = ShellNavigationState.selectMainSection(shellState, section, enter = false)
        shellState = transition.state
        if (transition.effect is ShellEffect.PersistLastUsedMainTab &&
            StartupTabPreference.isRememberTabEnabled(preferences)
        ) {
            StartupTabPreference.saveLastUsedMainTab(preferences, transition.effect.section.prefValue)
        }
        updateRailSelection()
        if (isCompact) updateCompactRail()
        scheduleDebouncedPaneMount()
    }

    override fun onMainClicked(section: MainSection) {
        cancelPendingPaneMount()
        val transition = ShellNavigationState.selectMainSection(shellState, section, enter = true)
        applyTransition(transition, focusRail = false, focusPane = true)
    }

    override fun onMainLongClicked(section: MainSection): Boolean {
        if (BuildConfig.DEBUG && section == MainSection.SETTINGS) {
            ShellSettingsHost.showDebugMenu(this)
            return true
        }
        return false
    }

    override fun onRailDpadRight(section: MainSection) {
        cancelPendingPaneMount()
        val transition = ShellNavigationState.selectMainSection(shellState, section, enter = true)
        applyTransition(
            transition,
            focusRail = false,
            focusPane = transition.state.focusZone == FocusZone.PANE,
        )
    }

    override fun onRailDpadDownFromEnd(): Boolean = binding.shellRememberTabRow.requestFocus()

    internal fun launchPlayerIntent(intent: Intent) {
        playerLauncher.launch(intent)
    }

    internal fun notifyPaneFocused() {
        if (shellState.focusZone != FocusZone.PANE) {
            shellState = ShellNavigationState.enterPane(shellState)
            syncRailFocusability()
        }
    }

    internal fun navigateToMainSection(section: MainSection, enterPane: Boolean = false) {
        cancelPendingPaneMount()
        val transition = ShellNavigationState.selectMainSection(shellState, section, enter = enterPane)
        applyTransition(
            transition,
            focusRail = !enterPane,
            focusPane = enterPane,
        )
    }

    internal fun openSettingsCategory(category: SettingsCategory) {
        cancelPendingPaneMount()
        val transition = ShellNavigationState.openSettingsCategory(shellState, category)
        applyTransition(transition, focusRail = false, focusPane = true)
    }

    private fun closeSettingsCategory() {
        cancelPendingPaneMount()
        clearSettingsSubBackstackIfAny()
        val transition = ShellNavigationState.closeSettingsCategory(shellState)
        val closedCategory = (transition.effect as? ShellEffect.CloseSettingsCategory)?.closedCategory
        shellState = transition.state
        syncRailFocusability()
        updatePaneHeaders()
        updatePaneContainerPadding()
        mountCurrentPane(
            focusFirstInPane = true,
            focusSettingsCategory = closedCategory,
        )
    }

    internal fun updateStorageDirectoryDepth(depth: Int) {
        shellState = ShellNavigationState.withStorageDirectoryDepth(shellState, depth)
    }

    internal fun updateNetworkBrowserState(active: Boolean, depth: Int) {
        shellState = ShellNavigationState.withNetworkBrowserState(shellState, active, depth)
    }

    internal fun updateOpenFolderState(active: Boolean, depth: Int) {
        shellState = ShellNavigationState.withOpenFolderTree(shellState, active, depth)
    }

    internal fun isCompactLayout(): Boolean = isCompact

    internal fun appUpdateManager(): AppUpdateManager = updateManager

    fun checkForHomeUpdatesOnce() {
        if (checkedForUpdatesThisSession) return
        checkedForUpdatesThisSession = true
        updateManager.checkForUpdates(
            showIfCurrent = false,
            respectIgnored = true,
            showProgress = false,
        )
    }

    private fun restoreOrInitState(savedInstanceState: Bundle?) {
        val restored = savedInstanceState?.readShellState()
        if (restored != null) {
            shellState = restored
            if (restored.settingsSubFragmentDepth > 0) {
                subScreenStack.addLast(savedInstanceState.readSubScreenHeaderEntry())
            }
        } else {
            shellState = ShellNavigationState.initialState(StartupTabPreference.resolveStartupTarget(preferences))
        }
    }

    private fun setupRailViews() {
        railAdapter = ShellRailAdapter(this)
        binding.shellRailList.layoutManager = TvWeightedLinearLayoutManager(this)
        binding.shellRailList.itemAnimator = null
        binding.shellRailList.setHasFixedSize(true)
        binding.shellRailList.adapter = railAdapter

        val versionLabel = getString(R.string.shell_version_label, BuildConfig.VERSION_NAME)
        binding.shellRailVersion.text = versionLabel
        binding.shellCompactVersion.text = versionLabel
        ShellSettingsHost.bindRememberTabToggle(
            binding = binding,
            preferences = preferences,
            currentSection = { shellState.mainSection },
            onFocusChanged = { hasFocus -> railAdapter.setActiveHighlightSuppressed(hasFocus) },
            onFocusRailEnd = {
                val pos = railAdapter.positionForMainSection(MainSection.SETTINGS)
                if (pos >= 0) {
                    ShellSettingsHost.focusRailPosition(binding.shellRailList, railAdapter, pos)
                }
            },
            onDpadRight = { onRailDpadRight(shellState.mainSection) },
        )
        ShellSettingsHost.bindSettingsBackButton(
            root = binding.root,
            onBack = { navigateSettingsBack() },
            onFocusPane = ::focusCurrentPane,
        )
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleShellBack()
                }
            },
        )
    }

    private fun handleShellBack() {
        val pane = currentPaneFragment()
        if (shellState.focusZone == FocusZone.PANE) {
            if ((pane as? ShellPaneStorageFragment)?.clearActiveSearchIfAny() == true) return
            if ((pane as? ShellPaneOpenFolderFragment)?.clearActiveSearchIfAny() == true) return
        }
        val transition = ShellNavigationState.onKey(shellState, ShellNavAction.BACK)
        when (transition.effect) {
            ShellEffect.ExitApp -> finish()
            ShellEffect.PopSettingsSubScreen -> popSettingsSubScreen()
            is ShellEffect.CloseSettingsCategory -> closeSettingsCategory()
            ShellEffect.StorageGoUp -> {
                val handled = (currentPaneFragment() as? ShellPaneStorageFragment)?.goUp() == true
                if (handled) {
                    shellState = transition.state
                } else {
                    returnFocusToRail()
                }
            }
            ShellEffect.NetworkGoUp,
            ShellEffect.CloseNetworkServer,
            -> {
                val handled = (currentPaneFragment() as? ShellPaneNetworkFragment)?.handleBackAction() == true
                if (!handled) {
                    shellState = ShellNavigationState.withNetworkBrowserState(shellState, active = false, depth = 0)
                    if (isCompact) {
                        finish()
                    } else {
                        returnFocusToRail()
                    }
                }
            }
            ShellEffect.OpenFolderGoUp,
            ShellEffect.CloseOpenFolderTree,
            -> {
                val handled = (currentPaneFragment() as? ShellPaneOpenFolderFragment)?.handleBackAction() == true
                if (handled) {
                    shellState = transition.state
                } else {
                    returnFocusToRail()
                }
            }
            else -> {
                if (isCompact && transition.state.focusZone == FocusZone.RAIL) {
                    finish()
                } else {
                    applyTransition(transition, focusRail = true, focusPane = false)
                }
            }
        }
    }

    private fun applyTransition(
        transition: ShellTransition,
        focusRail: Boolean,
        focusPane: Boolean,
    ) {
        shellState = transition.state
        if (transition.effect is ShellEffect.PersistLastUsedMainTab &&
            StartupTabPreference.isRememberTabEnabled(preferences)
        ) {
            StartupTabPreference.saveLastUsedMainTab(preferences, transition.effect.section.prefValue)
        }
        val nextKey = paneKeyFor(shellState)
        val paneChanged = lastRenderedPaneKey != nextKey || currentPaneFragment() == null

        syncRailFocusability()
        updateRailSelection()
        if (isCompact) updateCompactRail()
        if (paneChanged) {
            mountCurrentPane(focusFirstInPane = focusPane)
        } else if (focusPane) {
            updatePaneHeaders()
            updatePaneContainerPadding()
            focusCurrentPane()
        }
        if (focusRail && !isCompact) {
            focusActiveRailItem()
        }
    }

    private fun renderShellUi(
        mountPane: Boolean,
        restoreFocus: Boolean,
    ) {
        ShellSettingsHost.applyResponsiveLayout(binding, isCompact)
        syncRailFocusability()
        railAdapter.setInitialActive(shellState.mainSection)
        if (isCompact) updateCompactRail()
        updatePaneHeaders()
        updatePaneContainerPadding()
        if (mountPane) {
            mountCurrentPane(
                focusFirstInPane = restoreFocus && shellState.focusZone == FocusZone.PANE,
            )
        } else {
            lastRenderedPaneKey = paneKeyFor(shellState)
            if (shellState.focusZone == FocusZone.PANE) {
                restorePaneFocusAfterRecreate()
            }
        }
        if (!isCompact && shellState.focusZone == FocusZone.RAIL) {
            binding.shellRailList.post { focusActiveRailItem() }
        }
    }

    private fun restorePaneFocusAfterRecreate() {
        ShellSettingsHost.restorePaneFocusAfterRecreate(
            activity = this,
            binding = binding,
            isPaneFocused = { shellState.focusZone == FocusZone.PANE },
            currentFragment = ::currentPaneFragment,
        )
    }

    private fun clearSettingsSubBackstackIfAny() {
        subScreenStack.clear()
        if (supportFragmentManager.backStackEntryCount > 0) {
            if (!supportFragmentManager.isStateSaved) {
                supportFragmentManager.popBackStackImmediate(
                    SUB_BACKSTACK_TAG,
                    FragmentManager.POP_BACK_STACK_INCLUSIVE,
                )
            } else {
                supportFragmentManager.popBackStack(
                    SUB_BACKSTACK_TAG,
                    FragmentManager.POP_BACK_STACK_INCLUSIVE,
                )
            }
        }
    }

    private fun syncRailFocusability() {
        ShellSettingsHost.syncRailFocusability(binding, isCompact, shellState)
    }

    private fun scheduleDebouncedPaneMount() {
        cancelPendingPaneMount()
        val delayMs = if (supportFragmentManager.findFragmentByTag(paneKeyFor(shellState)) != null) {
            RAIL_HOVER_DEBOUNCE_CACHED_MS
        } else {
            RAIL_HOVER_DEBOUNCE_COLD_MS
        }
        val runnable = Runnable {
            pendingPaneMountRunnable = null
            if (!isFinishing && !isDestroyed) {
                mountCurrentPane(focusFirstInPane = false)
            }
        }
        pendingPaneMountRunnable = runnable
        binding.shellPaneContainer.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingPaneMount() {
        if (::binding.isInitialized) {
            pendingPaneMountRunnable?.let(binding.shellPaneContainer::removeCallbacks)
        }
        pendingPaneMountRunnable = null
    }

    private fun updateRailSelection() {
        railAdapter.submitMain(shellState.mainSection)
    }

    private fun updateCompactRail() {
        if (!isCompact) return
        ShellSettingsHost.populateCompactRail(
            binding = binding,
            state = shellState,
            onMainSelected = ::onMainClicked,
        )
    }

    private fun mountCurrentPane(
        focusFirstInPane: Boolean,
        focusSettingsCategory: SettingsCategory? = null,
    ) {
        val targetKey = paneKeyFor(shellState)
        if (lastRenderedPaneKey == targetKey && currentPaneFragment() != null) {
            updatePaneHeaders()
            updatePaneContainerPadding()
            if (focusFirstInPane) focusCurrentPane()
            return
        }
        clearSettingsSubBackstackIfAny()
        ShellSettingsHost.hideScrollbarThumb(binding)

        val activeCategory = if (shellState.mainSection == MainSection.SETTINGS) {
            shellState.activeSettingsCategory
        } else {
            null
        }
        lastRenderedPaneKey = targetKey

        if (focusFirstInPane) {
            binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        updatePaneHeaders()
        updatePaneContainerPadding()

        val fragment = commitShellPaneFragment(
            fragmentManager = supportFragmentManager,
            section = shellState.mainSection,
            targetKey = targetKey,
            activeCategory = activeCategory,
            focusSettingsCategory = focusSettingsCategory,
            settingsCategoryTag = SETTINGS_CATEGORY_TAG,
        )

        if (focusFirstInPane) {
            ShellSettingsHost.focusFirstInPaneWhenReady(fragment) {
                binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
        }
    }

    private fun focusCurrentPane() {
        ShellSettingsHost.focusFirstInPaneWhenReady(currentPaneFragment())
    }

    private fun updatePaneHeaders() {
        val topSub = subScreenStack.lastOrNull()
        ShellSettingsHost.updatePaneHeaders(
            binding = binding,
            state = shellState,
            subHeaderTitle = topSub?.title,
            subHeaderSubtitle = topSub?.subtitle,
            subHeaderBackLabel = topSub?.backLabel,
        )
    }

    private fun updatePaneContainerPadding() {
        ShellSettingsHost.applyPaneContainerPadding(binding, shellState)
    }

    private fun focusActiveRailItem() {
        val targetPos = railAdapter.positionForMainSection(shellState.mainSection)
        if (targetPos >= 0) {
            ShellSettingsHost.focusRailPosition(binding.shellRailList, railAdapter, targetPos)
        }
    }

    private fun currentPaneFragment(): Fragment? =
        findVisiblePaneFragment(supportFragmentManager)

    private fun hasPendingAppearanceChange(): Boolean =
        appearanceRefreshPending ||
            AppearanceTheme.currentCustomization(this) != appliedThemeCustomization ||
            UiScale.currentScalePercent(this) != appliedUiScale ||
            UiFont.currentValue(this) != appliedUiFont

    private fun scheduleRecreate() {
        if (recreateScheduled) return
        recreateScheduled = true
        binding.root.post {
            recreateScheduled = false
            if (!isFinishing && !isDestroyed) {
                recreate()
            }
        }
    }

    private fun scheduleHomeUpdateCheck() {
        homeUpdateRunnable?.let(binding.root::removeCallbacks)
        val runnable = Runnable {
            if (isResumedState) checkForHomeUpdatesOnce()
        }
        homeUpdateRunnable = runnable
        binding.root.postDelayed(runnable, HOME_UPDATE_CHECK_DELAY_MS)
    }
}

private fun paneKeyFor(state: ShellUiState): String =
    if (state.mainSection == MainSection.SETTINGS && state.activeSettingsCategory != null) {
        "settings:${state.activeSettingsCategory.name}"
    } else {
        "main:${state.mainSection.name}"
    }

private fun Bundle.readSubScreenHeaderEntry(): SubScreenHeaderEntry = SubScreenHeaderEntry(
    prefKey = getString(STATE_SUB_PREF_KEY),
    title = getCharSequence(STATE_SUB_TITLE),
    subtitle = getCharSequence(STATE_SUB_SUBTITLE),
    backLabel = getCharSequence(STATE_SUB_BACK_LABEL),
)
