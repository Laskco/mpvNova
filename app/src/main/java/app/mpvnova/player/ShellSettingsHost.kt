package app.mpvnova.player

import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.marginTop
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.mpvnova.player.databinding.ActivityMainBinding
import app.mpvnova.player.preferences.AdvancePreference
import app.mpvnova.player.preferences.AppearancePreference
import app.mpvnova.player.preferences.DeveloperPreference
import app.mpvnova.player.preferences.GeneralPreference
import app.mpvnova.player.preferences.NetworkPreference
import app.mpvnova.player.preferences.SupportPreference
import app.mpvnova.player.preferences.UIPreference
import app.mpvnova.player.preferences.VideoPreference

internal data class SubScreenHeaderEntry(
    val prefKey: String?,
    val title: CharSequence?,
    val subtitle: CharSequence?,
    val backLabel: CharSequence?,
    val rowOffset: Int? = null,
)

internal fun preferenceRowOffset(fragment: PreferenceFragmentCompat, pref: Preference): Int? {
    val list = fragment.listView ?: return null
    val adapter = list.adapter as? PreferenceGroup.PreferencePositionCallback ?: return null
    val position = adapter.getPreferenceAdapterPosition(pref)
    val manager = list.layoutManager as? LinearLayoutManager ?: return null
    val row = manager.findViewByPosition(position) ?: return null
    return manager.getDecoratedTop(row) - row.marginTop - list.paddingTop
}

@Suppress("TooManyFunctions")
internal object ShellSettingsHost {
    private const val COMPACT_WIDTH_DP = 680f
    private const val RAIL_WEIGHT = 0.25f
    private const val PANEL_WEIGHT = 0.75f
    private const val COMPACT_PILL_HEIGHT_DP = 44
    private const val COMPACT_PILL_GAP_DP = 6
    private const val COMPACT_PILL_TEXT_SP = 13f
    private const val PANEL_PADDING_FULL_DP = 24
    private const val PANEL_PADDING_COMPACT_DP = 12
    private const val DIVIDER_MARGIN_FULL_DP = 24
    private const val DIVIDER_MARGIN_COMPACT_DP = 16
    private const val SETTINGS_PREF_H_PAD_DP = 18
    private const val SETTINGS_PREF_B_PAD_DP = 10
    private const val APPEARANCE_H_PAD_DP = 24
    private const val APPEARANCE_B_PAD_DP = 10
    private const val FOCUS_RETRY_MAX_ATTEMPTS = 4
    private val PREF_LIST_CATEGORIES = setOf(
        SettingsCategory.GENERAL,
        SettingsCategory.VIDEO,
        SettingsCategory.NETWORK,
        SettingsCategory.PLAYER_UI,
        SettingsCategory.DEVELOPER,
        SettingsCategory.ADVANCED,
        SettingsCategory.SUPPORT_DIAGNOSTICS,
    )

    fun isCompactConfiguration(config: Configuration): Boolean {
        val widthDp = config.screenWidthDp.toFloat()
        return (widthDp > 0f && widthDp < COMPACT_WIDTH_DP) ||
            config.orientation == Configuration.ORIENTATION_PORTRAIT
    }

    fun createMainPaneFragment(
        section: MainSection,
        focusSettingsCategory: SettingsCategory? = null,
    ): Fragment = when (section) {
        MainSection.RECENT -> ShellPaneRecentFragment()
        MainSection.STORAGE -> ShellPaneStorageFragment()
        MainSection.NETWORK -> ShellPaneNetworkFragment()
        MainSection.OPEN_URL -> ShellPaneOpenUrlFragment()
        MainSection.SETTINGS -> ShellPaneSettingsOverviewFragment.newInstance(focusSettingsCategory)
    }

    fun createSettingsFragment(category: SettingsCategory): Fragment = when (category) {
        SettingsCategory.APPEARANCE -> AppearancePreference()
        SettingsCategory.GENERAL -> GeneralPreference()
        SettingsCategory.VIDEO -> VideoPreference()
        SettingsCategory.NETWORK -> NetworkPreference()
        SettingsCategory.PLAYER_UI -> UIPreference()
        SettingsCategory.DEVELOPER -> DeveloperPreference()
        SettingsCategory.ADVANCED -> AdvancePreference()
        SettingsCategory.SUPPORT_DIAGNOSTICS -> SupportPreference()
        SettingsCategory.APP_UPDATES -> ShellSettingsAppUpdatesFragment()
        SettingsCategory.RELEASE_NOTES_HISTORY -> ShellSettingsReleaseNotesFragment()
        SettingsCategory.SUPPORT_MPVNOVA -> ShellSettingsSupportMpvNovaFragment()
        SettingsCategory.ABOUT_MPVNOVA -> ShellSettingsAboutFragment()
    }

    fun applyResponsiveLayout(
        binding: ActivityMainBinding,
        compact: Boolean,
    ) {
        val context = binding.root.context
        binding.shellRoot.orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.shellRailColumn.isVisible = !compact
        binding.shellCompactTopBar.isVisible = compact

        if (!compact) {
            val railParams = binding.shellRailColumn.layoutParams as LinearLayout.LayoutParams
            railParams.width = 0
            railParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            railParams.weight = RAIL_WEIGHT
            binding.shellRailColumn.layoutParams = railParams
        }

        val dividerParams = binding.shellDivider.layoutParams as LinearLayout.LayoutParams
        val panelParams = binding.shellPanelWrapper.layoutParams as LinearLayout.LayoutParams
        if (compact) {
            val hMargin = DIVIDER_MARGIN_COMPACT_DP.dpToPx(context)
            dividerParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            dividerParams.height = 1.dpToPx(context)
            dividerParams.setMargins(hMargin, 0, hMargin, 0)

            panelParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            panelParams.height = 0
            panelParams.weight = 1f
            val pad = PANEL_PADDING_COMPACT_DP.dpToPx(context)
            binding.shellPanelWrapper.setPadding(pad, pad, pad, pad)
        } else {
            val vMargin = DIVIDER_MARGIN_FULL_DP.dpToPx(context)
            dividerParams.width = 1.dpToPx(context)
            dividerParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            dividerParams.setMargins(0, vMargin, 0, vMargin)

            panelParams.width = 0
            panelParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            panelParams.weight = PANEL_WEIGHT
            val pad = PANEL_PADDING_FULL_DP.dpToPx(context)
            binding.shellPanelWrapper.setPadding(pad, pad, pad, pad)
        }
        binding.shellDivider.layoutParams = dividerParams
        binding.shellPanelWrapper.layoutParams = panelParams
    }

    fun populateCompactRail(
        binding: ActivityMainBinding,
        state: ShellUiState,
        onMainSelected: (MainSection) -> Unit,
    ) {
        val context = binding.root.context
        val container = binding.shellCompactRailContainer
        val entries = ShellMainCatalog.entries
        var activePill: View? = null

        if (container.childCount == entries.size) {
            val activeColor = resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
            val dimColor = resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
            entries.forEachIndexed { index, entry ->
                val pill = container.getChildAt(index)
                val active = entry.section == state.mainSection
                pill.isActivated = active
                (pill as? TextView)?.setTextColor(if (active) activeColor else dimColor)
                if (active) activePill = pill
            }
        } else {
            container.removeAllViews()
            val gapPx = COMPACT_PILL_GAP_DP.dpToPx(context)
            entries.forEachIndexed { index, entry ->
                val active = entry.section == state.mainSection
                val pill = createCompactPill(
                    context = context,
                    label = context.getString(entry.titleRes),
                    active = active,
                    hasMarginEnd = index < entries.lastIndex,
                    gapPx = gapPx,
                ) { onMainSelected(entry.section) }
                if (active) activePill = pill
                container.addView(pill)
            }
            applyShellTextTreatment(container)
        }
        activePill?.let { target ->
            scrollCompactPillIntoView(binding.shellCompactRailScroll, target)
        }
    }

    fun focusFirstInPane(fragment: Fragment?): Boolean {
        if (fragment == null || !fragment.isAdded) return false
        return when (fragment) {
            is ShellFocusablePane -> fragment.focusFirstPaneTarget()
            is AppearancePreference -> fragment.focusInitialTarget()
            is PreferenceFragmentCompat -> focusFirstPreferenceRow(fragment)
            else -> false
        }
    }

    fun focusFirstInPaneWhenReady(
        fragment: Fragment?,
        onDone: () -> Unit = {},
    ) {
        if (fragment == null || !fragment.isAdded) {
            onDone()
            return
        }
        val root = fragment.view
        if (root == null) {
            onDone()
            return
        }
        if (fragment is PreferenceFragmentCompat) {
            focusFirstPreferenceRowWhenReady(fragment, attemptsLeft = FOCUS_RETRY_MAX_ATTEMPTS, onDone = onDone)
            return
        }
        if (root.isLaidOut) {
            focusFirstInPane(fragment)
            onDone()
            return
        }
        root.doOnPreDraw {
            if (fragment.isAdded) {
                focusFirstInPane(fragment)
            }
            onDone()
        }
    }

    fun restorePreferenceRowFocus(
        fragment: Fragment?,
        prefKey: String?,
        rowOffset: Int? = null,
        onDone: () -> Unit = {},
    ) {
        val prefFragment = fragment as? PreferenceFragmentCompat ?: run {
            onDone()
            return
        }
        restorePreferenceRowFocusWhenReady(
            fragment = prefFragment,
            prefKey = prefKey,
            attemptsLeft = FOCUS_RETRY_MAX_ATTEMPTS,
            rowOffset = rowOffset,
            onDone = onDone,
        )
    }

    private fun focusFirstPreferenceRowWhenReady(
        fragment: PreferenceFragmentCompat,
        attemptsLeft: Int,
        onDone: () -> Unit,
    ) {
        val recycler = fragment.listView ?: run {
            onDone()
            return
        }
        val existing = findFirstSelectableChild(recycler)
        if (existing != null && existing.requestFocus()) {
            onDone()
            return
        }
        if (attemptsLeft <= 0) {
            onDone()
            return
        }
        recycler.doOnPreDraw {
            if (!fragment.isAdded) {
                onDone()
                return@doOnPreDraw
            }
            val ready = findFirstSelectableChild(recycler)
            if (ready != null && ready.requestFocus()) {
                onDone()
            } else {
                recycler.post {
                    if (fragment.isAdded) {
                        focusFirstPreferenceRowWhenReady(fragment, attemptsLeft - 1, onDone)
                    } else {
                        onDone()
                    }
                }
            }
        }
    }

    private fun restorePreferenceRowFocusWhenReady(
        fragment: PreferenceFragmentCompat,
        prefKey: String?,
        attemptsLeft: Int,
        onDone: () -> Unit,
        rowOffset: Int? = null,
    ) {
        val recycler = fragment.listView
        val screen = fragment.preferenceScreen
        if (recycler == null || screen == null) {
            onDone()
            return
        }
        val flattened = buildList { collectVisiblePreferences(screen, this) }
        val targetIndex = findPreferenceAdapterPosition(flattened, prefKey)
        if (targetIndex < 0) {
            onDone()
            return
        }
        val existing = recycler.findViewHolderForAdapterPosition(targetIndex)?.itemView
        if (rowOffset == null && existing != null && existing.isFocusable && existing.requestFocus()) {
            onDone()
            return
        }
        val layoutManager = recycler.layoutManager as? LinearLayoutManager
        if (layoutManager != null) {
            recycler.stopScroll()
            layoutManager.scrollToPositionWithOffset(targetIndex, rowOffset ?: 0)
        } else {
            recycler.scrollToPosition(targetIndex)
        }
        if (attemptsLeft <= 0) {
            onDone()
            return
        }
        recycler.doOnPreDraw {
            if (!fragment.isAdded) {
                onDone()
                return@doOnPreDraw
            }
            val holder = recycler.findViewHolderForAdapterPosition(targetIndex)?.itemView
            if (holder != null && holder.requestFocus()) {
                onDone()
            } else {
                recycler.post {
                    if (fragment.isAdded) {
                        restorePreferenceRowFocusWhenReady(fragment, prefKey, attemptsLeft - 1, onDone)
                    } else {
                        onDone()
                    }
                }
            }
        }
    }

    private fun collectVisiblePreferences(
        group: PreferenceGroup,
        out: MutableList<Preference>,
    ) {
        for (i in 0 until group.preferenceCount) {
            val child = group.getPreference(i)
            if (!child.isVisible) continue
            out.add(child)
            if (child is PreferenceGroup) {
                collectVisiblePreferences(child, out)
            }
        }
    }

    private fun findPreferenceAdapterPosition(
        preferences: List<Preference>,
        prefKey: String?,
    ): Int {
        val matched = if (prefKey != null) {
            preferences.indexOfFirst { it.key == prefKey || it.fragment == prefKey }
        } else {
            -1
        }
        return if (matched >= 0) {
            matched
        } else {
            preferences.indexOfFirst { it.isSelectable }
        }
    }

    fun applyWindowInsets(binding: ActivityMainBinding) {
        ViewCompat.setOnApplyWindowInsetsListener(binding.shellRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
            )
            insets
        }
    }

    fun applyPaneContainerPadding(binding: ActivityMainBinding, state: ShellUiState) {
        val context = binding.root.context
        val category = if (state.mainSection == MainSection.SETTINGS) state.activeSettingsCategory else null
        val isPrefList = category != null && category in PREF_LIST_CATEGORIES
        val isAppearance = category == SettingsCategory.APPEARANCE
        when {
            isPrefList -> {
                val h = SETTINGS_PREF_H_PAD_DP.dpToPx(context)
                val b = SETTINGS_PREF_B_PAD_DP.dpToPx(context)
                binding.shellPaneContainer.setPadding(h, 0, h, b)
            }
            isAppearance -> {
                val h = APPEARANCE_H_PAD_DP.dpToPx(context)
                val b = APPEARANCE_B_PAD_DP.dpToPx(context)
                binding.shellPaneContainer.setPadding(h, 0, h, b)
            }
            else -> binding.shellPaneContainer.setPadding(0, 0, 0, 0)
        }
    }

    fun hideScrollbarThumb(binding: ActivityMainBinding) {
        TvScrollbars.resetThumb(binding.settingsScrollbarThumb)
        binding.settingsScrollbarThumb.scaleY = 1f
    }

    fun syncRailFocusability(
        binding: ActivityMainBinding,
        isCompact: Boolean,
        state: ShellUiState,
    ) {
        val blockRail = !isCompact && state.focusZone == FocusZone.PANE
        val desired = if (blockRail) {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        if (binding.shellRailColumn.descendantFocusability != desired) {
            binding.shellRailColumn.descendantFocusability = desired
        }
        if (binding.shellRailList.descendantFocusability != desired) {
            binding.shellRailList.descendantFocusability = desired
        }
    }

    fun updatePaneHeaders(
        binding: ActivityMainBinding,
        state: ShellUiState,
        subHeaderTitle: CharSequence?,
        subHeaderSubtitle: CharSequence?,
        subHeaderBackLabel: CharSequence?,
    ) {
        val context = binding.root.context
        val activeCategory = if (state.mainSection == MainSection.SETTINGS) {
            state.activeSettingsCategory
        } else {
            null
        }
        val showSubHeader = activeCategory != null
        binding.shellSubHeader.isVisible = showSubHeader
        binding.root.findViewById<View>(R.id.settings_back_focus_target)?.isVisible = showSubHeader
        updateSubHeaderSponsorAction(binding, activeCategory, showSubHeader, state.settingsSubFragmentDepth)

        if (activeCategory == null) return
        if (state.settingsSubFragmentDepth > 0) {
            binding.shellSubHeaderTitle.text = subHeaderTitle
            binding.shellSubHeaderSubtitle.text = subHeaderSubtitle
            binding.shellSubHeaderSubtitle.isVisible = !subHeaderSubtitle.isNullOrBlank()
            binding.shellSubHeaderBackLabel.text = subHeaderBackLabel
                ?: context.getString(ShellSettingsCatalog.descriptorFor(activeCategory).titleRes)
        } else {
            val descriptor = ShellSettingsCatalog.descriptorFor(activeCategory)
            binding.shellSubHeaderTitle.setText(descriptor.titleRes)
            binding.shellSubHeaderSubtitle.setText(descriptor.summaryRes)
            binding.shellSubHeaderSubtitle.isVisible = true
            binding.shellSubHeaderBackLabel.setText(R.string.shell_nav_settings)
        }
    }

    fun restorePaneFocusAfterRecreate(
        activity: android.app.Activity,
        binding: ActivityMainBinding,
        isPaneFocused: () -> Boolean,
        currentFragment: () -> Fragment?,
    ) {
        binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        binding.shellPaneContainer.post {
            if (activity.isFinishing || activity.isDestroyed || !isPaneFocused()) {
                binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                return@post
            }
            val frag = currentFragment()
            val unblock = {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    binding.shellSubHeader.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                }
            }
            if (frag is PreferenceFragmentCompat) {
                if (frag.view?.findFocus() != null) {
                    unblock()
                } else {
                    restorePreferenceRowFocus(frag, null, onDone = unblock)
                }
            } else {
                focusFirstInPaneWhenReady(frag, unblock)
            }
        }
    }

    fun focusRailPosition(
        recycler: RecyclerView,
        railAdapter: ShellRailAdapter,
        position: Int,
    ) {
        val holder = recycler.findViewHolderForAdapterPosition(position)
        if (holder != null) {
            railAdapter.suppressFocusCallbacks = true
            try {
                holder.itemView.requestFocus()
            } finally {
                railAdapter.suppressFocusCallbacks = false
            }
            return
        }
        recycler.scrollToPosition(position)
        recycler.post {
            railAdapter.suppressFocusCallbacks = true
            try {
                recycler.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
            } finally {
                railAdapter.suppressFocusCallbacks = false
            }
        }
    }

    fun bindSettingsBackButton(
        root: View,
        onBack: () -> Unit,
        onFocusPane: () -> Unit,
        onLeftToRail: () -> Unit,
    ) {
        root.findViewById<View>(R.id.settings_back_focus_target)?.apply {
            setOnClickListener { onBack() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                        onFocusPane()
                        true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                        onLeftToRail()
                        true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> focusSubHeaderSponsorAction(root)
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> true
                    else -> false
                }
            }
        }
    }

    fun showDebugMenu(activity: android.app.Activity) {
        if (!BuildConfig.DEBUG) return
        val items = arrayOf("CodecInfoActivity")
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setItems(items) { dialog, idx ->
                dialog.dismiss()
                val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .setClassName(activity, "${activity.packageName}.${items[idx]}")
                activity.startActivity(intent)
            }
            .show()
    }

    @Suppress("LongParameterList")
    fun bindRememberTabToggle(
        binding: ActivityMainBinding,
        preferences: android.content.SharedPreferences,
        currentSection: () -> MainSection,
        onFocusChanged: (Boolean) -> Unit,
        onFocusRailEnd: () -> Unit,
        onDpadRight: () -> Unit,
        onToggled: (Boolean) -> Unit = {},
    ) {
        val row = binding.shellRememberTabRow
        val label = binding.shellRememberTabLabel
        val toggle = binding.shellRememberTabSwitch
        val context = row.context

        fun renderState(enabled: Boolean) {
            toggle.isChecked = enabled
            val color = if (enabled) {
                resolveAttrOrColor(context, R.attr.mpvTextPrimary, R.color.tv_text)
            } else {
                resolveAttrOrColor(context, R.attr.mpvTextDim, R.color.tv_text_dim)
            }
            label.setTextColor(color)
        }

        renderState(StartupTabPreference.isRememberTabEnabled(preferences))
        row.setOnFocusChangeListener { _, hasFocus -> onFocusChanged(hasFocus) }
        row.setOnClickListener {
            val next = !StartupTabPreference.isRememberTabEnabled(preferences)
            StartupTabPreference.setRememberTabEnabled(
                prefs = preferences,
                enabled = next,
                currentSectionValue = currentSection().prefValue,
            )
            onToggled(next)
            renderState(next)
        }
        row.setOnKeyListener { _, keyCode, event ->
            if (event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                    onFocusRailEnd()
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    onDpadRight()
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                -> true
                else -> false
            }
        }
    }

    private fun focusFirstPreferenceRow(fragment: PreferenceFragmentCompat): Boolean {
        val recycler = fragment.listView ?: return false
        val existing = findFirstSelectableChild(recycler)
        if (existing != null && existing.requestFocus()) return true
        focusFirstPreferenceRowWhenReady(fragment, attemptsLeft = FOCUS_RETRY_MAX_ATTEMPTS) {}
        return true
    }

    private fun findFirstSelectableChild(recycler: RecyclerView): View? {
        return (0 until recycler.childCount)
            .asSequence()
            .map { recycler.getChildAt(it) }
            .firstOrNull { it.isFocusable && it.isEnabled && it.isVisible }
    }

    private fun createCompactPill(
        context: android.content.Context,
        label: String,
        active: Boolean,
        hasMarginEnd: Boolean,
        gapPx: Int,
        onClick: () -> Unit,
    ): TextView {
        return ShellChipButton(context).apply {
            text = label
            isFocusable = true
            isClickable = true
            isActivated = active
            textSize = COMPACT_PILL_TEXT_SP
            minHeight = COMPACT_PILL_HEIGHT_DP.dpToPx(context)
            minimumHeight = minHeight
            stateListAnimator = null
            setBackgroundResource(R.drawable.bg_shell_chip)
            setTextColor(
                resolveAttrOrColor(
                    context,
                    if (active) R.attr.mpvTextPrimary else R.attr.mpvTextDim,
                    if (active) R.color.tv_text else R.color.tv_text_dim,
                ),
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                COMPACT_PILL_HEIGHT_DP.dpToPx(context),
            ).apply {
                if (hasMarginEnd) marginEnd = gapPx
            }
            setOnClickListener { onClick() }
        }
    }

    private fun scrollCompactPillIntoView(scroll: HorizontalScrollView, target: View) {
        scroll.post {
            val targetCenter = target.left + target.width / 2
            val scrollX = (targetCenter - scroll.width / 2).coerceAtLeast(0)
            scroll.smoothScrollTo(scrollX, 0)
        }
    }
}

internal fun findVisiblePaneFragment(fragmentManager: androidx.fragment.app.FragmentManager): Fragment? =
    fragmentManager.fragments.lastOrNull {
        it.id == R.id.shellPaneContainer && !it.isHidden
    }

@Suppress("LongParameterList")
internal fun commitShellPaneFragment(
    fragmentManager: androidx.fragment.app.FragmentManager,
    section: MainSection,
    targetKey: String,
    activeCategory: SettingsCategory?,
    focusSettingsCategory: SettingsCategory?,
    subFragmentTag: String?,
): Fragment {
    val tx = fragmentManager.beginTransaction().setReorderingAllowed(true)
    val fragment = if (activeCategory != null) {
        commitSettingsCategoryFragment(fragmentManager, tx, targetKey, activeCategory, subFragmentTag)
    } else {
        if (section == MainSection.SETTINGS) {
            removeSettingsCategoryFragments(fragmentManager, tx, keepTag = null)
        }
        commitMainTabFragment(fragmentManager, tx, section, targetKey, focusSettingsCategory)
    }
    if (!fragmentManager.isStateSaved) {
        tx.commitNow()
    } else {
        tx.commitAllowingStateLoss()
    }
    return fragment
}

private fun commitSettingsCategoryFragment(
    fragmentManager: androidx.fragment.app.FragmentManager,
    tx: androidx.fragment.app.FragmentTransaction,
    targetKey: String,
    activeCategory: SettingsCategory,
    subFragmentTag: String?,
): Fragment {
    val activeSub = subFragmentTag?.let { tag ->
        fragmentManager.fragments.lastOrNull { it.id == R.id.shellPaneContainer && it.tag == tag }
    }
    if (activeSub != null) {
        hideVisiblePaneFragments(fragmentManager, tx, excludeA = activeSub, excludeB = null)
        showPaneFragment(tx, activeSub)
        return activeSub
    }
    removeSettingsCategoryFragments(fragmentManager, tx, keepTag = targetKey)
    val existing = fragmentManager.findFragmentByTag(targetKey)
    hideVisiblePaneFragments(fragmentManager, tx, excludeA = existing, excludeB = null)
    return if (existing != null) {
        showPaneFragment(tx, existing)
        existing
    } else {
        ShellSettingsHost.createSettingsFragment(activeCategory).also { created ->
            tx.add(R.id.shellPaneContainer, created, targetKey)
        }
    }
}

private fun commitMainTabFragment(
    fragmentManager: androidx.fragment.app.FragmentManager,
    tx: androidx.fragment.app.FragmentTransaction,
    section: MainSection,
    targetKey: String,
    focusSettingsCategory: SettingsCategory?,
): Fragment {
    val existingMain = fragmentManager.findFragmentByTag(targetKey)
    hideVisiblePaneFragments(fragmentManager, tx, excludeA = existingMain, excludeB = null)
    return if (existingMain != null) {
        if (existingMain is ShellPaneSettingsOverviewFragment) {
            existingMain.setTargetCategory(focusSettingsCategory)
        }
        showPaneFragment(tx, existingMain)
        existingMain
    } else {
        ShellSettingsHost.createMainPaneFragment(section, focusSettingsCategory)
            .also { created -> tx.add(R.id.shellPaneContainer, created, targetKey) }
    }
}

private fun removeSettingsCategoryFragments(
    fragmentManager: androidx.fragment.app.FragmentManager,
    tx: androidx.fragment.app.FragmentTransaction,
    keepTag: String?,
) {
    fragmentManager.fragments
        .filter { it.id == R.id.shellPaneContainer && it.tag?.startsWith("settings:") == true && it.tag != keepTag }
        .forEach(tx::remove)
}

private fun showPaneFragment(tx: androidx.fragment.app.FragmentTransaction, fragment: Fragment) {
    (fragment.view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    tx.show(fragment)
}

private fun hideVisiblePaneFragments(
    fragmentManager: androidx.fragment.app.FragmentManager,
    tx: androidx.fragment.app.FragmentTransaction,
    excludeA: Fragment?,
    excludeB: Fragment?,
) {
    fragmentManager.fragments
        .filter {
            it.id == R.id.shellPaneContainer &&
                it !== excludeA &&
                it !== excludeB &&
                !it.isHidden
        }
        .forEach { hidden ->
            (hidden.view as? ViewGroup)?.let { root ->
                root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                if (root.hasFocus()) root.clearFocus()
            }
            tx.hide(hidden)
        }
}

private fun updateSubHeaderSponsorAction(
    binding: ActivityMainBinding,
    activeCategory: SettingsCategory?,
    showSubHeader: Boolean,
    subFragmentDepth: Int,
) {
    val show = showSubHeader &&
        activeCategory == SettingsCategory.SUPPORT_MPVNOVA &&
        subFragmentDepth == 0
    binding.shellSubHeaderSponsorBtn.isVisible = show
}

private fun focusSubHeaderSponsorAction(root: View): Boolean {
    root.findViewById<View>(R.id.shellSubHeaderSponsorBtn)
        ?.takeIf { it.isVisible && it.isFocusable }
        ?.requestFocus()
    return true
}
