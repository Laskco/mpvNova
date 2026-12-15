package app.mpvnova.player.preferences

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.preference.PreferenceManager
import app.mpvnova.player.BuildConfig
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

object AppUpdateAvailability {
    const val DEFAULT_PEEK_MAX_AGE_MS = 30L * 60L * 1000L
    private const val FAILED_PEEK_COOLDOWN_MS = 10L * 60L * 1000L
    private const val PEEK_THREAD_NAME = "mpvNova-update-peek"
    private const val HISTORY_THREAD_NAME = "mpvNova-release-history"

    @Volatile private var latestRelease: ReleaseInfo? = null
    @Volatile private var lastCheckedAtMs: Long = 0L
    @Volatile private var lastAttemptAtMs: Long = 0L
    @Volatile private var lastHistoryFetchedAtMs: Long = 0L
    private val peekInFlight = AtomicBoolean(false)
    private val historyInFlight = AtomicBoolean(false)
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull()
    }

    @Suppress("UNUSED_PARAMETER")
    internal fun availableUpdate(context: Context): ReleaseInfo? {
        return latestRelease?.takeIf {
            isRemoteNewer(it.tagName, normalizedVersion(BuildConfig.VERSION_NAME))
        }
    }

    internal fun isIgnored(context: Context, release: ReleaseInfo): Boolean {
        val ignoredTag = defaultPreferences(context).getString(IGNORED_UPDATE_TAG_KEY, null)
        return versionsMatch(ignoredTag, release.tagName)
    }

    internal fun recordRelease(release: ReleaseInfo) {
        latestRelease = release
        lastCheckedAtMs = currentElapsedRealtimeMs()
        notifyStateChanged()
    }

    internal fun ignoreRelease(context: Context, release: ReleaseInfo) {
        defaultPreferences(context)
            .edit()
            .putString(IGNORED_UPDATE_TAG_KEY, release.tagName)
            .apply()
        notifyStateChanged()
    }

    fun notifyStateChanged() {
        val handler = mainHandler
        val isMainThread = handler != null &&
            runCatching { Looper.myLooper() == handler.looper }.getOrDefault(false)
        if (handler == null || isMainThread) {
            notifyListeners()
        } else {
            handler.post(::notifyListeners)
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun checkSilentlyIfStale(context: Context, maxAgeMs: Long = DEFAULT_PEEK_MAX_AGE_MS) {
        val elapsedMs = currentElapsedRealtimeMs()
        if (latestRelease != null && elapsedMs - lastCheckedAtMs < maxAgeMs) return
        if (latestRelease == null && lastAttemptAtMs > 0L && elapsedMs - lastAttemptAtMs < FAILED_PEEK_COOLDOWN_MS) {
            return
        }
        if (!peekInFlight.compareAndSet(false, true)) return

        val appContext = context.applicationContext
        var threadStarted = false
        try {
            Thread(
                {
                    try {
                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                        runCatching {
                            fetchLatestReleaseForContext(appContext)
                        }.onSuccess(::recordRelease)
                    } finally {
                        lastAttemptAtMs = currentElapsedRealtimeMs()
                        peekInFlight.set(false)
                    }
                },
                PEEK_THREAD_NAME,
            ).apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
                threadStarted = true
            }
        } finally {
            if (!threadStarted) {
                peekInFlight.set(false)
            }
        }
    }

    fun refreshReleaseHistoryIfNeeded(
        context: Context,
        force: Boolean = false,
        maxAgeMs: Long = DEFAULT_PEEK_MAX_AGE_MS,
    ) {
        val elapsedMs = currentElapsedRealtimeMs()
        if (!force && lastHistoryFetchedAtMs > 0L && elapsedMs - lastHistoryFetchedAtMs < maxAgeMs) return
        if (!historyInFlight.compareAndSet(false, true)) return

        val appContext = context.applicationContext
        var threadStarted = false
        try {
            Thread(
                {
                    try {
                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                        val updated = runCatching {
                            fetchRecentReleasesForContext(appContext)
                        }.getOrDefault(false)
                        if (updated) {
                            lastHistoryFetchedAtMs = currentElapsedRealtimeMs()
                            notifyStateChanged()
                        }
                    } finally {
                        historyInFlight.set(false)
                    }
                },
                HISTORY_THREAD_NAME,
            ).apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
                threadStarted = true
            }
        } finally {
            if (!threadStarted) {
                historyInFlight.set(false)
            }
        }
    }

    private fun defaultPreferences(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    private fun notifyListeners() {
        listeners.forEach { it.invoke() }
    }

    private fun currentElapsedRealtimeMs(): Long =
        runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
}
