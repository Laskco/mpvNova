package app.mpvnova.player

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

private const val TMDB_GROUP_TYPE_ORIGINAL_AIR_DATE = 1
private const val TMDB_GROUP_TYPE_ABSOLUTE = 2
private const val TMDB_GROUP_TYPE_TV = 6
private const val TMDB_GROUP_TYPE_PRODUCTION = 7
private const val MAX_EPISODE_GROUP_LOOKUPS = 4
private const val ABSOLUTE_EPISODE_GROUP_CACHE_SEASON = -1

private val SEASONAL_GROUP_TYPE_PRIORITY = mapOf(
    TMDB_GROUP_TYPE_TV to 0,
    TMDB_GROUP_TYPE_ORIGINAL_AIR_DATE to 1,
    TMDB_GROUP_TYPE_PRODUCTION to 2,
)

private val SPECIAL_GROUP_PATTERN = Regex("""\b(specials?|ovas?|extras?)\b""", RegexOption.IGNORE_CASE)
private val EXPLICIT_SEASON_PATTERN = Regex(
    """(?:^|\b)(?:season|cour|part|series)\s*0*(\d+)\b|\b0*(\d+)(?:st|nd|rd|th)\s+season\b""",
    RegexOption.IGNORE_CASE,
)

private data class EpisodeGroupRef(
    val id: String,
    val type: Int,
)

/**
 * Fallback lookup for split-cour anime and series where TMDB's default airing order collapses
 * multiple seasons into Season 1 while preserving the standard season split in TMDB Episode Groups.
 * Only called after the direct `tv/{id}/season/{s}/episode/{e}` endpoint returns HTTP 404.
 */
@Suppress("ReturnCount", "LongParameterList") // Guards keep local title on missing or ambiguous TMDB group metadata.
internal fun resolveTmdbEpisodeGroupTitle(
    seriesId: Int,
    query: TmdbTitleQuery,
    token: String,
    request: (String, String) -> JSONObject,
    report: (String) -> Unit,
    cache: TmdbTitleCache? = null,
    tokenFingerprint: String = "",
): String? {
    val season = query.season?.takeIf { it > 0 } ?: return null
    val episode = query.episode?.takeIf { it > 0 } ?: return null
    if (isEpisodeGroupMissCached(cache, tokenFingerprint, seriesId, season)) return null
    val listResponse = requestOrNull("tv/$seriesId/episode_groups?language=en-US", token, request) ?: return null
    val candidateMaps = fetchEpisodeGroupMaps(
        candidates = seasonalGroupRefs(listResponse, season),
        token = token,
        request = request,
    ) { groupResponse -> extractSeasonEpisodeTitlesFromGroup(groupResponse, season) }
    if (candidateMaps.isEmpty()) {
        recordEpisodeGroupMiss(cache, tokenFingerprint, seriesId, season)
        return null
    }

    val seasonData = mergeCandidateSeasonMaps(candidateMaps)
    val resolved = resolveCachedEpisodeGroupTitle(seasonData, episode, report)
    // Only cache the season group when it genuinely resolved the 404'd episode, so a misnumbered
    // episode on a normal season never overrides TMDB's default season endpoint.
    if (resolved != null && cache != null && tokenFingerprint.isNotEmpty()) {
        cache.putEpisodeGroupSeason(tokenFingerprint, seriesId, season, seasonData)
    }
    return resolved
}

@Suppress("ReturnCount", "LongParameterList") // Preserves local title on missing or ambiguous absolute groups.
internal fun resolveTmdbAbsoluteEpisodeTitle(
    seriesId: Int,
    episode: Int,
    token: String,
    request: (String, String) -> JSONObject,
    report: (String) -> Unit,
    cache: TmdbTitleCache? = null,
    tokenFingerprint: String = "",
): String? {
    if (episode <= 0) return null
    if (cache != null && tokenFingerprint.isNotEmpty()) {
        cache.getEpisodeGroupSeason(tokenFingerprint, seriesId, ABSOLUTE_EPISODE_GROUP_CACHE_SEASON)?.let { cached ->
            return resolveCachedEpisodeGroupTitle(cached, episode, report)
        }
    }
    if (isEpisodeGroupMissCached(cache, tokenFingerprint, seriesId, ABSOLUTE_EPISODE_GROUP_CACHE_SEASON)) {
        return null
    }
    val listResponse = requestOrNull("tv/$seriesId/episode_groups?language=en-US", token, request) ?: return null
    val candidateMaps = fetchEpisodeGroupMaps(
        candidates = absoluteGroupRefs(listResponse),
        token = token,
        request = request,
        extract = ::extractAbsoluteEpisodeTitlesFromGroup,
    )
    if (candidateMaps.isEmpty()) {
        recordEpisodeGroupMiss(cache, tokenFingerprint, seriesId, ABSOLUTE_EPISODE_GROUP_CACHE_SEASON)
        return null
    }

    val absoluteData = mergeCandidateSeasonMaps(candidateMaps)
    val resolved = resolveCachedEpisodeGroupTitle(absoluteData, episode, report)
    if (resolved != null && cache != null && tokenFingerprint.isNotEmpty()) {
        cache.putEpisodeGroupSeason(tokenFingerprint, seriesId, ABSOLUTE_EPISODE_GROUP_CACHE_SEASON, absoluteData)
    }
    return resolved
}

private fun isEpisodeGroupMissCached(
    cache: TmdbTitleCache?,
    tokenFingerprint: String,
    seriesId: Int,
    season: Int,
): Boolean = cache != null &&
    tokenFingerprint.isNotEmpty() &&
    cache.isEpisodeGroupSeasonMissed(tokenFingerprint, seriesId, season)

private fun recordEpisodeGroupMiss(
    cache: TmdbTitleCache?,
    tokenFingerprint: String,
    seriesId: Int,
    season: Int,
) {
    if (cache != null && tokenFingerprint.isNotEmpty()) {
        cache.putEpisodeGroupSeasonMiss(tokenFingerprint, seriesId, season)
    }
}

private fun fetchEpisodeGroupMaps(
    candidates: List<EpisodeGroupRef>,
    token: String,
    request: (String, String) -> JSONObject,
    extract: (JSONObject) -> Map<Int, String>?,
): List<Map<Int, String>> {
    if (candidates.isEmpty() || candidates.size > MAX_EPISODE_GROUP_LOOKUPS) return emptyList()
    return candidates.mapNotNull { ref ->
        val encodedId = URLEncoder.encode(ref.id, "UTF-8")
        val groupResponse = requestOrNull("tv/episode_group/$encodedId?language=en-US", token, request)
            ?: return@mapNotNull null
        if (groupResponse.optString("id") != ref.id) return@mapNotNull null
        extract(groupResponse)
    }
}

internal fun resolveCachedEpisodeGroupTitle(
    seasonData: CachedTmdbEpisodeGroupSeason,
    episode: Int,
    report: (String) -> Unit,
): String? {
    if (episode in seasonData.ambiguousEpisodes) {
        report("verified series; ambiguous episode groups")
        return null
    }
    return seasonData.titles[episode]
}

private fun mergeCandidateSeasonMaps(
    candidateMaps: List<Map<Int, String>>,
): CachedTmdbEpisodeGroupSeason {
    val titlesByEpisode = LinkedHashMap<Int, MutableList<String>>()
    for (episodeMap in candidateMaps) {
        for ((episodeNumber, title) in episodeMap) {
            titlesByEpisode.getOrPut(episodeNumber) { mutableListOf() }.add(title)
        }
    }
    val resolvedTitles = LinkedHashMap<Int, String>()
    val ambiguousEpisodes = hashSetOf<Int>()
    for ((episodeNumber, titles) in titlesByEpisode) {
        val distinctNormalized = titles.map(::normalizedTmdbTitle).distinct()
        if (distinctNormalized.size > 1) {
            ambiguousEpisodes.add(episodeNumber)
        } else if (titles.isNotEmpty()) {
            resolvedTitles[episodeNumber] = titles.first()
        }
    }
    return CachedTmdbEpisodeGroupSeason(resolvedTitles, ambiguousEpisodes)
}

private fun requestOrNull(
    path: String,
    token: String,
    request: (String, String) -> JSONObject,
): JSONObject? = try {
    request(path, token)
} catch (error: TmdbHttpException) {
    if (error.status == HttpURLConnection.HTTP_NOT_FOUND) null else throw error
}

private fun seasonalGroupRefs(listResponse: JSONObject, season: Int): List<EpisodeGroupRef> {
    val results = listResponse.optJSONArray("results") ?: return emptyList()
    return (0 until results.length())
        .mapNotNull { index -> parseSeasonalGroupRef(results.optJSONObject(index), season) }
        .sortedBy { SEASONAL_GROUP_TYPE_PRIORITY[it.type] ?: Int.MAX_VALUE }
}

private fun absoluteGroupRefs(listResponse: JSONObject): List<EpisodeGroupRef> {
    val results = listResponse.optJSONArray("results") ?: return emptyList()
    return (0 until results.length()).mapNotNull { index ->
        val entry = results.optJSONObject(index) ?: return@mapNotNull null
        val id = (entry.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val type = entry.strictInt("type") ?: return@mapNotNull null
        EpisodeGroupRef(id = id, type = type).takeIf { type == TMDB_GROUP_TYPE_ABSOLUTE }
    }
}

private fun extractAbsoluteEpisodeTitlesFromGroup(groupResponse: JSONObject): Map<Int, String>? {
    val groups = groupResponse.optJSONArray("groups") ?: return null
    val nonSpecialGroups = collectNonSpecialGroups(groups)
    val soleGroup = nonSpecialGroups.singleOrNull() ?: return null
    val episodes = soleGroup.optJSONArray("episodes") ?: return null
    return extractEpisodeTitlesByNumber(episodes).takeIf { it.isNotEmpty() }
}

private fun parseSeasonalGroupRef(entry: JSONObject?, season: Int): EpisodeGroupRef? {
    entry ?: return null
    val id = (entry.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val type = entry.strictInt("type") ?: return null
    val groupCount = entry.strictInt("group_count") ?: 0
    return EpisodeGroupRef(id = id, type = type)
        .takeIf { type in SEASONAL_GROUP_TYPE_PRIORITY && groupCount >= season }
}

@Suppress("ReturnCount") // Rejects malformed or ambiguous season/episode numbering inside a group.
private fun extractSeasonEpisodeTitlesFromGroup(
    groupResponse: JSONObject,
    season: Int,
): Map<Int, String>? {
    val groups = groupResponse.optJSONArray("groups") ?: return null
    val nonSpecialGroups = collectNonSpecialGroups(groups)
    val seasonGroup = selectSeasonGroup(nonSpecialGroups, season) ?: return null
    val episodes = seasonGroup.optJSONArray("episodes") ?: return null
    return extractEpisodeTitlesByNumber(episodes).takeIf { it.isNotEmpty() }
}

private fun collectNonSpecialGroups(groups: JSONArray): List<JSONObject> =
    (0 until groups.length()).mapNotNull { index ->
        val group = groups.optJSONObject(index)
        val order = group?.strictInt("order") ?: 0
        val name = (group?.opt("name") as? String)?.trim().orEmpty()
        group?.takeIf { order > 0 && !SPECIAL_GROUP_PATTERN.containsMatchIn(name) }
    }

private fun selectSeasonGroup(nonSpecialGroups: List<JSONObject>, season: Int): JSONObject? {
    val explicitMatches = nonSpecialGroups.filter { group ->
        explicitSeasonNumber(group.optString("name")) == season
    }
    if (explicitMatches.size == 1) return explicitMatches.single()
    if (explicitMatches.size > 1) return null

    // Only fall back to numeric group order when orders are unique, 1-based, and not explicitly another season.
    val orders = nonSpecialGroups.mapNotNull { it.strictInt("order") }
    if (orders.size != nonSpecialGroups.size || orders.distinct().size != orders.size) return null
    if (orders.minOrNull() != 1) return null
    val candidate = nonSpecialGroups.singleOrNull { it.strictInt("order") == season } ?: return null
    val explicit = explicitSeasonNumber(candidate.optString("name"))
    return if (explicit == null || explicit == season) candidate else null
}

private fun explicitSeasonNumber(name: String): Int? {
    val match = EXPLICIT_SEASON_PATTERN.find(name) ?: return null
    val digits = match.groupValues[1].ifEmpty { match.groupValues[2] }
    return digits.toIntOrNull()
}

private fun extractEpisodeTitlesByNumber(episodes: JSONArray): Map<Int, String> {
    val titles = LinkedHashMap<Int, String>()
    val invalidOrders = hashSetOf<Int>()
    for (index in 0 until episodes.length()) {
        val ep = episodes.optJSONObject(index)
        val order = ep?.strictInt("order")?.takeIf { it >= 0 }
        if (ep != null && order != null) {
            val title = ep.safeTitle("name")
            if (order in invalidOrders || title == null || titles.containsKey(order)) {
                titles.remove(order)
                invalidOrders.add(order)
            } else {
                titles[order] = title
            }
        }
    }
    return titles.entries.associate { (order, title) -> (order + 1) to title }
}
