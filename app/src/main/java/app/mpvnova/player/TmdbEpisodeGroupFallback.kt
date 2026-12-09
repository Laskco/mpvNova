package app.mpvnova.player

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

private const val TMDB_GROUP_TYPE_ORIGINAL_AIR_DATE = 1
private const val TMDB_GROUP_TYPE_TV = 6
private const val TMDB_GROUP_TYPE_PRODUCTION = 7
private const val MAX_EPISODE_GROUP_LOOKUPS = 4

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
@Suppress("ReturnCount") // Each guard keeps the local title on missing or ambiguous TMDB group metadata.
internal fun resolveTmdbEpisodeGroupTitle(
    seriesId: Int,
    query: TmdbTitleQuery,
    token: String,
    request: (String, String) -> JSONObject,
    report: (String) -> Unit,
): String? {
    val season = query.season?.takeIf { it > 0 } ?: return null
    val episode = query.episode?.takeIf { it > 0 } ?: return null
    val listResponse = requestOrNull("tv/$seriesId/episode_groups?language=en-US", token, request) ?: return null
    val candidates = seasonalGroupRefs(listResponse, season)
    if (candidates.isEmpty() || candidates.size > MAX_EPISODE_GROUP_LOOKUPS) return null

    val resolvedTitles = candidates.mapNotNull { ref ->
        val encodedId = URLEncoder.encode(ref.id, "UTF-8")
        val groupResponse = requestOrNull("tv/episode_group/$encodedId?language=en-US", token, request)
            ?: return@mapNotNull null
        if (groupResponse.optString("id") != ref.id) return@mapNotNull null
        extractEpisodeTitleFromGroup(groupResponse, season, episode)
    }
    if (resolvedTitles.isEmpty()) return null

    val distinctNormalized = resolvedTitles.map(::normalizedTmdbTitle).distinct()
    if (distinctNormalized.size > 1) {
        report("verified series; ambiguous episode groups")
        return null
    }
    return resolvedTitles.first()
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

private fun parseSeasonalGroupRef(entry: JSONObject?, season: Int): EpisodeGroupRef? {
    entry ?: return null
    val id = (entry.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val type = entry.strictInt("type") ?: return null
    val groupCount = entry.strictInt("group_count") ?: 0
    return EpisodeGroupRef(id = id, type = type)
        .takeIf { type in SEASONAL_GROUP_TYPE_PRIORITY && groupCount >= season }
}

@Suppress("ReturnCount") // Rejects malformed or ambiguous season/episode numbering inside a group.
private fun extractEpisodeTitleFromGroup(
    groupResponse: JSONObject,
    season: Int,
    episode: Int,
): String? {
    val groups = groupResponse.optJSONArray("groups") ?: return null
    val nonSpecialGroups = collectNonSpecialGroups(groups)
    val seasonGroup = selectSeasonGroup(nonSpecialGroups, season) ?: return null
    val episodes = seasonGroup.optJSONArray("episodes") ?: return null
    return findEpisodeTitleByOrder(episodes, episode - 1)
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

private fun findEpisodeTitleByOrder(episodes: JSONArray, targetOrder: Int): String? {
    var matched: String? = null
    for (index in 0 until episodes.length()) {
        val ep = episodes.optJSONObject(index) ?: continue
        if (ep.strictInt("order") == targetOrder) {
            if (matched != null) return null // Duplicate order is ambiguous.
            matched = ep.safeTitle("name") ?: return null
        }
    }
    return matched
}
