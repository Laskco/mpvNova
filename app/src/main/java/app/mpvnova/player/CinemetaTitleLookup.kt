package app.mpvnova.player

import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

private const val CINEMETA_BASE_URL = "https://v3-cinemeta.strem.io"
private const val CINEMETA_CONNECT_TIMEOUT_MS = 5000
private const val CINEMETA_READ_TIMEOUT_MS = 6000
private const val CINEMETA_SEARCH_MAX_BYTES = 256 * 1024
private const val CINEMETA_META_MAX_BYTES = 2 * 1024 * 1024
private const val CINEMETA_HTTP_BUFFER_SIZE = 8192
private const val CINEMETA_MAX_REDIRECTS = 2
private const val CINEMETA_MAX_LOCATION_LENGTH = 2048
private const val CINEMETA_ASCII_DEL = '\u007F'
private const val HTTPS_DEFAULT_PORT = 443
private const val HTTP_TEMPORARY_REDIRECT = 307
private const val HTTP_PERMANENT_REDIRECT = 308
private const val CINEMETA_MAX_DISAMBIGUATION_CANDIDATES = 3
private const val CINEMETA_MIN_EPISODE_TITLE_LEN = 3
private const val CINEMETA_LRU_INITIAL_CAPACITY = 16
private const val CINEMETA_LRU_LOAD_FACTOR = 0.75f
private const val CINEMETA_MAX_VERIFIED_SERIES = 64
private const val CINEMETA_MAX_SERIES_META = 16
private const val CINEMETA_METADATA_TTL_MS = 24 * 60 * 60 * 1000L
private val CINEMETA_IMDB_REGEX = Regex("^tt\\d{6,10}$")
private val CINEMETA_RELEASE_YEAR_REGEX = Regex("(?:^|\\D)((?:18|19|20|21)\\d{2})(?=$|\\D)")
private val CINEMETA_PLACEHOLDER_EPISODE_REGEX = Regex(
    "^(?:episode\\s*#?\\d+(?:\\.\\d+)?|#\\d+(?:\\.\\d+)?|tb[ad]|untitled(?:\\s+episode)?)$",
    RegexOption.IGNORE_CASE,
)
private val CINEMETA_GENERIC_DISAMBIGUATION_TITLES = setOf(
    "pilot",
    "prologue",
    "epilogue",
    "finale",
    "introduction",
    "premiere",
    "special",
    "ova",
)
private val CINEMETA_GENERIC_NUMBERED_TITLE_REGEX = Regex(
    "^(?:part|chapter|act|episode|ep|ova|special)\\s*\\d+$",
    RegexOption.IGNORE_CASE,
)

internal class CinemetaHttpException(val status: Int) :
    IOException("Cinemeta request failed with HTTP $status")

internal data class CinemetaVerifiedSeries(
    val imdbId: String,
    val title: String,
)

internal data class CinemetaSeriesMeta(
    val title: String?,
    val episodes: Map<Pair<Int, Int>, String?>,
    val regularSeasons: Set<Int>,
)

private data class CinemetaTitleCandidate(
    val imdbId: String,
    val name: String,
    val normalizedName: String,
    val year: Int?,
)

private data class SelectedCinemetaSeries(
    val candidate: CinemetaTitleCandidate,
    val preloadedMeta: CinemetaSeriesMeta?,
    val cacheableBySeriesKey: Boolean,
)

private data class CinemetaExpiringEntry<T>(
    val value: T,
    val expiresAtMs: Long,
)

private data class ParsedVideoEpisode(
    val season: Int,
    val episode: Int,
    val title: String?,
)

internal class CinemetaTitleCache(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val verifiedSeries = lruMap<TmdbSeriesCacheKey, CinemetaExpiringEntry<CinemetaVerifiedSeries>>()
    private val seriesMeta = lruMap<String, CinemetaExpiringEntry<CinemetaSeriesMeta>>()

    @Synchronized
    fun getVerifiedSeries(key: TmdbSeriesCacheKey): CinemetaVerifiedSeries? =
        readExpiring(verifiedSeries, key)

    @Synchronized
    fun putVerifiedSeries(key: TmdbSeriesCacheKey, series: CinemetaVerifiedSeries) {
        verifiedSeries[key] = CinemetaExpiringEntry(series, clock() + CINEMETA_METADATA_TTL_MS)
        trimToCapacity(verifiedSeries, CINEMETA_MAX_VERIFIED_SERIES)
    }

    @Synchronized
    fun getSeriesMeta(imdbId: String): CinemetaSeriesMeta? =
        readExpiring(seriesMeta, imdbId)

    @Synchronized
    fun putSeriesMeta(imdbId: String, meta: CinemetaSeriesMeta) {
        seriesMeta[imdbId] = CinemetaExpiringEntry(meta, clock() + CINEMETA_METADATA_TTL_MS)
        trimToCapacity(seriesMeta, CINEMETA_MAX_SERIES_META)
    }

    private fun <K, V> readExpiring(
        map: LinkedHashMap<K, CinemetaExpiringEntry<V>>,
        key: K,
    ): V? {
        val entry = map[key] ?: return null
        if (clock() >= entry.expiresAtMs) {
            map.remove(key)
            return null
        }
        return entry.value
    }

    private fun <K, V> lruMap(): LinkedHashMap<K, V> =
        LinkedHashMap(CINEMETA_LRU_INITIAL_CAPACITY, CINEMETA_LRU_LOAD_FACTOR, true)

    private fun <K, V> trimToCapacity(map: LinkedHashMap<K, V>, maxEntries: Int) {
        while (map.size > maxEntries) {
            val eldestKey = map.keys.firstOrNull() ?: break
            map.remove(eldestKey)
        }
    }

    companion object {
        val shared = CinemetaTitleCache()
    }
}

internal class CinemetaTitleLookup(
    private val request: (String, Int) -> JSONObject = ::requestCinemetaJson,
    private val cache: CinemetaTitleCache? = CinemetaTitleCache.shared,
) {
    @Suppress("ReturnCount")
    fun lookup(query: TmdbTitleQuery, report: (String) -> Unit = {}): TmdbTitleMatch? {
        report("no verified title match")
        if (!query.isEpisode) {
            return lookupMovie(query, report)
        }
        val seriesKey = TmdbSeriesCacheKey(normalizedTmdbTitle(query.title), query.year)
        cache?.getVerifiedSeries(seriesKey)?.let { cached ->
            return resolveEpisodeForSeries(
                imdbId = cached.imdbId,
                fallbackTitle = cached.title,
                preloadedMeta = null,
                query = query,
                report = report,
            )
        }

        val candidates = searchCandidates(query.title, catalogType = "series")
        if (candidates.isEmpty()) {
            report("no search results")
            return null
        }
        val selected = selectSeriesCandidate(candidates, query, report) ?: return null
        if (selected.cacheableBySeriesKey) {
            cache?.putVerifiedSeries(
                seriesKey,
                CinemetaVerifiedSeries(selected.candidate.imdbId, selected.candidate.name),
            )
        }
        return resolveEpisodeForSeries(
            imdbId = selected.candidate.imdbId,
            fallbackTitle = selected.candidate.name,
            preloadedMeta = selected.preloadedMeta,
            query = query,
            report = report,
        )
    }

    @Suppress("ReturnCount")
    private fun lookupMovie(query: TmdbTitleQuery, report: (String) -> Unit): TmdbTitleMatch? {
        val year = query.year ?: return null
        val candidates = searchCandidates(query.title, catalogType = "movie")
        if (candidates.isEmpty()) {
            report("no search results")
            return null
        }
        val target = normalizedTmdbTitle(query.title)
        val matched = candidates
            .filter { it.normalizedName == target && it.year == year }
            .singleOrNull()
        if (matched == null) {
            report("no unambiguous movie match")
            return null
        }
        report("matched movie")
        return TmdbTitleMatch(title = matched.name, episodeTitle = null)
    }

    @Suppress("ReturnCount")
    private fun selectSeriesCandidate(
        candidates: List<CinemetaTitleCandidate>,
        query: TmdbTitleQuery,
        report: (String) -> Unit,
    ): SelectedCinemetaSeries? {
        val target = normalizedTmdbTitle(query.title)
        val exact = candidates.filter { it.normalizedName == target }
        if (exact.isEmpty()) return null
        val year = query.year
        val eligible = if (year != null) {
            exact.filter { it.year == year }.also {
                if (it.isEmpty()) report("no result with the supplied year")
            }
        } else {
            exact
        }
        if (eligible.isEmpty()) return null
        if (eligible.size == 1) {
            return SelectedCinemetaSeries(eligible.single(), preloadedMeta = null, cacheableBySeriesKey = true)
        }
        return disambiguateSeriesCandidates(eligible, query, report)
    }

    private fun disambiguateSeriesCandidates(
        candidates: List<CinemetaTitleCandidate>,
        query: TmdbTitleQuery,
        report: (String) -> Unit,
    ): SelectedCinemetaSeries? {
        report("ambiguous series; keeping local title")
        if (candidates.size > CINEMETA_MAX_DISAMBIGUATION_CANDIDATES) return null
        return verifySeriesByEpisodeTitle(candidates, query)
    }

    @Suppress("ReturnCount")
    private fun verifySeriesByEpisodeTitle(
        candidates: List<CinemetaTitleCandidate>,
        query: TmdbTitleQuery,
    ): SelectedCinemetaSeries? {
        val expectedEpisodeTitle = query.episodeTitle
            ?.let(::normalizedTmdbTitle)
            ?.takeIf(::isDistinctiveDisambiguationEpisodeTitle)
            ?: return null
        val season = query.season ?: return null
        val episode = query.episode ?: return null
        val matches = candidates.mapNotNull { candidate ->
            val meta = fetchSeriesMeta(candidate.imdbId) ?: return@mapNotNull null
            val candidateEpTitle = meta.episodes[season to episode] ?: return@mapNotNull null
            if (normalizedTmdbTitle(candidateEpTitle) == expectedEpisodeTitle) {
                SelectedCinemetaSeries(candidate, meta, cacheableBySeriesKey = false)
            } else {
                null
            }
        }
        return matches.singleOrNull()
    }

    @Suppress("ReturnCount")
    private fun resolveEpisodeForSeries(
        imdbId: String,
        fallbackTitle: String,
        preloadedMeta: CinemetaSeriesMeta?,
        query: TmdbTitleQuery,
        report: (String) -> Unit,
    ): TmdbTitleMatch? {
        report("verified series; episode unavailable")
        val episode = query.episode ?: return null
        val meta = preloadedMeta ?: fetchSeriesMeta(imdbId) ?: return null
        val displayTitle = meta.title ?: fallbackTitle
        val season = query.season
        if (season == null) {
            val soleSeason = meta.regularSeasons.singleOrNull() ?: return null
            val key = soleSeason to episode
            if (!meta.episodes.containsKey(key)) return null
            report("matched single-season series and episode")
            return TmdbTitleMatch(title = displayTitle, episodeTitle = meta.episodes[key])
        }
        val key = season to episode
        val hasEpisode = meta.episodes.containsKey(key)
        val episodeTitle = meta.episodes[key]
        if (hasEpisode && (season != 0 || episodeTitle != null || query.specialMovieFallback == null)) {
            report("matched series and episode")
            return TmdbTitleMatch(title = displayTitle, episodeTitle = episodeTitle)
        }
        val specialMovie = query.specialMovieFallback?.takeIf { season == 0 }
        if (specialMovie != null) {
            lookupMovie(specialMovie) {}?.let { movieMatch ->
                report("matched Season 0 special as movie")
                return TmdbTitleMatch(title = displayTitle, episodeTitle = movieMatch.title)
            }
        }
        if (hasEpisode) {
            report("matched series and episode")
            return TmdbTitleMatch(title = displayTitle, episodeTitle = episodeTitle)
        }
        return null
    }

    private fun searchCandidates(title: String, catalogType: String): List<CinemetaTitleCandidate> {
        val encoded = URLEncoder.encode(title.trim(), "UTF-8").replace("+", "%20")
        val url = "$CINEMETA_BASE_URL/catalog/$catalogType/top/search=$encoded.json"
        val json = request(url, CINEMETA_SEARCH_MAX_BYTES)
        val metas = json.optJSONArray("metas") ?: return emptyList()
        return buildList(metas.length()) {
            for (index in 0 until metas.length()) {
                parseCandidate(metas.optJSONObject(index))?.let(::add)
            }
        }.distinctBy { it.imdbId }
    }

    private fun parseCandidate(obj: JSONObject?): CinemetaTitleCandidate? {
        if (obj == null) return null
        val imdbId = (obj.nonBlankString("imdb_id") ?: obj.nonBlankString("id"))
            ?.lowercase(Locale.US)
            ?.takeIf { CINEMETA_IMDB_REGEX.matches(it) }
            ?: return null
        val name = obj.safeTitle("name") ?: return null
        val releaseInfo = obj.nonBlankString("releaseInfo").orEmpty()
        val year = CINEMETA_RELEASE_YEAR_REGEX.find(releaseInfo)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return CinemetaTitleCandidate(
            imdbId = imdbId,
            name = name,
            normalizedName = normalizedTmdbTitle(name),
            year = year,
        )
    }

    private fun fetchSeriesMeta(imdbId: String): CinemetaSeriesMeta? {
        cache?.getSeriesMeta(imdbId)?.let { return it }
        val url = "$CINEMETA_BASE_URL/meta/series/$imdbId.json"
        val json = try {
            request(url, CINEMETA_META_MAX_BYTES)
        } catch (error: CinemetaHttpException) {
            if (error.status == HttpURLConnection.HTTP_NOT_FOUND) null else throw error
        }
        val metaObj = json?.optJSONObject("meta")?.takeIf { metaMatchesImdbId(it, imdbId) } ?: return null
        val parsed = parseSeriesMeta(metaObj)
        cache?.putSeriesMeta(imdbId, parsed)
        return parsed
    }

    private fun metaMatchesImdbId(metaObj: JSONObject, expectedImdbId: String): Boolean {
        val returnedId = (metaObj.nonBlankString("imdb_id") ?: metaObj.nonBlankString("id"))
            ?.lowercase(Locale.US)
        return returnedId == expectedImdbId
    }

    private fun parseSeriesMeta(metaObj: JSONObject): CinemetaSeriesMeta {
        val seriesTitle = metaObj.safeTitle("name")
        val videos = metaObj.optJSONArray("videos")
        val episodes = HashMap<Pair<Int, Int>, String?>()
        val regularSeasons = HashSet<Int>()
        if (videos != null) {
            for (index in 0 until videos.length()) {
                val parsed = parseVideoEpisode(videos.optJSONObject(index)) ?: continue
                if (parsed.season > 0) regularSeasons.add(parsed.season)
                val key = parsed.season to parsed.episode
                if (!episodes.containsKey(key) || episodes[key] == null) {
                    episodes[key] = parsed.title
                }
            }
        }
        return CinemetaSeriesMeta(
            title = seriesTitle,
            episodes = episodes,
            regularSeasons = regularSeasons,
        )
    }

    private fun parseVideoEpisode(entry: JSONObject?): ParsedVideoEpisode? {
        if (entry == null) return null
        val season = entry.strictInt("season")?.takeIf { it >= 0 } ?: return null
        val episode = (entry.strictInt("episode") ?: entry.strictInt("number"))
            ?.takeIf { it > 0 }
            ?: return null
        val rawTitle = entry.safeTitle("name") ?: entry.safeTitle("title")
        return ParsedVideoEpisode(
            season = season,
            episode = episode,
            title = sanitizeCinemetaEpisodeTitle(rawTitle),
        )
    }
}

private fun sanitizeCinemetaEpisodeTitle(raw: String?): String? =
    raw?.trim()?.takeIf { it.isNotEmpty() && !CINEMETA_PLACEHOLDER_EPISODE_REGEX.matches(it) }

private fun isDistinctiveDisambiguationEpisodeTitle(normalized: String): Boolean =
    normalized.length >= CINEMETA_MIN_EPISODE_TITLE_LEN &&
        normalized !in CINEMETA_GENERIC_DISAMBIGUATION_TITLES &&
        !CINEMETA_GENERIC_NUMBERED_TITLE_REGEX.matches(normalized)

private fun JSONObject.nonBlankString(key: String): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

internal fun requestCinemetaJson(url: String, maxBytes: Int): JSONObject {
    var currentUrl = URL(url)
    var attempt = 0
    while (true) {
        checkCinemetaNotInterrupted()
        val connection = currentUrl.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CINEMETA_CONNECT_TIMEOUT_MS
            connection.readTimeout = CINEMETA_READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "mpvNova")
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_OK) {
                val bytes = connection.inputStream.use { it.readCinemetaBoundedBytes(maxBytes) }
                return JSONObject(bytes.toString(Charsets.UTF_8))
            }
            val nextUrl = if (attempt < CINEMETA_MAX_REDIRECTS) {
                resolveAllowedCinemetaRedirect(currentUrl, status, connection.getHeaderField("Location"))
            } else {
                null
            }
            currentUrl = nextUrl ?: throw CinemetaHttpException(status)
            attempt++
        } finally {
            connection.disconnect()
        }
    }
}

private fun checkCinemetaNotInterrupted() {
    if (Thread.currentThread().isInterrupted) throw IOException("Lookup cancelled")
}

private fun resolveAllowedCinemetaRedirect(
    currentUrl: URL,
    status: Int,
    location: String?,
): URL? {
    if (!isCinemetaRedirectStatus(status)) return null
    val trimmed = location?.trim()?.takeIf(::isSafeRedirectLocation) ?: return null
    val resolved = runCatching { URL(currentUrl, trimmed) }.getOrNull() ?: return null
    val uri = runCatching { resolved.toURI() }.getOrNull() ?: return null
    return resolved.takeIf { isAllowedCinemetaUri(uri) }
}

private fun isSafeRedirectLocation(location: String): Boolean =
    location.isNotEmpty() &&
        location.length <= CINEMETA_MAX_LOCATION_LENGTH &&
        location.none { it < ' ' || it == CINEMETA_ASCII_DEL || it == '\\' }

private fun isAllowedCinemetaUri(uri: java.net.URI): Boolean {
    val host = uri.host?.lowercase(Locale.US) ?: return false
    val validScheme = uri.scheme.equals("https", ignoreCase = true)
    val validPort = uri.port == -1 || uri.port == HTTPS_DEFAULT_PORT
    val allowedHost = host == "strem.io" || host.endsWith(".strem.io")
    return validScheme && uri.rawUserInfo == null && validPort && allowedHost
}

private fun isCinemetaRedirectStatus(status: Int): Boolean =
    status == HttpURLConnection.HTTP_MOVED_PERM ||
        status == HttpURLConnection.HTTP_MOVED_TEMP ||
        status == HttpURLConnection.HTTP_SEE_OTHER ||
        status == HTTP_TEMPORARY_REDIRECT ||
        status == HTTP_PERMANENT_REDIRECT

private fun InputStream.readCinemetaBoundedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(CINEMETA_HTTP_BUFFER_SIZE)
    while (true) {
        if (Thread.currentThread().isInterrupted) throw IOException("Lookup cancelled")
        val count = read(buffer)
        if (count < 0) break
        if (output.size() + count > limit) throw IOException("Cinemeta response too large")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
