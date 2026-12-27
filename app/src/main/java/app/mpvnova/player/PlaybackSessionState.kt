package app.mpvnova.player

import android.os.Handler
import android.os.Looper

internal class PlaybackSessionState(
    onPeriodicSaveTick: () -> Unit,
) {
    // File replacement synchronization.
    val fileReplacementLock = Any()
    var pendingReplacementEntryId: Long? = null
    @Volatile
    var fileReplacementGeneration = 0L
    // Stay armed across intermediate files until the requested entry actually starts.
    @Volatile
    var suppressEndFileFinishForReplace = false

    // On-load & automatic subtitle command queues.
    val onloadCommands = mutableListOf<Array<String>>()
    val automaticSubtitleCommands = mutableListOf<Array<String>>()

    // Resume & watch-later coordination.
    // Don't read Activity.intent for resume saves — onNewIntent can swap
    // files while the Activity stays alive.
    var currentResumeSource: String? = null
    var cachedResumeIdentitySource: String? = null
    var cachedResumeIdentity: ResumeIdentity? = null
    // Start position from intent/resume table — rechecked at FILE_LOADED
    // for near-end positions that slipped through parseIntentExtras.
    var pendingStartPositionMs = 0L
    // 0 = no restore happened. Drives the "Resumed from X:XX" toast.
    var pendingResumeToastMs = 0L
    // True when the launcher explicitly requested playback from the beginning (e.g. "Play from start").
    var explicitStartFromBeginning = false
    @Volatile
    var lastStartedMpvPath: String? = null
    @Volatile
    var suppressWatchLaterResumeForNextLoad = false
    @Volatile
    var savedResumePlaybackOption: Boolean? = null

    // Playback lifecycle & external result snapshot.
    var playbackHasStarted = false
    var playbackEnded = false
    // External-player result state. MPV_EVENT_END_FILE can also mean an early
    // stream failure, so completion is only true when position is near duration.
    var playbackCompletionReached = false
    @Volatile
    var outroSkipCompletedFile = false
    @Volatile
    var outroSkipDurationMs = 0L
    var resultPositionMs = -1L
    var resultDurationMs = 0L

    // Periodic position saving.
    var shouldSavePosition = false
    var lastPeriodicSavedPositionSec = Int.MIN_VALUE
    val periodicSaveHandler = Handler(Looper.getMainLooper())
    val periodicSaveRunnable: Runnable = object : Runnable {
        override fun run() {
            onPeriodicSaveTick()
            periodicSaveHandler.postDelayed(this, PERIODIC_SAVE_INTERVAL_MS)
        }
    }

    // Local auto-next & replacement policy.
    var localAutoNextDirectoryMode: String? = null
    var localAutoNextLaunch: LocalAutoNextLaunch? = null
    var newIntentReplace = false

    // Internal shell recent history tracking (null for external launches).
    @Volatile
    var recentOrigin: RecentOrigin? = null
    @Volatile
    var keepNetworkProgress = false
    @Volatile
    var recentLaunchTarget: String? = null
    @Volatile
    var recentSourceLabel: String? = null
    @Volatile
    var recentDisplayTitle: String? = null
    @Volatile
    var recentWatchLaterPath: String? = null
    @Volatile
    var recentHistoryEndRecorded = false
    @Volatile
    var recentHistoryFinishRecorded = false
    @Volatile
    var disableRecentOnPlaylistAdvance = false
    @Volatile
    var jellyfinPlaySessionId: String? = null
    @Volatile
    var jellyfinStartedRef: String? = null
    @Volatile
    var jellyfinStoppedSent = false

    // Stream loading.
    @Volatile
    var streamOpenLoading = false
    @Volatile
    var streamCacheLoading = false

    // Generation-scoped chapter cache.
    internal class ChapterCache(val replacementGeneration: Long) {
        @Volatile
        var fileLoaded = false
        @Volatile
        var revision = 0L
        @Volatile
        var chapters: List<MPVView.Chapter>? = null
        var snapshotRevision = -1L
        var emptyAtDurationSec = 0
    }

    @Volatile
    var chapterCache = ChapterCache(0L)
    val cachedChapters: List<MPVView.Chapter>
        get() = chapterCache.takeIf { it.replacementGeneration == fileReplacementGeneration }
            ?.chapters.orEmpty()
    var pendingChapterSeekTime: Double? = null
    val clearPendingChapterSeek = Runnable { pendingChapterSeekTime = null }

    // Session-level flags.
    @Volatile
    var preloadedTracksApplied = false
    @Volatile
    var prePlaybackSetupApplied = false
    @Volatile
    var initialFileLoadApplied = false
    @Volatile
    var osdPrewarmed = false
    @Volatile
    var diagnosticAudioTrack = "unavailable"
    var playlistExitWarning = true
    var preferExternalForwardedSubtitles = false

    fun startPeriodicSave() {
        periodicSaveHandler.postDelayed(periodicSaveRunnable, PERIODIC_SAVE_INTERVAL_MS)
    }

    fun resetResultState() {
        playbackHasStarted = false
        playbackCompletionReached = false
        outroSkipCompletedFile = false
        outroSkipDurationMs = 0L
        resultPositionMs = -1L
        resultDurationMs = 0L
    }

    fun resetChapterCache(handler: Handler? = null) {
        chapterCache = ChapterCache(fileReplacementGeneration)
        pendingChapterSeekTime = null
        handler?.removeCallbacks(clearPendingChapterSeek)
    }

    fun clearOnloadQueues() {
        onloadCommands.clear()
        automaticSubtitleCommands.clear()
    }

    fun onDestroy() {
        periodicSaveHandler.removeCallbacks(periodicSaveRunnable)
    }
}
