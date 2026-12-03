package app.mpvnova.player

import androidx.preference.PreferenceManager.getDefaultSharedPreferences

internal fun MPVActivity.applySeriesSubDelay() {
    val key = currentTrackSeriesKey ?: resolveTrackSeriesKey()
    currentSubDelaySeriesKey = key
    if (key == null) return
    val prefs = getDefaultSharedPreferences(applicationContext)
    val saved = SeriesSubDelayCache(prefs.getString(SERIES_SUB_DELAYS_KEY, null)).get(key) ?: return
    // File-local options keep a series subtitle delay isolated from the next movie or series.
    mpvSetPropertyDouble("file-local-options/sub-delay", saved.primaryMs / MPV_MILLIS_PER_SECOND_DOUBLE)
    mpvSetPropertyDouble(
        "file-local-options/secondary-sub-delay",
        saved.secondaryMs / MPV_MILLIS_PER_SECOND_DOUBLE,
    )
}

internal fun MPVActivity.savedSeriesSubDelayForCurrentFile(): SavedSeriesSubDelay? {
    val key = resolveCurrentSubDelaySeriesKey() ?: return null
    val prefs = getDefaultSharedPreferences(applicationContext)
    return SeriesSubDelayCache(prefs.getString(SERIES_SUB_DELAYS_KEY, null)).get(key)
}

internal fun MPVActivity.resolveCurrentSubDelaySeriesKey(): String? {
    return currentSubDelaySeriesKey ?: (currentTrackSeriesKey ?: resolveTrackSeriesKey())?.also {
        currentSubDelaySeriesKey = it
    }
}

internal fun MPVActivity.saveSeriesSubDelay(primaryDelayMs: Long, secondaryDelayMs: Long?): Boolean {
    val key = resolveCurrentSubDelaySeriesKey() ?: return false
    val prefs = getDefaultSharedPreferences(applicationContext)
    val cache = SeriesSubDelayCache(prefs.getString(SERIES_SUB_DELAYS_KEY, null))
    val secondary = secondaryDelayMs ?: cache.get(key)?.secondaryMs ?: 0L
    cache.put(key, SavedSeriesSubDelay(primaryDelayMs, secondary))
    prefs.edit().putString(SERIES_SUB_DELAYS_KEY, cache.serialize()).apply()
    mpvSetPropertyDouble("file-local-options/sub-delay", primaryDelayMs / MPV_MILLIS_PER_SECOND_DOUBLE)
    if (secondaryDelayMs != null) {
        mpvSetPropertyDouble("file-local-options/secondary-sub-delay", secondaryDelayMs / MPV_MILLIS_PER_SECOND_DOUBLE)
    }
    showToast(getString(R.string.sub_delay_save_series), formatAudioDelayMs(primaryDelayMs))
    return true
}

internal fun MPVActivity.clearSeriesSubDelay(): Boolean {
    val key = resolveCurrentSubDelaySeriesKey() ?: return false
    val prefs = getDefaultSharedPreferences(applicationContext)
    val cache = SeriesSubDelayCache(prefs.getString(SERIES_SUB_DELAYS_KEY, null))
    if (!cache.remove(key)) return false
    val editor = prefs.edit()
    if (cache.isEmpty()) editor.remove(SERIES_SUB_DELAYS_KEY)
    else editor.putString(SERIES_SUB_DELAYS_KEY, cache.serialize())
    editor.apply()
    showToast(getString(R.string.sub_delay_clear_series), getString(R.string.delay_remember_cleared))
    return true
}
