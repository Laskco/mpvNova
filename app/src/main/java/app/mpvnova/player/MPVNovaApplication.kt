package app.mpvnova.player

import android.app.Application
import android.os.Looper
import android.os.Process
import androidx.preference.PreferenceManager.getDefaultSharedPreferences

private val nativePreloadLock = Any()
private var nativePreloadStarted = false
private var nativePreloadHighPriority = false
private var nativePreloadTid = 0

internal fun preloadNativeLibrariesAsync(highPriority: Boolean = false) {
    val shouldStart: Boolean
    synchronized(nativePreloadLock) {
        if (highPriority) {
            nativePreloadHighPriority = true
            if (nativePreloadTid != 0) {
                runCatching { Process.setThreadPriority(nativePreloadTid, Process.THREAD_PRIORITY_DEFAULT) }
            }
        }
        shouldStart = !nativePreloadStarted
        if (shouldStart) nativePreloadStarted = true
    }
    if (!shouldStart) return
    Thread(
        {
            val tid = Process.myTid()
            val runInBackground = synchronized(nativePreloadLock) {
                nativePreloadTid = tid
                !nativePreloadHighPriority
            }
            try {
                if (runInBackground) {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                    val boosted = synchronized(nativePreloadLock) { nativePreloadHighPriority }
                    if (boosted) {
                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                    }
                }
                ensureNativeLibrariesLoaded()
            } finally {
                synchronized(nativePreloadLock) {
                    nativePreloadTid = 0
                }
            }
        },
        "mpvNova-native-warm",
    ).apply {
        isDaemon = true
        start()
    }
}

/**
 * Process-wide setup. Diagnostics are wired here so they're alive before any
 * activity runs and stay alive across the whole process lifetime:
 *
 *   - [MPVLogRingBuffer]: collects mpv log lines for the support bundle
 *     and crash reports.
 *   - [CrashReporter]: catches uncaught exceptions on any thread and
 *     writes a one-shot report file the user can ship to us via the
 *     support-bundle export.
 *
 * Preference migrations run before activities can read settings. Disk writes
 * are asynchronous; nothing here touches the network.
 */
internal class MPVNovaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        MPVLogRingBuffer.install(this)
        val prefs = getDefaultSharedPreferences(this).apply {
            migrateRetiredPreferences()
            migratePreferredSubtitleOptIn()
        }
        if (!prefs.contains(PREF_AUDIO_PASSTHROUGH_MODE)) {
            prefs.edit().putString(PREF_AUDIO_PASSTHROUGH_MODE, AUDIO_PASSTHROUGH_OFF).apply()
        }
        if (!prefs.contains(PREF_AUDIO_PASSTHROUGH_CODECS)) {
            prefs.edit().putStringSet(PREF_AUDIO_PASSTHROUGH_CODECS, AUDIO_PASSTHROUGH_ALL_CODECS).apply()
        }
        val appContext = applicationContext
        Thread(
            {
                // Run asset sync at normal priority so an immediate external player launch
                // waiting on Utils.copyAssets() does not hit priority inversion.
                Utils.copyAssets(appContext)
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                createBackgroundPlaybackNotificationChannel(appContext)
                runCatching {
                    if (prefs.getBoolean(TmdbSettings.ENABLED, TmdbSettings.DEFAULT_ENABLED)) {
                        TmdbSettings.token(appContext)
                    }
                }
                runCatching {
                    SubtitleProviderSettings.isAnyProviderAvailable(appContext)
                }
            },
            "mpvNova-startup-warm",
        ).apply {
            isDaemon = true
            start()
        }
        // Defer loading libmpv.so / libplayer.so until the first frame is idle so cold start
        // doesn't contend with MainActivity layout inflation on 4-core TV CPUs.
        Looper.getMainLooper().queue.addIdleHandler {
            preloadNativeLibrariesAsync(highPriority = false)
            false
        }
    }
}
