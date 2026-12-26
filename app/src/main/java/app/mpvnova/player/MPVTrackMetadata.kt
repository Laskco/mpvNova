package app.mpvnova.player

import org.json.JSONArray
import org.json.JSONException

internal fun MPVActivity.listTrackMeta(type: String): List<TrackMeta> {
    val snapshot = player.trackSnapshot
    if (snapshot.isNotEmpty()) {
        return snapshot.mapNotNull { entry ->
            if (entry.type == type) TrackMeta(entry.id, entry.title, entry.lang, entry.forced) else null
        }
    }
    return buildList {
        forEachTrackMeta({ it == type }) { _, track -> add(track) }
    }
}

internal fun listAudioAndSubtitleMeta(): Pair<List<TrackMeta>, List<TrackMeta>> {
    val audio = mutableListOf<TrackMeta>()
    val subtitles = mutableListOf<TrackMeta>()
    forEachTrackMeta({ it == "audio" || it == "sub" }) { type, track ->
        if (type == "audio") audio.add(track) else subtitles.add(track)
    }
    return audio to subtitles
}

internal fun findTrackMeta(type: String, id: Int): TrackMeta? {
    if (id == -1) return null
    var found: TrackMeta? = null
    forEachTrackMeta({ it == type }) { _, track ->
        if (found == null && track.mpvId == id) found = track
    }
    return found
}

private inline fun forEachTrackMeta(
    accepts: (String) -> Boolean,
    onTrack: (String, TrackMeta) -> Unit,
) {
    val rawJson = mpvGetPropertyString("track-list")
    if (rawJson != null && forEachTrackMetaFromJson(rawJson, accepts, onTrack)) {
        return
    }
    val count = mpvGetPropertyInt("track-list/count") ?: return
    for (index in 0 until count) {
        val prefix = "track-list/$index"
        val type = mpvGetPropertyString("$prefix/type")?.takeIf(accepts) ?: continue
        mpvGetPropertyInt("$prefix/id")?.let { id -> onTrack(type, readTrackMeta(prefix, id)) }
    }
}

private inline fun forEachTrackMetaFromJson(
    rawJson: String,
    accepts: (String) -> Boolean,
    onTrack: (String, TrackMeta) -> Unit,
): Boolean {
    val array = try {
        JSONArray(rawJson)
    } catch (_: JSONException) {
        return false
    }
    for (index in 0 until array.length()) {
        val entry = array.optJSONObject(index)
        val type = (entry?.opt("type") as? String)?.takeIf(accepts)
        val id = entry?.strictInt("id")
        if (type != null && id != null) {
            val title = (entry.opt("title") as? String).orEmpty()
            val lang = (entry.opt("lang") as? String).orEmpty()
            val forced = entry.optBoolean("forced", false)
            onTrack(type, TrackMeta(id, title, lang, forced))
        }
    }
    return true
}

private fun readTrackMeta(prefix: String, id: Int): TrackMeta {
    val title = mpvGetPropertyString("$prefix/title") ?: ""
    val lang = mpvGetPropertyString("$prefix/lang") ?: ""
    val forced = mpvGetPropertyBoolean("$prefix/forced") == true
    return TrackMeta(id, title, lang, forced)
}
