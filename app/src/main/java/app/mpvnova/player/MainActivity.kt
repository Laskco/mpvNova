package app.mpvnova.player

import android.content.SharedPreferences
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.preference.PreferenceManager
import app.mpvnova.player.preferences.AppUpdateManager

private val HOME_RECREATE_PREF_KEYS = setOf(
    "material_you_theming",
    UiFont.PREF_KEY,
    UiScale.PREF_KEY,
) + AppearanceTheme.RECREATE_PREF_KEYS

class MainActivity : AppCompatActivity(R.layout.activity_main) {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    private val updateManagerDelegate = lazy { AppUpdateManager(this) }
    private val updateManager by updateManagerDelegate
    private var checkedForUpdatesThisSession = false
    private var appliedThemeCustomization = ColorThemeCustomization.DEFAULT
    private var appliedUiScale = UiScale.DEFAULT_SCALE_PERCENT
    private lateinit var preferences: SharedPreferences
    private var appearanceRefreshPending = false
    private val appearancePreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in HOME_RECREATE_PREF_KEYS)
                appearanceRefreshPending = true
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        preferences = PreferenceManager.getDefaultSharedPreferences(this)
        appliedUiScale = UiScale.currentScalePercent(this)
        AppearanceTheme.applyFilePicker(this)
        appliedThemeCustomization = AppearanceTheme.currentCustomization(this)
        super.onCreate(savedInstanceState)
        preferences.registerOnSharedPreferenceChangeListener(appearancePreferenceListener)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        supportActionBar?.setTitle(R.string.mpv_activity)

        if (savedInstanceState == null) {
            with (supportFragmentManager.beginTransaction()) {
                setReorderingAllowed(true)
                add(R.id.fragment_container_view, MainScreenFragment())
                commit()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (appearanceRefreshPending ||
            AppearanceTheme.currentCustomization(this) != appliedThemeCustomization ||
            UiScale.currentScalePercent(this) != appliedUiScale) {
            appearanceRefreshPending = false
            recreate()
            return
        }
        if (updateManagerDelegate.isInitialized()) {
            updateManager.resumePendingInstallIfAllowed()
        }
    }

    override fun onDestroy() {
        preferences.unregisterOnSharedPreferenceChangeListener(appearancePreferenceListener)
        super.onDestroy()
    }

    fun checkForHomeUpdatesOnce() {
        if (checkedForUpdatesThisSession)
            return
        checkedForUpdatesThisSession = true
        updateManager.checkForUpdates(
            showIfCurrent = false,
            respectIgnored = true,
            showProgress = false
        )
    }
}
