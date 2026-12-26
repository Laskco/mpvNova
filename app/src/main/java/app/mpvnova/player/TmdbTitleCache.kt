package app.mpvnova.player

import android.os.SystemClock
import java.security.MessageDigest

internal data class CachedTmdbMatch(
    val match: TmdbTitleMatch?,
    val expiresAtMs: Long,
)

internal data class TmdbSeriesCacheKey(
    val normalizedTitle: String,
    val year: Int?,
)

internal data class CachedTmdbSeries(
    val id: Int,
    val title: String,
)

internal data class CachedTmdbSeriesSeasons(
    val regularSeasonCount: Int,
    val soleRegularSeason: Int?,
    val maxRegularSeasonEpisodeCount: Int,
)

internal data class CachedTmdbEpisodeGroupSeason(
    val titles: Map<Int, String>,
    val ambiguousEpisodes: Set<Int>,
)

private data class TmdbEpisodeGroupSeasonKey(
    val seriesId: Int,
    val season: Int,
)

private data class ExpiringEntry<T>(
    val value: T,
    val expiresAtMs: Long,
)

/**
 * Bounded, access-ordered in-memory TMDB cache shared across player sessions in the same process.
 * Entries are isolated by a SHA-256 fingerprint of the active TMDB credential so changing or
 * clearing the credential immediately invalidates cached results without storing the raw token.
 */
internal class TmdbTitleCache(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var activeTokenFingerprint: String? = null
    private val matches = lruMap<TmdbTitleQuery, CachedTmdbMatch>()
    private val verifiedSeries = lruMap<TmdbSeriesCacheKey, ExpiringEntry<CachedTmdbSeries>>()
    private val seriesSeasons = lruMap<Int, ExpiringEntry<CachedTmdbSeriesSeasons>>()
    private val episodeGroupSeasons =
        lruMap<TmdbEpisodeGroupSeasonKey, ExpiringEntry<CachedTmdbEpisodeGroupSeason>>()
    private val missedEpisodeGroupSeasons = lruMap<TmdbEpisodeGroupSeasonKey, Long>()

    @Synchronized
    fun getMatch(tokenFingerprint: String, query: TmdbTitleQuery): CachedTmdbMatch? {
        if (!matchesActiveToken(tokenFingerprint)) return null
        val entry = matches[query] ?: return null
        if (clock() >= entry.expiresAtMs) {
            matches.remove(query)
            return null
        }
        return entry
    }

    @Synchronized
    fun putMatch(tokenFingerprint: String, query: TmdbTitleQuery, match: TmdbTitleMatch?, ttlMs: Long) {
        if (tokenFingerprint.isEmpty()) return
        ensureTokenScope(tokenFingerprint)
        matches[query] = CachedTmdbMatch(match, clock() + ttlMs)
        trimToCapacity(matches, MAX_MATCH_ENTRIES)
    }

    @Synchronized
    fun getVerifiedSeries(tokenFingerprint: String, key: TmdbSeriesCacheKey): CachedTmdbSeries? {
        if (!matchesActiveToken(tokenFingerprint)) return null
        val entry = verifiedSeries[key] ?: return null
        if (clock() >= entry.expiresAtMs) {
            verifiedSeries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun putVerifiedSeries(
        tokenFingerprint: String,
        key: TmdbSeriesCacheKey,
        series: CachedTmdbSeries,
        ttlMs: Long = DEFAULT_METADATA_TTL_MS,
    ) {
        if (tokenFingerprint.isEmpty()) return
        ensureTokenScope(tokenFingerprint)
        verifiedSeries[key] = ExpiringEntry(series, clock() + ttlMs)
        trimToCapacity(verifiedSeries, MAX_SERIES_ENTRIES)
    }

    @Synchronized
    fun getSeriesSeasons(tokenFingerprint: String, seriesId: Int): CachedTmdbSeriesSeasons? {
        if (!matchesActiveToken(tokenFingerprint)) return null
        val entry = seriesSeasons[seriesId] ?: return null
        if (clock() >= entry.expiresAtMs) {
            seriesSeasons.remove(seriesId)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun putSeriesSeasons(
        tokenFingerprint: String,
        seriesId: Int,
        seasons: CachedTmdbSeriesSeasons,
        ttlMs: Long = DEFAULT_METADATA_TTL_MS,
    ) {
        if (tokenFingerprint.isEmpty()) return
        ensureTokenScope(tokenFingerprint)
        seriesSeasons[seriesId] = ExpiringEntry(seasons, clock() + ttlMs)
        trimToCapacity(seriesSeasons, MAX_SERIES_ENTRIES)
    }

    @Synchronized
    fun getEpisodeGroupSeason(
        tokenFingerprint: String,
        seriesId: Int,
        season: Int,
    ): CachedTmdbEpisodeGroupSeason? {
        if (!matchesActiveToken(tokenFingerprint)) return null
        val key = TmdbEpisodeGroupSeasonKey(seriesId, season)
        val entry = episodeGroupSeasons[key] ?: return null
        if (clock() >= entry.expiresAtMs) {
            episodeGroupSeasons.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun putEpisodeGroupSeason(
        tokenFingerprint: String,
        seriesId: Int,
        season: Int,
        seasonData: CachedTmdbEpisodeGroupSeason,
        ttlMs: Long = DEFAULT_METADATA_TTL_MS,
    ) {
        if (tokenFingerprint.isEmpty()) return
        ensureTokenScope(tokenFingerprint)
        val key = TmdbEpisodeGroupSeasonKey(seriesId, season)
        missedEpisodeGroupSeasons.remove(key)
        episodeGroupSeasons[key] = ExpiringEntry(seasonData, clock() + ttlMs)
        trimToCapacity(episodeGroupSeasons, MAX_EPISODE_GROUP_SEASON_ENTRIES)
    }

    @Synchronized
    fun isEpisodeGroupSeasonMissed(
        tokenFingerprint: String,
        seriesId: Int,
        season: Int,
    ): Boolean {
        if (!matchesActiveToken(tokenFingerprint)) return false
        val key = TmdbEpisodeGroupSeasonKey(seriesId, season)
        val expiresAtMs = missedEpisodeGroupSeasons[key] ?: return false
        if (clock() >= expiresAtMs) {
            missedEpisodeGroupSeasons.remove(key)
            return false
        }
        return true
    }

    @Synchronized
    fun putEpisodeGroupSeasonMiss(
        tokenFingerprint: String,
        seriesId: Int,
        season: Int,
        ttlMs: Long = NEGATIVE_EPISODE_GROUP_TTL_MS,
    ) {
        if (tokenFingerprint.isEmpty()) return
        ensureTokenScope(tokenFingerprint)
        missedEpisodeGroupSeasons[TmdbEpisodeGroupSeasonKey(seriesId, season)] = clock() + ttlMs
        trimToCapacity(missedEpisodeGroupSeasons, MAX_EPISODE_GROUP_SEASON_ENTRIES)
    }

    @Synchronized
    fun clear() {
        activeTokenFingerprint = null
        matches.clear()
        verifiedSeries.clear()
        seriesSeasons.clear()
        episodeGroupSeasons.clear()
        missedEpisodeGroupSeasons.clear()
    }

    private fun matchesActiveToken(tokenFingerprint: String): Boolean =
        tokenFingerprint.isNotEmpty() && activeTokenFingerprint == tokenFingerprint

    private fun ensureTokenScope(tokenFingerprint: String) {
        if (activeTokenFingerprint != tokenFingerprint) {
            matches.clear()
            verifiedSeries.clear()
            seriesSeasons.clear()
            episodeGroupSeasons.clear()
            missedEpisodeGroupSeasons.clear()
            activeTokenFingerprint = tokenFingerprint
        }
    }

    private fun <K, V> lruMap(): LinkedHashMap<K, V> =
        LinkedHashMap(INITIAL_CAPACITY, LOAD_FACTOR, true)

    private fun <K, V> trimToCapacity(map: LinkedHashMap<K, V>, maxEntries: Int) {
        val iterator = map.entries.iterator()
        while (map.size > maxEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        val shared = TmdbTitleCache()
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
        private const val MAX_MATCH_ENTRIES = 128
        private const val MAX_SERIES_ENTRIES = 64
        private const val MAX_EPISODE_GROUP_SEASON_ENTRIES = 32
        private const val DEFAULT_METADATA_TTL_MS = 24 * 60 * 60 * 1000L
        private const val NEGATIVE_EPISODE_GROUP_TTL_MS = 15 * 60 * 1000L
    }
}

internal fun tmdbTokenFingerprint(token: String): String {
    if (token.isEmpty()) return ""
    val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and BYTE_MASK
            append(HEX_CHARS[value ushr HIGH_NIBBLE_SHIFT])
            append(HEX_CHARS[value and LOW_NIBBLE_MASK])
        }
    }
}

private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private const val HEX_CHARS = "0123456789abcdef"
