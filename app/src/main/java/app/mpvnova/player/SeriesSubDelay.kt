package app.mpvnova.player

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.roundToLong

internal const val SERIES_SUB_DELAYS_KEY = "series_sub_delays_v1"

internal data class SavedSeriesSubDelay(
    val primaryMs: Long,
    val secondaryMs: Long = 0L,
)

internal fun computeOneTapSubStartDelayMs(
    timePosSec: Double,
    subStartSec: Double,
    minDelayMs: Long,
    maxDelayMs: Long,
): Long? {
    if (!timePosSec.isFinite() || !subStartSec.isFinite() || subStartSec < 0.0) return null
    val rawDelayMs = ((timePosSec - subStartSec) * MPV_MILLIS_PER_SECOND_DOUBLE).roundToLong()
    return rawDelayMs.coerceIn(minDelayMs, maxDelayMs)
}

// Bounded LRU cache of per-series subtitle delays stored in default SharedPreferences so full backup includes it.
internal class SeriesSubDelayCache(serialized: String?) {
    private val entries = linkedMapOf<String, SavedSeriesSubDelay>()

    init {
        try {
            val rows = JSONArray(serialized?.takeIf { it.length <= SERIES_SUB_DELAY_TEXT_LIMIT } ?: "[]")
            val startIndex = maxOf(0, rows.length() - SERIES_SUB_DELAY_CACHE_LIMIT)
            for (index in startIndex until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val key = row.optString("series")
                if (key.isNotBlank() && key.length <= SERIES_SUB_DELAY_KEY_LIMIT) {
                    entries[key] = SavedSeriesSubDelay(
                        primaryMs = clampSeriesSubDelayMs(row.optLong("primaryMs", 0L)),
                        secondaryMs = clampSeriesSubDelayMs(row.optLong("secondaryMs", 0L)),
                    )
                }
            }
        } catch (_: JSONException) {
            entries.clear()
        }
    }

    fun get(key: String): SavedSeriesSubDelay? = entries[key]

    fun put(key: String, delay: SavedSeriesSubDelay) {
        if (key.isBlank() || key.length > SERIES_SUB_DELAY_KEY_LIMIT) return
        entries.remove(key)
        entries[key] = SavedSeriesSubDelay(
            primaryMs = clampSeriesSubDelayMs(delay.primaryMs),
            secondaryMs = clampSeriesSubDelayMs(delay.secondaryMs),
        )
        while (entries.size > SERIES_SUB_DELAY_CACHE_LIMIT) {
            entries.remove(entries.keys.first())
        }
    }

    fun remove(key: String): Boolean = entries.remove(key) != null

    fun isEmpty(): Boolean = entries.isEmpty()

    fun serialize(): String = JSONArray().apply {
        entries.forEach { (key, delay) ->
            put(
                JSONObject()
                    .put("series", key)
                    .put("primaryMs", delay.primaryMs)
                    .put("secondaryMs", delay.secondaryMs),
            )
        }
    }.toString()
}

private fun clampSeriesSubDelayMs(delayMs: Long): Long = delayMs.coerceIn(
    (SUB_DELAY_MIN_SEC * MPV_MILLIS_PER_SECOND_DOUBLE).toLong(),
    (SUB_DELAY_MAX_SEC * MPV_MILLIS_PER_SECOND_DOUBLE).toLong(),
)

private const val SERIES_SUB_DELAY_CACHE_LIMIT = 200
private const val SERIES_SUB_DELAY_KEY_LIMIT = 512
private const val SERIES_SUB_DELAY_TEXT_LIMIT = 500_000
