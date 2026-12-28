package app.mpvnova.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.preference.PreferenceManager
import org.json.JSONException
import java.io.IOException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Main-thread state; only the bounded HTTPS request runs on the worker. */
internal class TmdbTitleController(
    context: Context,
    private val cache: TmdbTitleCache = TmdbTitleCache.shared,
    private val lookup: TmdbTitleLookup = TmdbTitleLookup(cache = cache),
    private val cinemetaLookup: CinemetaTitleLookup = CinemetaTitleLookup(),
    private val onChanged: () -> Unit,
) {
    private val context = context.applicationContext
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val handler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue())
    private var pending: Future<*>? = null
    private var pendingPrepare: Future<*>? = null
    private var pendingPrepareInputs: OverlayTitleInputs? = null
    private var generation = 0
    private var prepareGeneration = 0
    private var activeQuery: TmdbTitleQuery? = null
    private var activeEnabled = false
    private var activeToken = ""
    private var activeTokenFingerprint = ""
    private var closed = false
    private var lastSkippedInput: Pair<PlayerTitlePresentation, String?>? = null
    private var lastParsedQueryInput: Pair<PlayerTitlePresentation, String?>? = null
    private var lastParsedQuery: TmdbTitleQuery? = null

    @Suppress("ReturnCount") // Fast paths return the cached or fallback presentation without blocking UI.
    fun resolveInputs(
        inputs: OverlayTitleInputs,
        titleCache: OverlayTitleCache,
        prefetchOnly: Boolean = false,
    ): PlayerTitlePresentation {
        if (closed) return titleCache.peek(inputs) ?: PlayerTitlePresentation(inputs.display)
        val parsed = titleCache.peek(inputs)
        val enabled = preferences.getBoolean(TmdbSettings.ENABLED, TmdbSettings.DEFAULT_ENABLED)
        val cachedToken = if (enabled) TmdbSettings.peekToken() else ""
        if (parsed == null || cachedToken == null) {
            schedulePrepare(inputs, titleCache, enabled)
            return parsed ?: PlayerTitlePresentation(inputs.display)
        }
        val resolved = resolve(parsed, inputs.filename, enabledOverride = enabled, tokenOverride = cachedToken)
        return if (prefetchOnly) parsed else resolved
    }

    private fun schedulePrepare(
        inputs: OverlayTitleInputs,
        titleCache: OverlayTitleCache,
        loadToken: Boolean,
    ) {
        if (pendingPrepare != null && pendingPrepareInputs == inputs) return
        cancelPrepare()
        if (titleCache.peek(inputs) == null) cancelPending()
        val requestGeneration = prepareGeneration
        pendingPrepareInputs = inputs
        pendingPrepare = worker.submit {
            val parsed = titleCache.peek(inputs)
                ?: PlayerTitleResolver.resolve(inputs.display, inputs.source, inputs.media, inputs.filename)
                ?: PlayerTitlePresentation(inputs.display)
            if (loadToken) TmdbSettings.token(context)
            handler.post {
                if (!closed && requestGeneration == prepareGeneration) {
                    pendingPrepare = null
                    pendingPrepareInputs = null
                    titleCache.put(inputs, parsed)
                    resolve(parsed, inputs.filename)
                    onChanged()
                }
            }
        }
    }

    @Suppress("ReturnCount") // Disabled, ineligible, and cached misses all retain the local presentation.
    fun resolve(
        local: PlayerTitlePresentation,
        filename: String? = null,
        enabledOverride: Boolean? = null,
        tokenOverride: String? = null,
    ): PlayerTitlePresentation {
        if (closed) return local
        val enabled = enabledOverride ?: preferences.getBoolean(TmdbSettings.ENABLED, TmdbSettings.DEFAULT_ENABLED)
        val token = resolveEffectiveToken(enabled, tokenOverride) ?: return local
        val query = if (enabled) cachedQuery(local, filename) else null
        logSkippedIdentity(local, filename, enabled && query == null)
        syncLookupRequestState(enabled, token, query)
        if (query == null) return local
        val cached = cache.getMatch(activeTokenFingerprint, query)
        if (cached != null) {
            return cached.match?.let { applyMatch(local, query, it) } ?: local
        }
        if (pending == null) schedule(query, token, activeTokenFingerprint)
        return local
    }

    private fun resolveEffectiveToken(enabled: Boolean, tokenOverride: String?): String? = when {
        tokenOverride != null -> tokenOverride
        !enabled -> ""
        else -> TmdbSettings.peekToken()
    }

    private fun syncLookupRequestState(enabled: Boolean, token: String, query: TmdbTitleQuery?) {
        val configChanged = enabled != activeEnabled || token != activeToken
        if (query == activeQuery && !configChanged) return
        cancelPending()
        if (configChanged) {
            activeEnabled = enabled
            activeToken = token
            activeTokenFingerprint = when {
                !enabled -> ""
                token.isNotBlank() -> tmdbTokenFingerprint(token)
                else -> CINEMETA_CACHE_SCOPE
            }
        }
        activeQuery = query
    }

    private fun cachedQuery(local: PlayerTitlePresentation, filename: String?): TmdbTitleQuery? {
        val key = local to filename
        if (lastParsedQueryInput == key) return lastParsedQuery
        return TmdbTitleQuery.from(local, filename).also {
            lastParsedQueryInput = key
            lastParsedQuery = it
        }
    }

    private fun applyMatch(
        local: PlayerTitlePresentation, query: TmdbTitleQuery, match: TmdbTitleMatch,
    ): PlayerTitlePresentation {
        val retainYear = !query.isEpisode && local.title.trim().endsWith("(${query.year})")
        val title = if (retainYear) "${match.title} (${query.year})" else match.title
        val base = local.copy(title = title, episodeTitle = null)
        // Clean TMDB's episode name first so a generic placeholder like "Episode 1"
        // does not wipe out a real episode title parsed from the filename or metadata.
        val tmdbEpisodeTitle = match.episodeTitle
            ?.let { cleanEpisodeTitle(base.copy(episodeTitle = it)).episodeTitle }
        val localEpisodeTitle = cleanEpisodeTitle(local).episodeTitle
            ?.let { cleanEpisodeTitle(base.copy(episodeTitle = it)).episodeTitle }
        return base.copy(episodeTitle = tmdbEpisodeTitle ?: localEpisodeTitle)
    }

    private fun schedule(query: TmdbTitleQuery, token: String, tokenFingerprint: String) {
        val requestGeneration = generation
        val description = query.logDescription()
        Log.i(LOG_TAG, "Lookup started: $description")
        pending = worker.submit {
            var outcome = "no unambiguous match"
            val match = if (token.isNotBlank()) {
                runTmdbWithCinemetaFallback(query, token) { outcome = it }
            } else {
                runCinemetaLookup(query) { outcome = "Cinemeta: $it" }
            }
            handler.post {
                if (!closed && requestGeneration == generation) {
                    Log.i(LOG_TAG, "Lookup result: $outcome; $description")
                    pending = null
                    val lifetime = if (match == null) FAILURE_CACHE_MS else SUCCESS_CACHE_MS
                    cache.putMatch(tokenFingerprint, query, match, lifetime)
                    onChanged()
                }
            }
        }
    }

    private fun runTmdbWithCinemetaFallback(
        query: TmdbTitleQuery,
        token: String,
        report: (String) -> Unit,
    ): TmdbTitleMatch? {
        var tmdbOutcome = "no unambiguous match"
        val tmdbMatch = try {
            lookup.lookup(query, token) { tmdbOutcome = it }
        } catch (error: TmdbHttpException) {
            tmdbOutcome = "HTTP ${error.status}"
            null
        } catch (_: IOException) {
            tmdbOutcome = "connection failed or cancelled"
            null
        } catch (_: JSONException) {
            tmdbOutcome = "invalid response"
            null
        }
        if (tmdbMatch != null) {
            report(tmdbOutcome)
            return tmdbMatch
        }
        if (Thread.currentThread().isInterrupted) {
            report(tmdbOutcome)
            return null
        }
        var cinemetaOutcome = "no unambiguous match"
        val cinemetaMatch = runCinemetaLookup(query) { cinemetaOutcome = it }
        report("TMDB: $tmdbOutcome; Cinemeta: $cinemetaOutcome")
        return cinemetaMatch
    }

    private fun runCinemetaLookup(
        query: TmdbTitleQuery,
        report: (String) -> Unit,
    ): TmdbTitleMatch? {
        var outcome = "no unambiguous match"
        return try {
            cinemetaLookup.lookup(query) { outcome = it }
        } catch (error: CinemetaHttpException) {
            outcome = "HTTP ${error.status}"
            null
        } catch (_: IOException) {
            outcome = "connection failed or cancelled"
            null
        } catch (_: JSONException) {
            outcome = "invalid response"
            null
        } finally {
            report(outcome)
        }
    }

    private fun logSkippedIdentity(local: PlayerTitlePresentation, filename: String?, skipped: Boolean) {
        val input = if (skipped) local to filename else null
        if (input != null && input != lastSkippedInput) {
            // Do not log raw filenames, URLs, credentials, or unvalidated display titles.
            Log.i(LOG_TAG, "Lookup skipped: missing matching movie year or episode number")
        }
        lastSkippedInput = input
    }

    private fun TmdbTitleQuery.logDescription(): String {
        val safeTitle = title.replace('\n', ' ').replace('\r', ' ')
        return "title=$safeTitle year=$year season=$season episode=$episode"
    }

    private fun cancelPrepare() {
        prepareGeneration++
        pendingPrepare?.cancel(true)
        pendingPrepare = null
        pendingPrepareInputs = null
        worker.purge()
    }

    private fun cancelPending() {
        generation++
        pending?.cancel(true)
        pending = null
        worker.purge()
    }

    fun close() {
        closed = true
        cancelPrepare()
        cancelPending()
        worker.shutdownNow()
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        private const val LOG_TAG = "mpv-tmdb"
        private const val CINEMETA_CACHE_SCOPE = "cinemeta"
        private const val FAILURE_CACHE_MS = 5 * 60 * 1000L
        private const val SUCCESS_CACHE_MS = 24 * 60 * 60 * 1000L
    }
}
