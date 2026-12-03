package app.mpvnova.player

import androidx.preference.PreferenceManager.getDefaultSharedPreferences

internal fun MPVActivity.applySavedDelayDefaults() {
    mpvSetOptionString("audio-delay", delaySecondsString(audioSession.savedAudioDelayMs))
    mpvSetOptionString("sub-delay", delaySecondsString(audioSession.savedSubDelayMs))
    mpvSetOptionString("secondary-sub-delay", delaySecondsString(audioSession.savedSecondarySubDelayMs))
}

internal fun MPVActivity.saveAudioDelayDefault(delayMs: Long) {
    audioSession.savedAudioDelayMs = delayMs
    getDefaultSharedPreferences(applicationContext)
        .edit()
        .putLong(PREF_AUDIO_DELAY_MS, delayMs)
        .apply()
    showToast(getString(R.string.audio_delay_remember), formatAudioDelayMs(delayMs))
}

internal fun MPVActivity.clearAudioDelayDefault() {
    audioSession.savedAudioDelayMs = 0L
    getDefaultSharedPreferences(applicationContext)
        .edit()
        .remove(PREF_AUDIO_DELAY_MS)
        .apply()
    showToast(getString(R.string.audio_delay_clear_remembered), getString(R.string.delay_remember_cleared))
}

internal fun MPVActivity.saveSubDelayDefaults(primaryDelayMs: Long, secondaryDelayMs: Long?) {
    audioSession.savedSubDelayMs = primaryDelayMs
    if (secondaryDelayMs != null)
        audioSession.savedSecondarySubDelayMs = secondaryDelayMs
    getDefaultSharedPreferences(applicationContext)
        .edit()
        .putLong(PREF_SUB_DELAY_MS, primaryDelayMs)
        .also { editor ->
            if (secondaryDelayMs != null) {
                editor.putLong(PREF_SECONDARY_SUB_DELAY_MS, secondaryDelayMs)
            }
        }
        .apply()
    mpvSetOptionString("sub-delay", delaySecondsString(primaryDelayMs))
    if (secondaryDelayMs != null) {
        mpvSetOptionString("secondary-sub-delay", delaySecondsString(secondaryDelayMs))
    }
    showToast(getString(R.string.sub_delay_remember), formatAudioDelayMs(primaryDelayMs))
}

internal fun MPVActivity.clearSubDelayDefaults() {
    val livePrimary = currentPrimarySubDelayMs()
    val liveSecondary = currentSecondarySubDelayMs()
    audioSession.savedSubDelayMs = 0L
    audioSession.savedSecondarySubDelayMs = 0L
    getDefaultSharedPreferences(applicationContext)
        .edit()
        .remove(PREF_SUB_DELAY_MS)
        .remove(PREF_SECONDARY_SUB_DELAY_MS)
        .apply()
    mpvSetOptionString("sub-delay", "0")
    mpvSetOptionString("secondary-sub-delay", "0")
    if (livePrimary != 0L) setPrimarySubDelayMs(livePrimary)
    if (liveSecondary != null && liveSecondary != 0L) setSecondarySubDelayMs(liveSecondary)
    showToast(getString(R.string.sub_delay_clear_remembered), getString(R.string.delay_remember_cleared))
}

private fun delaySecondsString(delayMs: Long): String {
    return (delayMs / MPV_MILLIS_PER_SECOND_DOUBLE).toString()
}
