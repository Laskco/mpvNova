package app.mpvnova.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.atomic.AtomicBoolean

private val recentHistoryPrefetched = AtomicBoolean(false)

private fun prefetchRecentHistoryAsync(context: Context) {
    if (!recentHistoryPrefetched.compareAndSet(false, true)) return
    val appContext = context.applicationContext
    RecentHistoryStore.ioExecutor.execute {
        runCatching { RecentHistoryStore.loadAll(appContext, reconcileWatchLater = true) }
    }
}

class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Warm Recent history and storage volumes in parallel with MainActivity handoff.
        prefetchRecentHistoryAsync(applicationContext)
        StorageVolumesHelper.prefetchAsync(applicationContext)
        launchHome()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        launchHome()
    }

    @Suppress("DEPRECATION")
    private fun launchHome() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
        finish()
        overridePendingTransition(0, 0)
    }
}
