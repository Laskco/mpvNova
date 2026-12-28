package app.mpvnova.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.preference.PreferenceManager
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val INTRODB_CTRL_TAG = "IntroDbController"

internal data class IntroDbLookupRequest(
    val displayTitle: String,
    val sourceTitle: String?,
    val mediaTitle: String?,
    val fileName: String?,
    val rawPath: String?,
    val fileGeneration: Long,
)

/** Main-thread controller coordinating asynchronous IntroDB segment lookups for local/network files. */
internal class IntroDbController(
    context: Context,
    private val client: IntroDbClient = IntroDbClient(),
    private val onSegmentsResolved: (fileGeneration: Long, rawPath: String?, segments: List<SkipSegment>) -> Unit,
) {
    private val appContext = context.applicationContext
    private val preferences = PreferenceManager.getDefaultSharedPreferences(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, LinkedBlockingQueue())
    private val stateLock = Any()
    private var pending: Future<*>? = null
    private var requestGeneration = 0
    private var closed = false

    fun schedule(request: IntroDbLookupRequest) {
        val myGeneration = synchronized(stateLock) {
            if (closed) return
            if (!preferences.getBoolean(PREF_INTRODB_LOCAL_NETWORK, true)) {
                cancelLocked()
                return
            }
            cancelLocked()
            ++requestGeneration
        }
        val tmdbEnabled = preferences.getBoolean(TmdbSettings.ENABLED, TmdbSettings.DEFAULT_ENABLED)
        val future = worker.submit {
            val segments = executeLookup(request, tmdbEnabled)
            mainHandler.post { deliverIfCurrent(myGeneration, request, segments) }
        }
        synchronized(stateLock) {
            if (closed || myGeneration != requestGeneration) {
                future.cancel(true)
            } else {
                pending = future
            }
        }
    }

    private fun executeLookup(request: IntroDbLookupRequest, tmdbEnabled: Boolean): List<SkipSegment> {
        val tmdbToken = if (tmdbEnabled) TmdbSettings.token(appContext) else ""
        val resolvedPresentation = PlayerTitleResolver.resolve(
            request.displayTitle,
            request.sourceTitle,
            request.mediaTitle,
            request.fileName,
        ) ?: PlayerTitlePresentation(request.displayTitle)
        val embeddedImdb = extractEmbeddedImdbId(
            request.fileName,
            request.rawPath,
            request.sourceTitle,
            request.displayTitle,
        )
        val mediaQuery = buildIntroDbMediaQuery(
            local = resolvedPresentation,
            fileName = request.fileName,
            rawPath = request.rawPath,
            embeddedImdbId = embeddedImdb,
        )
        val segments = if (mediaQuery.canLookup()) {
            client.lookupSegments(mediaQuery, tmdbEnabled = tmdbEnabled, tmdbToken = tmdbToken)
        } else {
            emptyList()
        }
        if (segments.isNotEmpty()) {
            val label = mediaQuery.titleQuery?.title.orEmpty()
            Log.d(INTRODB_CTRL_TAG, "Loaded ${segments.size} IntroDB segment(s) for $label")
        }
        return segments
    }

    private fun deliverIfCurrent(
        myGeneration: Int,
        request: IntroDbLookupRequest,
        segments: List<SkipSegment>,
    ) {
        val stillCurrent = synchronized(stateLock) {
            if (!closed && myGeneration == requestGeneration) {
                pending = null
                true
            } else {
                false
            }
        }
        if (stillCurrent) {
            onSegmentsResolved(request.fileGeneration, request.rawPath, segments)
        }
    }

    fun cancel() = synchronized(stateLock) {
        cancelLocked()
    }

    fun close() {
        synchronized(stateLock) {
            closed = true
            cancelLocked()
        }
        worker.shutdownNow()
    }

    private fun cancelLocked() {
        requestGeneration++
        pending?.cancel(true)
        pending = null
    }
}
