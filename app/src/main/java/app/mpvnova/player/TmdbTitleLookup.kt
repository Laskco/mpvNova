package app.mpvnova.player

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal data class TmdbTitleQuery(
    val title: String,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String? = null,
    val specialMovieFallback: TmdbTitleQuery? = null,
) {
    val isEpisode: Boolean get() = episode != null
    val hasExplicitSeason: Boolean get() = season != null && episode != null

    companion object {
        fun from(local: PlayerTitlePresentation, filename: String? = null): TmdbTitleQuery? =
            TmdbQueryTitle.from(local, filename)
    }
}

internal data class TmdbTitleMatch(
    val title: String,
    val episodeTitle: String?,
    val tmdbId: Int? = null,
)

internal class TmdbTitleLookup(
    private val request: (String, String) -> JSONObject = ::requestTmdbJson,
    private val cache: TmdbTitleCache? = TmdbTitleCache.shared,
) {
    @Suppress("ReturnCount") // Each guard preserves the local title on an incomplete response.
    fun lookup(query: TmdbTitleQuery, token: String, report: (String) -> Unit = {}): TmdbTitleMatch? {
        report("no verified title match")
        val tokenFingerprint = if (cache != null) tmdbTokenFingerprint(token) else ""
        cachedVerifiedSeries(query, tokenFingerprint)?.let { cachedSeries ->
            return resolveEpisodeForSeries(
                seriesId = cachedSeries.id,
                seriesTitle = cachedSeries.title,
                preloadedEpisode = null,
                query = query,
                token = token,
                tokenFingerprint = tokenFingerprint,
                report = report,
            )
        }

        val type = if (query.isEpisode) "tv" else "movie"
        val path = buildSearchPath(query, type)
        val candidates = searchCandidates(path, token, report) ?: return null
        val match = TmdbCandidateMatching(query, type, token, request, report).select(candidates) ?: return null
        val id = match.item.strictInt("id")?.takeIf { it > 0 } ?: return null
        val title = match.item.safeTitle(if (query.isEpisode) "name" else "title") ?: return null
        if (!query.isEpisode) {
            report("matched movie")
            return TmdbTitleMatch(title, null, tmdbId = id)
        }
        if (match.episode == null) {
            cacheVerifiedSeries(tokenFingerprint, query, CachedTmdbSeries(id, title))
        }
        return resolveEpisodeForSeries(
            seriesId = id,
            seriesTitle = title,
            preloadedEpisode = match.episode,
            query = query,
            token = token,
            tokenFingerprint = tokenFingerprint,
            report = report,
        )
    }

    private fun buildSearchPath(query: TmdbTitleQuery, type: String): String {
        val yearParameter = if (query.isEpisode) "first_air_date_year" else "year"
        val encoded = URLEncoder.encode(query.title, "UTF-8")
        val yearFilter = query.year?.let { "&$yearParameter=$it" }.orEmpty()
        return "search/$type?query=$encoded&include_adult=false&language=en-US$yearFilter"
    }

    private fun cachedVerifiedSeries(
        query: TmdbTitleQuery,
        tokenFingerprint: String,
    ): CachedTmdbSeries? {
        if (!query.isEpisode || cache == null || tokenFingerprint.isEmpty()) return null
        val seriesKey = TmdbSeriesCacheKey(normalizedTmdbTitle(query.title), query.year)
        return cache.getVerifiedSeries(tokenFingerprint, seriesKey)
    }

    private fun cacheVerifiedSeries(
        tokenFingerprint: String,
        query: TmdbTitleQuery,
        series: CachedTmdbSeries,
    ) {
        if (cache == null || tokenFingerprint.isEmpty()) return
        val seriesKey = TmdbSeriesCacheKey(normalizedTmdbTitle(query.title), query.year)
        cache.putVerifiedSeries(tokenFingerprint, seriesKey, series)
    }

    @Suppress("ReturnCount", "LongParameterList") // Preserves local title on missing or mismatched episode details.
    private fun resolveEpisodeForSeries(
        seriesId: Int,
        seriesTitle: String,
        preloadedEpisode: JSONObject?,
        query: TmdbTitleQuery,
        token: String,
        tokenFingerprint: String,
        report: (String) -> Unit,
    ): TmdbTitleMatch? {
        report("verified series; episode unavailable")
        val season = query.season
        val episode = query.episode ?: return null
        if (season == null) {
            return resolveBareEpisodeForSeries(
                seriesId = seriesId,
                seriesTitle = seriesTitle,
                episode = episode,
                token = token,
                tokenFingerprint = tokenFingerprint,
                report = report,
            )
        }
        if (preloadedEpisode == null && cache != null) {
            cache.getEpisodeGroupSeason(tokenFingerprint, seriesId, season)?.let { cachedSeason ->
                return resolveCachedEpisodeGroupTitle(cachedSeason, episode, report)?.let {
                    report("matched series and episode via cached episode group")
                    TmdbTitleMatch(seriesTitle, it, tmdbId = seriesId)
                }
            }
        }
        val details = episodeDetails(preloadedEpisode, seriesId, season, episode, token)
        if (details != null) {
            if (details.strictInt("season_number") != season ||
                details.strictInt("episode_number") != episode
            ) return null
            return details.safeTitle("name")?.let {
                report("matched series and episode")
                TmdbTitleMatch(seriesTitle, it, tmdbId = seriesId)
            }
        }
        resolveTmdbEpisodeGroupTitle(
            seriesId = seriesId,
            query = query,
            token = token,
            request = request,
            report = report,
            cache = cache,
            tokenFingerprint = tokenFingerprint,
        )?.let {
            report("matched series and episode via episode group")
            return TmdbTitleMatch(seriesTitle, it, tmdbId = seriesId)
        }
        val specialMovie = query.specialMovieFallback?.takeIf { season == 0 } ?: return null
        return lookup(specialMovie, token) {}?.let { movieMatch ->
            report("matched Season 0 special as movie")
            TmdbTitleMatch(seriesTitle, movieMatch.title, tmdbId = seriesId)
        }
    }

    @Suppress("ReturnCount", "LongParameterList") // Rejects multi-season ambiguity unless absolute numbering applies.
    private fun resolveBareEpisodeForSeries(
        seriesId: Int,
        seriesTitle: String,
        episode: Int,
        token: String,
        tokenFingerprint: String,
        report: (String) -> Unit,
    ): TmdbTitleMatch? {
        val seasonsInfo = fetchSeriesSeasons(seriesId, token, tokenFingerprint) ?: return null
        val soleSeason = seasonsInfo.soleRegularSeason
        if (seasonsInfo.regularSeasonCount == 1 && soleSeason != null) {
            val details = episodeDetails(null, seriesId, soleSeason, episode, token) ?: return null
            if (details.strictInt("season_number") != soleSeason ||
                details.strictInt("episode_number") != episode
            ) return null
            return details.safeTitle("name")?.let {
                report("matched single-season series and episode")
                TmdbTitleMatch(seriesTitle, it, tmdbId = seriesId)
            }
        }
        if (seasonsInfo.regularSeasonCount > 1 &&
            seasonsInfo.maxRegularSeasonEpisodeCount > 0 &&
            episode > seasonsInfo.maxRegularSeasonEpisodeCount
        ) {
            return resolveTmdbAbsoluteEpisodeTitle(
                seriesId = seriesId,
                episode = episode,
                token = token,
                request = request,
                report = report,
                cache = cache,
                tokenFingerprint = tokenFingerprint,
            )?.let {
                report("matched series and episode via absolute episode group")
                TmdbTitleMatch(seriesTitle, it, tmdbId = seriesId)
            }
        }
        report(
            if (seasonsInfo.regularSeasonCount > 1) {
                "multi-season series without explicit season"
            } else {
                "verified series; episode unavailable"
            },
        )
        return null
    }

    @Suppress("ReturnCount") // Missing or malformed TMDB series metadata must keep local title.
    private fun fetchSeriesSeasons(
        seriesId: Int,
        token: String,
        tokenFingerprint: String,
    ): CachedTmdbSeriesSeasons? {
        if (cache != null && tokenFingerprint.isNotEmpty()) {
            cache.getSeriesSeasons(tokenFingerprint, seriesId)?.let { return it }
        }
        val details = requestSeriesDetails(seriesId, token) ?: return null
        val parsed = parseRegularSeriesSeasons(details) ?: return null
        if (cache != null && tokenFingerprint.isNotEmpty()) {
            cache.putSeriesSeasons(tokenFingerprint, seriesId, parsed)
        }
        return parsed
    }

    private fun requestSeriesDetails(seriesId: Int, token: String): JSONObject? {
        val details = try {
            request("tv/$seriesId?language=en-US", token)
        } catch (error: TmdbHttpException) {
            if (error.status == HttpURLConnection.HTTP_NOT_FOUND) return null else throw error
        }
        return details.takeIf { it.strictInt("id") == seriesId }
    }

    @Suppress("ReturnCount") // Fail closed if any season row is malformed.
    private fun parseRegularSeriesSeasons(details: JSONObject): CachedTmdbSeriesSeasons? {
        val seasonsArray = details.optJSONArray("seasons") ?: return null
        val regular = mutableListOf<Pair<Int, Int>>()
        for (i in 0 until seasonsArray.length()) {
            val seasonObj = seasonsArray.optJSONObject(i) ?: return null
            val number = seasonObj.strictInt("season_number") ?: return null
            val count = seasonObj.strictInt("episode_count") ?: return null
            if (number > 0 && count > 0) {
                regular += number to count
            }
        }
        val maxEpisodeCount = regular.maxOfOrNull { it.second } ?: 0
        return CachedTmdbSeriesSeasons(
            regularSeasonCount = regular.size,
            soleRegularSeason = regular.singleOrNull()?.first,
            maxRegularSeasonEpisodeCount = maxEpisodeCount,
        )
    }

    private fun episodeDetails(
        preloadedEpisode: JSONObject?, id: Int, season: Int, episode: Int, token: String,
    ): JSONObject? = preloadedEpisode ?: try {
        request("tv/$id/season/$season/episode/$episode?language=en-US", token)
    } catch (error: TmdbHttpException) {
        if (error.status == HttpURLConnection.HTTP_NOT_FOUND) null else throw error
    }

    @Suppress("ReturnCount") // Only complete, bounded search results can establish uniqueness.
    private fun searchCandidates(path: String, token: String, report: (String) -> Unit): List<JSONObject>? {
        report("incomplete search response")
        val first = request(path, token)
        val pages = first.strictInt("total_pages") ?: return null
        val total = first.strictInt("total_results")?.takeIf { it >= 0 } ?: return null
        if (pages > MAX_SEARCH_PAGES || pages < 0) {
            report("search too broad; keeping local title")
            return null
        }
        if (pages == 0 && total != 0) return null
        val candidates = mutableListOf<JSONObject>()
        for (page in 1..maxOf(pages, 1)) {
            val response = if (page == 1) first else request("$path&page=$page", token)
            if (!hasSearchEnvelope(response, page, pages, total)) return null
            candidates += pageCandidates(response) ?: return null
        }
        val unique = candidates.distinctBy { it.strictInt("id") }
        if (candidates.size != total || unique.size != total) return null
        report(if (candidates.isEmpty()) "search returned no results" else "no verified title match")
        return unique
    }

    private fun hasSearchEnvelope(response: JSONObject, page: Int, pages: Int, total: Int): Boolean =
        response.strictInt("page") == page && response.strictInt("total_pages") == pages &&
            response.strictInt("total_results") == total

    @Suppress("ReturnCount") // Malformed rows make the entire candidate set indeterminate.
    private fun pageCandidates(response: JSONObject): List<JSONObject>? {
        val results = response.optJSONArray("results") ?: return null
        return (0 until results.length()).map { index ->
            val result = results.optJSONObject(index) ?: return null
            result.takeIf { (it.strictInt("id") ?: 0) > 0 } ?: return null
        }
    }

    companion object {
        private const val MAX_SEARCH_PAGES = 2
    }
}

private const val MAX_TMDB_TITLE_LENGTH = 512

internal fun JSONObject.safeTitle(key: String): String? = (opt(key) as? String)?.trim()?.takeIf {
    it.length in 1..MAX_TMDB_TITLE_LENGTH && TmdbQueryTitle.hasSearchableText(it)
}

internal fun JSONObject.strictInt(key: String): Int? {
    val value = opt(key)
    return when {
        value is Int -> value
        value is Long && value in Int.MIN_VALUE..Int.MAX_VALUE -> value.toInt()
        else -> null
    }
}

private const val TMDB_TIMEOUT_MS = 6000
private const val TMDB_MAX_RESPONSE_BYTES = 512 * 1024

internal fun tmdbAuthenticatedPath(path: String, credential: String): String {
    if (!TmdbSettings.isApiKey(credential)) return path
    val separator = if ('?' in path) '&' else '?'
    return "$path${separator}api_key=$credential"
}

internal class TmdbHttpException(val status: Int) : IOException("TMDB request failed with HTTP $status")

internal fun requestTmdbJson(path: String, token: String): JSONObject {
    if (Thread.currentThread().isInterrupted) throw IOException("Lookup cancelled")
    val authenticatedPath = tmdbAuthenticatedPath(path, token)
    val connection = URL("https://api.themoviedb.org/3/$authenticatedPath").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = TMDB_TIMEOUT_MS
        connection.readTimeout = TMDB_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        if (!TmdbSettings.isApiKey(token)) connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_OK) throw TmdbHttpException(status)
        val bytes = connection.inputStream.use { it.readBytesBounded(TMDB_MAX_RESPONSE_BYTES) }
        return JSONObject(bytes.toString(Charsets.UTF_8))
    } finally {
        connection.disconnect()
    }
}

private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        if (Thread.currentThread().isInterrupted) throw IOException("Lookup cancelled")
        val count = read(buffer)
        if (count < 0) break
        if (output.size() + count > limit) throw IOException("TMDB response too large")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
