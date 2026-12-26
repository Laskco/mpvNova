package app.mpvnova.player

import android.os.SystemClock
import android.util.Log
import app.mpvnova.player.network.NetworkModels
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

internal const val PREF_INTRODB_LOCAL_NETWORK = "introdb_local_network"

private const val INTRODB_TAG = "IntroDbLookup"
private const val INTRODB_API_BASE = "https://api.introdb.app"
private const val CINEMETA_API_BASE = "https://v3-cinemeta.strem.io"
private const val HTTP_TIMEOUT_MS = 6_000
private const val MAX_RESPONSE_BYTES = 512 * 1024
private const val MAX_CINEMETA_META_BYTES = 2 * 1024 * 1024
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val DEFAULT_RATE_LIMIT_HOLD_MS = 60_000L
private const val MAX_RATE_LIMIT_HOLD_MS = 15 * 60_000L
private const val IMDB_HIT_TTL_MS = 24L * 60L * 60L * 1000L
private const val IMDB_MISS_TTL_MS = 30L * 60L * 1000L
private const val SEGMENTS_HIT_TTL_MS = 6L * 60L * 60L * 1000L
private const val SEGMENTS_MISS_TTL_MS = 30L * 60L * 1000L
private const val MAX_IMDB_CACHE_ENTRIES = 128
private const val MAX_SEGMENT_CACHE_ENTRIES = 256
private const val MAX_REMAKE_META_CHECKS = 2
private const val MILLIS_PER_SECOND = 1000.0
private const val HTTP_BUFFER_SIZE = 8192
private const val MIN_VALID_SEASON = 1
private const val MIN_VALID_EPISODE = 1
private const val LRU_INITIAL_CAPACITY = 16
private const val LRU_LOAD_FACTOR = 0.75f

private val EMBEDDED_IMDB_REGEX = Regex("(?:^|[^a-zA-Z0-9])(tt\\d{7,9})(?:$|[^a-zA-Z0-9])")
private val STRICT_IMDB_REGEX = Regex("^tt\\d{7,9}$")
private val RELEASE_YEAR_REGEX = Regex("(19\\d{2}|20\\d{2})")
private val TRAILING_YEAR_REGEX = Regex(""" +\(([0-9]{4})\)$""")
private val SEASON_FOLDER_REGEX = Regex(
    """(?i)^(?:season[ ._-]*(\d{1,3})|s(\d{1,3})|(\d{1,2})(?:st|nd|rd|th)[ ._-]*season)$""",
)
private val TRAILING_SEASON_IN_NAME_REGEX = Regex(
    """(?i)(?:^|[ ._-])(?:season[ ._-]*(\d{1,3})|s(\d{1,3}))$""",
)
private val BRACKET_TAG_REGEX = Regex("""\s*(?:\[[^\]]*]|\([^)]*\))""")
private val GENERIC_FOLDER_NAMES = setOf(
    "0", "sdcard", "storage", "emulated", "internal", "download", "downloads",
    "movie", "movies", "video", "videos", "tv", "tv shows", "shows", "series",
    "anime", "cartoons", "media", "torrents", "files", "complete", "completed",
    "webdav", "smb", "network", "shared", "public", "extras", "specials", "ovas",
)
private const val MIN_CONTAINMENT_TITLE_LEN = 4
private const val SEASON_CAPTURE_GROUP_COUNT = 3

internal data class IntroDbMediaQuery(
    val titleQuery: TmdbTitleQuery?,
    val embeddedImdbId: String?,
    val parentFolderTitle: String? = null,
) {
    val isEpisode: Boolean get() = titleQuery?.isEpisode == true
    val season: Int? get() = titleQuery?.season
    val episode: Int? get() = titleQuery?.episode

    fun canLookup(): Boolean {
        val q = titleQuery ?: return false
        return if (q.isEpisode) {
            (q.season ?: 0) >= MIN_VALID_SEASON && (q.episode ?: 0) >= MIN_VALID_EPISODE
        } else {
            true
        }
    }
}

internal data class IntroDbImdbCacheKey(
    val normalizedTitle: String,
    val normalizedParentTitle: String,
    val year: Int?,
    val isEpisode: Boolean,
)

private data class IntroDbFetchResult<out T>(
    val value: T,
    val cacheable: Boolean,
)

private data class TmdbExternalIdKey(
    val tmdbId: Int,
    val isEpisode: Boolean,
)

private data class IntroDbSegmentCacheKey(
    val imdbId: String,
    val season: Int,
    val episode: Int,
    val isMovie: Boolean,
)

internal data class IntroDbCacheEntry<T>(
    val value: T,
    val expiresAtMs: Long,
)

private data class CinemetaCandidate(
    val imdbId: String,
    val name: String,
    val normalizedName: String,
    val year: Int?,
)

internal class IntroDbHttpException(
    val status: Int,
    val retryAfterSeconds: Long? = null,
) : IOException("IntroDB HTTP $status")

internal class IntroDbCache(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val imdbByQuery = lru<IntroDbImdbCacheKey, IntroDbCacheEntry<String?>>()
    private val imdbByTmdb = lru<TmdbExternalIdKey, IntroDbCacheEntry<String?>>()
    private val segments = lru<IntroDbSegmentCacheKey, IntroDbCacheEntry<List<SkipSegment>>>()
    private var rateLimitedUntilMs = 0L

    @Synchronized
    fun isRateLimited(): Boolean = clock() < rateLimitedUntilMs

    @Synchronized
    fun recordRateLimit(retryAfterSeconds: Long?) {
        val holdMs = ((retryAfterSeconds ?: (DEFAULT_RATE_LIMIT_HOLD_MS / 1000L)) * 1000L)
            .coerceIn(DEFAULT_RATE_LIMIT_HOLD_MS, MAX_RATE_LIMIT_HOLD_MS)
        rateLimitedUntilMs = maxOf(rateLimitedUntilMs, clock() + holdMs)
    }

    @Synchronized
    fun getImdb(key: IntroDbImdbCacheKey): IntroDbCacheEntry<String?>? = readExpiring(imdbByQuery, key)

    @Synchronized
    fun putImdb(key: IntroDbImdbCacheKey, imdbId: String?) {
        val ttl = if (imdbId != null) IMDB_HIT_TTL_MS else IMDB_MISS_TTL_MS
        imdbByQuery[key] = IntroDbCacheEntry(imdbId, clock() + ttl)
        trim(imdbByQuery, MAX_IMDB_CACHE_ENTRIES)
    }

    @Synchronized
    fun getTmdbImdb(tmdbId: Int, isEpisode: Boolean): IntroDbCacheEntry<String?>? =
        readExpiring(imdbByTmdb, TmdbExternalIdKey(tmdbId, isEpisode))

    @Synchronized
    fun putTmdbImdb(tmdbId: Int, isEpisode: Boolean, imdbId: String?) {
        val ttl = if (imdbId != null) IMDB_HIT_TTL_MS else IMDB_MISS_TTL_MS
        imdbByTmdb[TmdbExternalIdKey(tmdbId, isEpisode)] = IntroDbCacheEntry(imdbId, clock() + ttl)
        trim(imdbByTmdb, MAX_IMDB_CACHE_ENTRIES)
    }

    @Synchronized
    fun getSegments(imdbId: String, season: Int, episode: Int, isMovie: Boolean): List<SkipSegment>? =
        readExpiring(segments, IntroDbSegmentCacheKey(imdbId, season, episode, isMovie))?.value

    @Synchronized
    fun putSegments(imdbId: String, season: Int, episode: Int, isMovie: Boolean, list: List<SkipSegment>) {
        val ttl = if (list.isNotEmpty()) SEGMENTS_HIT_TTL_MS else SEGMENTS_MISS_TTL_MS
        segments[IntroDbSegmentCacheKey(imdbId, season, episode, isMovie)] =
            IntroDbCacheEntry(list, clock() + ttl)
        trim(segments, MAX_SEGMENT_CACHE_ENTRIES)
    }

    private fun <K, V> readExpiring(
        map: LinkedHashMap<K, IntroDbCacheEntry<V>>,
        key: K,
    ): IntroDbCacheEntry<V>? {
        val entry = map[key] ?: return null
        if (clock() >= entry.expiresAtMs) {
            map.remove(key)
            return null
        }
        return entry
    }

    private fun <K, V> lru(): LinkedHashMap<K, V> = LinkedHashMap(LRU_INITIAL_CAPACITY, LRU_LOAD_FACTOR, true)

    private fun <K, V> trim(map: LinkedHashMap<K, V>, maxEntries: Int) {
        while (map.size > maxEntries) {
            val eldestKey = map.keys.firstOrNull() ?: break
            map.remove(eldestKey)
        }
    }

    companion object {
        val shared = IntroDbCache()
    }
}

internal class IntroDbClient(
    private val cache: IntroDbCache = IntroDbCache.shared,
    private val tmdbCache: TmdbTitleCache = TmdbTitleCache.shared,
    private val tmdbLookup: TmdbTitleLookup = TmdbTitleLookup(cache = tmdbCache),
    private val userAgent: String = "mpvNova/${BuildConfig.VERSION_NAME}",
) {
    private val activeConnection = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>()

    fun cancel() {
        val conn = activeConnection.getAndSet(null) ?: return
        Thread({
            try {
                conn.disconnect()
            } catch (_: RuntimeException) {
                // Ignore disconnect errors during cancellation.
            }
        }, "introdb-cancel").apply { isDaemon = true }.start()
    }
    @Suppress("ReturnCount")
    fun lookupSegments(
        query: IntroDbMediaQuery,
        tmdbEnabled: Boolean,
        tmdbToken: String,
    ): List<SkipSegment> {
        if (!query.canLookup()) return emptyList()
        val titleQuery = query.titleQuery ?: return emptyList()
        val isMovie = !titleQuery.isEpisode
        val season = if (isMovie) 0 else titleQuery.season ?: return emptyList()
        val episode = if (isMovie) 0 else titleQuery.episode ?: return emptyList()

        val imdbId = resolveImdbId(query, titleQuery, tmdbEnabled, tmdbToken) ?: return emptyList()
        cache.getSegments(imdbId, season, episode, isMovie)?.let { return it }
        if (cache.isRateLimited()) return emptyList()

        val fetched = fetchSegmentsFromApi(imdbId, season, episode, isMovie)
        if (fetched.cacheable && !Thread.currentThread().isInterrupted) {
            cache.putSegments(imdbId, season, episode, isMovie, fetched.value)
        }
        return fetched.value
    }

    fun resolveImdbIdForSubtitleSearch(
        title: String,
        season: Int?,
        episode: Int?,
        tmdbEnabled: Boolean,
        tmdbToken: String,
    ): String? {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return null
        extractEmbeddedImdbId(trimmed)?.let { return it }
        val normalized = TmdbQueryTitle.normalize(trimmed) ?: trimmed
        val yearMatch = TRAILING_YEAR_REGEX.find(normalized)
        val explicitYear = yearMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        val cleanTitle = yearMatch?.let { normalized.substring(0, it.range.first).trim() }
            ?.ifEmpty { normalized } ?: normalized
        val isEpisode = season != null || episode != null
        val titleQuery = TmdbTitleQuery(
            title = cleanTitle,
            year = if (isEpisode) null else explicitYear,
            season = if (isEpisode) season else null,
            episode = if (isEpisode) episode else null,
        )
        val mediaQuery = IntroDbMediaQuery(
            embeddedImdbId = null,
            titleQuery = titleQuery,
            parentFolderTitle = null,
        )
        return resolveImdbId(mediaQuery, titleQuery, tmdbEnabled, tmdbToken)
    }

    @Suppress("ReturnCount")
    private fun resolveImdbId(
        query: IntroDbMediaQuery,
        titleQuery: TmdbTitleQuery,
        tmdbEnabled: Boolean,
        tmdbToken: String,
    ): String? {
        query.embeddedImdbId?.let { return it }

        val cacheKey = IntroDbImdbCacheKey(
            normalizedTitle = normalizedTmdbTitle(titleQuery.title),
            normalizedParentTitle = query.parentFolderTitle?.let(::normalizedTmdbTitle).orEmpty(),
            year = titleQuery.year,
            isEpisode = titleQuery.isEpisode,
        )
        cache.getImdb(cacheKey)?.let { return it.value }

        val result = resolveImdbUncached(query, titleQuery, tmdbEnabled, tmdbToken)
        if (Thread.currentThread().isInterrupted) return null
        Log.d(
            INTRODB_TAG,
            "Resolved imdbId=${result.value} for title='${titleQuery.title}' " +
                "parent='${query.parentFolderTitle.orEmpty()}' s=${titleQuery.season} e=${titleQuery.episode}",
        )
        if (result.value != null || result.cacheable) {
            cache.putImdb(cacheKey, result.value)
        }
        return result.value
    }

    @Suppress("ReturnCount")
    private fun resolveImdbUncached(
        query: IntroDbMediaQuery,
        titleQuery: TmdbTitleQuery,
        tmdbEnabled: Boolean,
        tmdbToken: String,
    ): IntroDbFetchResult<String?> {
        val tmdbResult = if (tmdbEnabled && tmdbToken.isNotBlank()) {
            resolveImdbViaTmdb(titleQuery, tmdbToken)
        } else {
            IntroDbFetchResult(null, cacheable = true)
        }
        if (Thread.currentThread().isInterrupted) return IntroDbFetchResult(null, cacheable = false)
        if (tmdbResult.value != null) return tmdbResult

        val cinemetaResult = resolveImdbViaCinemeta(titleQuery)
        if (Thread.currentThread().isInterrupted) return IntroDbFetchResult(null, cacheable = false)
        if (cinemetaResult.value != null) return cinemetaResult

        val parentResult = resolveImdbViaParentFolder(query, titleQuery)
        val cacheable = tmdbResult.cacheable && cinemetaResult.cacheable && parentResult.cacheable
        return IntroDbFetchResult(parentResult.value, cacheable = cacheable)
    }

    private fun resolveImdbViaParentFolder(
        query: IntroDbMediaQuery,
        titleQuery: TmdbTitleQuery,
    ): IntroDbFetchResult<String?> {
        val folderTitle = query.parentFolderTitle?.takeIf {
            it.isNotBlank() && normalizedTmdbTitle(it) != normalizedTmdbTitle(titleQuery.title)
        } ?: return IntroDbFetchResult(null, cacheable = true)
        return resolveImdbViaCinemeta(titleQuery.copy(title = folderTitle))
    }

    private fun resolveImdbViaTmdb(titleQuery: TmdbTitleQuery, token: String): IntroDbFetchResult<String?> {
        val tmdbId = resolveTmdbId(titleQuery, token) ?: return IntroDbFetchResult(
            value = null,
            cacheable = !Thread.currentThread().isInterrupted,
        )
        cache.getTmdbImdb(tmdbId, titleQuery.isEpisode)?.let { return IntroDbFetchResult(it.value, cacheable = true) }
        val mediaType = if (titleQuery.isEpisode) "tv" else "movie"
        return try {
            val json = requestTmdbJson("$mediaType/$tmdbId/external_ids", token)
            val imdbId = json.nonNullString("imdb_id").lowercase(Locale.US)
                .takeIf { STRICT_IMDB_REGEX.matches(it) }
            cache.putTmdbImdb(tmdbId, titleQuery.isEpisode, imdbId)
            IntroDbFetchResult(imdbId, cacheable = true)
        } catch (error: IOException) {
            Log.d(INTRODB_TAG, "TMDB external_ids lookup failed: ${error.message}")
            IntroDbFetchResult(null, cacheable = false)
        } catch (error: JSONException) {
            Log.d(INTRODB_TAG, "TMDB external_ids parse failed: ${error.message}")
            IntroDbFetchResult(null, cacheable = false)
        }
    }

    private fun resolveTmdbId(titleQuery: TmdbTitleQuery, token: String): Int? {
        val fingerprint = tmdbTokenFingerprint(token)
        if (titleQuery.isEpisode) {
            val seriesKey = TmdbSeriesCacheKey(normalizedTmdbTitle(titleQuery.title), titleQuery.year)
            tmdbCache.getVerifiedSeries(fingerprint, seriesKey)?.let { return it.id }
        }
        tmdbCache.getMatch(fingerprint, titleQuery)?.match?.tmdbId?.let { return it }
        return try {
            tmdbLookup.lookup(titleQuery, token)?.tmdbId
        } catch (error: IOException) {
            Log.d(INTRODB_TAG, "TMDB match lookup failed: ${error.message}")
            null
        } catch (error: JSONException) {
            Log.d(INTRODB_TAG, "TMDB match parse failed: ${error.message}")
            null
        }
    }

    @Suppress("ReturnCount")
    private fun resolveImdbViaCinemeta(titleQuery: TmdbTitleQuery): IntroDbFetchResult<String?> {
        val catalogType = if (titleQuery.isEpisode) "series" else "movie"
        val encoded = URLEncoder.encode(titleQuery.title.trim(), "UTF-8").replace("+", "%20")
        val url = "$CINEMETA_API_BASE/catalog/$catalogType/top/search=$encoded.json"
        val json = try {
            requestJson(url, MAX_RESPONSE_BYTES)
        } catch (error: IOException) {
            Log.d(INTRODB_TAG, "Cinemeta search failed: ${error.message}")
            return IntroDbFetchResult(null, cacheable = false)
        } catch (error: JSONException) {
            Log.d(INTRODB_TAG, "Cinemeta search parse failed: ${error.message}")
            return IntroDbFetchResult(null, cacheable = false)
        }
        val candidates = parseCinemetaCandidates(json)
        if (candidates.isEmpty()) return IntroDbFetchResult(null, cacheable = true)
        return IntroDbFetchResult(selectCinemetaCandidate(candidates, titleQuery), cacheable = true)
    }

    private fun parseCinemetaCandidates(json: JSONObject): List<CinemetaCandidate> {
        val metas = json.optJSONArray("metas") ?: return emptyList()
        val result = ArrayList<CinemetaCandidate>(metas.length())
        for (i in 0 until metas.length()) {
            parseSingleCinemetaCandidate(metas.optJSONObject(i))?.let(result::add)
        }
        return result
    }

    private fun parseSingleCinemetaCandidate(obj: JSONObject?): CinemetaCandidate? {
        if (obj == null) return null
        val rawId = obj.nonNullString("imdb_id").ifBlank { obj.nonNullString("id") }.lowercase(Locale.US)
        if (!STRICT_IMDB_REGEX.matches(rawId)) return null
        val name = obj.nonNullString("name")
        if (name.isEmpty()) return null
        val releaseInfo = obj.nonNullString("releaseInfo")
        val year = RELEASE_YEAR_REGEX.find(releaseInfo)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return CinemetaCandidate(
            imdbId = rawId,
            name = name,
            normalizedName = normalizedTmdbTitle(name),
            year = year,
        )
    }

    @Suppress("ReturnCount")
    private fun selectCinemetaCandidate(
        candidates: List<CinemetaCandidate>,
        query: TmdbTitleQuery,
    ): String? {
        val targetTitle = normalizedTmdbTitle(query.title)
        val exactMatches = candidates.filter { it.normalizedName == targetTitle }
        if (exactMatches.isNotEmpty()) {
            return pickAmongExactMatches(exactMatches, query)
        }
        verifyCandidateByEpisodeTitle(candidates, query)?.let { return it }
        // Foreign/romaji alias query (e.g. "Machikado Mazoku" -> single exact hit).
        if (candidates.size == 1) {
            val single = candidates.first()
            return single.imdbId.takeIf { isYearCompatible(single.year, query.year) }
        }
        val year = query.year
        if (year != null) {
            val yearMatches = candidates.filter { it.year == year }
            if (yearMatches.size == 1) return yearMatches.first().imdbId
        }
        val top = candidates.first()
        if (isYearCompatible(top.year, query.year) &&
            hasWordBoundaryContainment(targetTitle, top.normalizedName)
        ) {
            return top.imdbId
        }
        return null
    }

    private fun verifyCandidateByEpisodeTitle(
        candidates: List<CinemetaCandidate>,
        query: TmdbTitleQuery,
    ): String? {
        val epTitle = query.episodeTitle?.let(::normalizedTmdbTitle)?.takeIf { it.length >= MIN_CONTAINMENT_TITLE_LEN }
            ?: return null
        val season = query.season ?: return null
        val episode = query.episode ?: return null
        val matches = candidates.take(MAX_REMAKE_META_CHECKS).filter { candidate ->
            isYearCompatible(candidate.year, query.year) &&
                cinemetaEpisodeTitleMatches(candidate.imdbId, season, episode, epTitle)
        }
        return if (matches.size == 1) matches.first().imdbId else null
    }

    private fun cinemetaEpisodeTitleMatches(
        imdbId: String,
        season: Int,
        episode: Int,
        normalizedEpisodeTitle: String,
    ): Boolean {
        val url = "$CINEMETA_API_BASE/meta/series/$imdbId.json"
        val json = try {
            requestJson(url, MAX_CINEMETA_META_BYTES)
        } catch (_: IOException) {
            return false
        } catch (_: JSONException) {
            return false
        }
        val videos = json.optJSONObject("meta")?.optJSONArray("videos") ?: return false
        for (i in 0 until videos.length()) {
            val v = videos.optJSONObject(i) ?: continue
            if (v.optInt("season", -1) == season && v.optInt("episode", -1) == episode) {
                val raw = v.nonNullString("name").ifBlank { v.nonNullString("title") }
                if (normalizedTmdbTitle(raw) == normalizedEpisodeTitle) return true
            }
        }
        return false
    }

    @Suppress("ReturnCount")
    private fun pickAmongExactMatches(
        exactMatches: List<CinemetaCandidate>,
        query: TmdbTitleQuery,
    ): String? {
        val year = query.year
        if (year != null) {
            exactMatches.firstOrNull { it.year == year }?.let { return it.imdbId }
            val nearYear = exactMatches.filter { it.year != null && abs(it.year - year) <= 1 }
            return if (nearYear.size == 1) nearYear.first().imdbId else null
        }
        if (exactMatches.size == 1) return exactMatches.first().imdbId
        if (query.isEpisode) {
            val season = query.season ?: return exactMatches.first().imdbId
            val episode = query.episode ?: return exactMatches.first().imdbId
            val verified = exactMatches.take(MAX_REMAKE_META_CHECKS).filter { candidate ->
                cinemetaSeriesHasEpisode(candidate.imdbId, season, episode)
            }
            if (verified.size == 1) return verified.first().imdbId
        }
        return exactMatches.first().imdbId
    }

    private fun cinemetaSeriesHasEpisode(imdbId: String, season: Int, episode: Int): Boolean {
        val url = "$CINEMETA_API_BASE/meta/series/$imdbId.json"
        val json = try {
            requestJson(url, MAX_CINEMETA_META_BYTES)
        } catch (_: IOException) {
            return false
        } catch (_: JSONException) {
            return false
        }
        val videos = json.optJSONObject("meta")?.optJSONArray("videos") ?: return false
        for (i in 0 until videos.length()) {
            val v = videos.optJSONObject(i) ?: continue
            if (v.optInt("season", -1) == season && v.optInt("episode", -1) == episode) return true
        }
        return false
    }

    @Suppress("ReturnCount")
    private fun fetchSegmentsFromApi(
        imdbId: String,
        season: Int,
        episode: Int,
        isMovie: Boolean,
    ): IntroDbFetchResult<List<SkipSegment>> {
        val url = if (isMovie) {
            "$INTRODB_API_BASE/segments?imdb_id=$imdbId&is_movie=true"
        } else {
            "$INTRODB_API_BASE/segments?imdb_id=$imdbId&season=$season&episode=$episode"
        }
        val json = try {
            requestJson(url, MAX_RESPONSE_BYTES)
        } catch (error: IntroDbHttpException) {
            if (error.status == HTTP_TOO_MANY_REQUESTS) {
                cache.recordRateLimit(error.retryAfterSeconds)
                Log.w(INTRODB_TAG, "IntroDB rate limited (429); backing off")
                return IntroDbFetchResult(emptyList(), cacheable = false)
            }
            if (error.status == HttpURLConnection.HTTP_NOT_FOUND) {
                return IntroDbFetchResult(emptyList(), cacheable = true)
            }
            Log.d(INTRODB_TAG, "IntroDB request failed: HTTP ${error.status}")
            return IntroDbFetchResult(emptyList(), cacheable = false)
        } catch (error: IOException) {
            Log.d(INTRODB_TAG, "IntroDB request failed: ${error.message}")
            return IntroDbFetchResult(emptyList(), cacheable = false)
        } catch (error: JSONException) {
            Log.d(INTRODB_TAG, "IntroDB response parse failed: ${error.message}")
            return IntroDbFetchResult(emptyList(), cacheable = false)
        }
        return IntroDbFetchResult(parseIntroDbSegments(json, isMovie), cacheable = true)
    }

    private fun checkNotInterrupted() {
        if (Thread.currentThread().isInterrupted) throw IOException("Lookup cancelled")
    }

    private fun requestJson(urlString: String, maxBytes: Int): JSONObject {
        checkNotInterrupted()
        val connection = URL(urlString).openConnection() as HttpURLConnection
        activeConnection.set(connection)
        try {
            checkNotInterrupted()
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", userAgent)
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                throw IntroDbHttpException(status, retryAfter)
            }
            val bytes = connection.inputStream.use { it.readBoundedBytes(maxBytes) }
            return JSONObject(bytes.toString(Charsets.UTF_8))
        } finally {
            activeConnection.compareAndSet(connection, null)
            connection.disconnect()
        }
    }
}

private fun JSONObject.nonNullString(key: String): String =
    (opt(key) as? String)?.trim().orEmpty()

internal fun extractEmbeddedImdbId(vararg sources: String?): String? {
    for (source in sources) {
        if (source.isNullOrBlank()) continue
        val match = EMBEDDED_IMDB_REGEX.find(source)
        if (match != null) return match.groupValues[1].lowercase(Locale.US)
    }
    return null
}

internal fun buildIntroDbMediaQuery(
    local: PlayerTitlePresentation,
    fileName: String?,
    rawPath: String?,
    embeddedImdbId: String?,
): IntroDbMediaQuery {
    val parentInfo = extractParentFolderContext(rawPath)
    val strictTmdb = TmdbTitleQuery.from(local, fileName)
    if (strictTmdb != null) {
        val resolvedQuery = if (strictTmdb.isEpisode && strictTmdb.season == null) {
            strictTmdb.copy(season = parentInfo.season ?: MIN_VALID_SEASON)
        } else {
            strictTmdb
        }
        return IntroDbMediaQuery(
            titleQuery = resolvedQuery,
            embeddedImdbId = embeddedImdbId,
            parentFolderTitle = parentInfo.folderTitle,
        )
    }
    val normalized = TmdbQueryTitle.normalize(local.title) ?: return IntroDbMediaQuery(null, embeddedImdbId)
    val yearMatch = TRAILING_YEAR_REGEX.find(normalized)
    val explicitYear = yearMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
    val cleanTitle = yearMatch?.let { normalized.substring(0, it.range.first).trim() } ?: normalized
    if (cleanTitle.isEmpty()) return IntroDbMediaQuery(null, embeddedImdbId)

    val episode = local.episode
    val season = when {
        local.season != null -> local.season
        episode != null && episode >= MIN_VALID_EPISODE -> parentInfo.season ?: MIN_VALID_SEASON
        else -> null
    }
    val year = explicitYear ?: if (episode == null) TmdbFilenameYear.matchingYear(cleanTitle, fileName) else null
    val episodeTitle = cleanEpisodeTitle(local).episodeTitle
        ?.takeIf { it.any(Char::isLetter) }
        ?.let(TmdbQueryTitle::normalize)
    val query = TmdbTitleQuery(
        title = cleanTitle,
        year = year,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
    )
    return IntroDbMediaQuery(
        titleQuery = query,
        embeddedImdbId = embeddedImdbId,
        parentFolderTitle = parentInfo.folderTitle,
    )
}

private data class ParentFolderContext(
    val folderTitle: String?,
    val season: Int?,
)

private fun extractParentFolderContext(rawPath: String?): ParentFolderContext {
    if (rawPath.isNullOrBlank()) return ParentFolderContext(null, null)
    val decodedNetworkPath = NetworkModels.parseNetworkRef(rawPath)?.path
    val cleanedPath = (decodedNetworkPath ?: rawPath.substringAfter("://", rawPath))
        .replace('\\', '/')
        .trimEnd('/')
    val segments = cleanedPath.split('/').filter { it.isNotBlank() }
    if (segments.size < 2) return ParentFolderContext(null, null)
    val dirSegments = segments.dropLast(1)
    var season: Int? = null
    var folderTitle: String? = null
    for (segment in dirSegments.asReversed()) {
        val seasonMatch = SEASON_FOLDER_REGEX.matchEntire(segment.trim())
        if (seasonMatch != null) {
            if (season == null) {
                season = (1..SEASON_CAPTURE_GROUP_COUNT).firstNotNullOfOrNull { idx ->
                    seasonMatch.groupValues.getOrNull(idx)?.toIntOrNull()
                }
            }
        } else {
            val cleaned = cleanFolderTitle(segment)
            if (cleaned != null && cleaned.lowercase(Locale.ROOT) !in GENERIC_FOLDER_NAMES) {
                if (season == null) {
                    season = extractTrailingSeason(cleaned)
                }
                folderTitle = TRAILING_SEASON_IN_NAME_REGEX.replace(cleaned, "").trim()
                    .takeIf { it.isNotBlank() }
                break
            }
        }
    }
    return ParentFolderContext(folderTitle = folderTitle, season = season)
}

private fun cleanFolderTitle(segment: String): String? {
    val stripped = BRACKET_TAG_REGEX.replace(segment, " ").replace('_', ' ').trim()
    return TmdbQueryTitle.normalize(stripped)
}

private fun extractTrailingSeason(title: String): Int? {
    val match = TRAILING_SEASON_IN_NAME_REGEX.find(title) ?: return null
    return match.groupValues.getOrNull(1)?.toIntOrNull() ?: match.groupValues.getOrNull(2)?.toIntOrNull()
}

private fun isYearCompatible(candidateYear: Int?, queryYear: Int?): Boolean =
    queryYear == null || candidateYear == null || abs(candidateYear - queryYear) <= 1

private fun hasWordBoundaryContainment(a: String, b: String): Boolean {
    val shorter = if (a.length <= b.length) a else b
    val longer = if (a.length <= b.length) b else a
    if (shorter.length < MIN_CONTAINMENT_TITLE_LEN) return false
    return " $longer ".contains(" $shorter ")
}

internal fun parseIntroDbSegments(json: JSONObject, isMovie: Boolean): List<SkipSegment> {
    val parsed = ArrayList<SkipSegment>()
    if (!isMovie) {
        parseSingleSegment(json.optJSONObject("intro"), "intro")?.let(parsed::add)
        parseSingleSegment(json.optJSONObject("recap"), "recap")?.let(parsed::add)
        parseSingleSegment(json.optJSONObject("outro"), "outro")?.let(parsed::add)
        parseSingleSegment(json.optJSONObject("post_credits"), "post-credits")?.let(parsed::add)
    } else {
        parseSingleSegment(json.optJSONObject("outro"), "end-credits")?.let(parsed::add)
        parseSingleSegment(json.optJSONObject("post_credits"), "post-credits")?.let(parsed::add)
    }
    return normalizedSkipSegments(parsed)
}

private fun parseSingleSegment(obj: JSONObject?, type: String): SkipSegment? {
    if (obj == null) return null
    val start = obj.optDouble("start_sec", Double.NaN).takeIf { it.isFinite() }
        ?: obj.optDouble("start_ms", Double.NaN).takeIf { it.isFinite() }?.div(MILLIS_PER_SECOND)
        ?: return null
    val end = obj.optDouble("end_sec", Double.NaN).takeIf { it.isFinite() }
        ?: obj.optDouble("end_ms", Double.NaN).takeIf { it.isFinite() }?.div(MILLIS_PER_SECOND)
        ?: return null
    if (start < 0.0 || end <= start) return null
    return SkipSegment(type = type, start = start, end = end)
}

internal fun clampSegmentsToDuration(segments: List<SkipSegment>, durationSec: Double): List<SkipSegment> {
    if (!durationSec.isFinite() || durationSec <= 0.0) return normalizedSkipSegments(segments)
    return segments.mapNotNull { seg ->
        if (seg.start >= durationSec) return@mapNotNull null
        val clampedEnd = minOf(seg.end, durationSec)
        if (clampedEnd <= seg.start) null else seg.copy(end = clampedEnd)
    }.let(::normalizedSkipSegments)
}

private fun InputStream.readBoundedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(HTTP_BUFFER_SIZE)
    while (true) {
        if (Thread.currentThread().isInterrupted) throw IOException("Lookup cancelled")
        val count = read(buffer)
        if (count < 0) break
        if (output.size() + count > limit) throw IOException("Response exceeded $limit bytes")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
