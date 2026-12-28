package app.mpvnova.player

import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal fun MPVView.addObserver(observer: MpvEventObserver) {
    addMpvObserver(observer)
}

internal fun MPVView.removeObserver(observer: MpvEventObserver) {
    removeMpvObserver(observer)
}

internal fun MPVView.loadTracks() {
    val off = MPVView.Track(-1, context.getString(R.string.track_off))
    for (list in tracks.values) {
        list.clear()
        list.add(off)
    }
    val jsonTracks = mpvGetPropertyString("track-list")?.let { parseTracksJson(it) }
    if (jsonTracks != null) {
        val snapshot = ArrayList<MPVView.TrackSnapshotEntry>(jsonTracks.size)
        for ((track, meta) in jsonTracks) {
            tracks.getValue(meta.type).add(track)
            snapshot.add(meta)
        }
        trackSnapshot = snapshot
        return
    }
    trackSnapshot = emptyList()
    loadTracksByIndex()
}

private fun MPVView.parseTracksJson(rawJson: String): List<Pair<MPVView.Track, MPVView.TrackSnapshotEntry>>? {
    val array = try {
        JSONArray(rawJson)
    } catch (_: JSONException) {
        return null
    }
    return buildList(array.length()) {
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index)
            if (entry != null) {
                trackFromJsonEntry(entry)?.let(::add)
            }
        }
    }
}

private fun MPVView.trackFromJsonEntry(entry: JSONObject): Pair<MPVView.Track, MPVView.TrackSnapshotEntry>? {
    val type = entry.opt("type") as? String
    return when {
        type == null -> null
        !tracks.containsKey(type) -> {
            Log.w(MPV_VIEW_LOG_TAG, "Got unknown track type: $type")
            null
        }
        else -> {
            val mpvId = entry.strictInt("id")
            val lang = entry.opt("lang") as? String
            val title = entry.opt("title") as? String
            val forced = entry.optBoolean("forced", false)
            val codec = (entry.opt("codec") as? String).orEmpty()
            val external = entry.optBoolean("external", false)
            val externalFilename = entry.opt("external-filename") as? String
            val selected = entry.optBoolean("selected", false)
            val demuxChannelCount = entry.strictInt("demux-channel-count") ?: 0
            val demuxChannels = (entry.opt("demux-channels") as? String).orEmpty()
            mpvId?.let {
                val track = MPVView.Track(mpvId = it, name = formatTrackName(it, lang, title))
                val meta = MPVView.TrackSnapshotEntry(
                    type = type,
                    id = it,
                    title = title.orEmpty(),
                    lang = lang.orEmpty(),
                    forced = forced,
                    codec = codec,
                    external = external,
                    externalFilename = externalFilename,
                    selected = selected,
                    demuxChannelCount = demuxChannelCount,
                    demuxChannels = demuxChannels,
                )
                track to meta
            }
        }
    }
}

private fun MPVView.loadTracksByIndex() {
    val count = mpvGetPropertyInt("track-list/count") ?: return
    // Note that because events are async, properties might disappear at any moment
    // so skip incomplete entries instead of asserting them.
    for (index in 0 until count) {
        trackFromPropertyIndex(index)?.let { (type, track) ->
            tracks.getValue(type).add(track)
        }
    }
}

private fun MPVView.trackFromPropertyIndex(index: Int): Pair<String, MPVView.Track>? {
    val type = mpvGetPropertyString("track-list/$index/type")
    return when {
        type == null -> null
        !tracks.containsKey(type) -> {
            Log.w(MPV_VIEW_LOG_TAG, "Got unknown track type: $type")
            null
        }
        else -> {
            val mpvId = mpvGetPropertyInt("track-list/$index/id")
            val lang = mpvGetPropertyString("track-list/$index/lang")
            val title = mpvGetPropertyString("track-list/$index/title")
            mpvId?.let { type to MPVView.Track(mpvId = it, name = formatTrackName(it, lang, title)) }
        }
    }
}

private fun MPVView.formatTrackName(mpvId: Int, lang: String?, title: String?): String {
    return if (!lang.isNullOrEmpty() && !title.isNullOrEmpty())
        context.getString(R.string.ui_track_title_lang, mpvId, title, lang)
    else if (!lang.isNullOrEmpty() || !title.isNullOrEmpty())
        context.getString(R.string.ui_track_text, mpvId, (lang ?: "") + (title ?: ""))
    else
        context.getString(R.string.ui_track, mpvId)
}

internal fun MPVView.loadPlaylist(): MutableList<MPVView.PlaylistItem> {
    mpvGetPropertyString("playlist")?.let { rawJson ->
        parsePlaylistJson(rawJson)?.let { return it }
    }
    val playlist = mutableListOf<MPVView.PlaylistItem>()
    val count = mpvGetPropertyInt("playlist-count") ?: return playlist
    for (index in 0 until count) {
        val filename = mpvGetPropertyString("playlist/$index/filename") ?: continue
        val title = mpvGetPropertyString("playlist/$index/title")
        playlist.add(MPVView.PlaylistItem(index = index, filename = filename, title = title))
    }
    return playlist
}

private fun parsePlaylistJson(rawJson: String): MutableList<MPVView.PlaylistItem>? {
    val array = try {
        JSONArray(rawJson)
    } catch (_: JSONException) {
        return null
    }
    val playlist = ArrayList<MPVView.PlaylistItem>(array.length())
    for (index in 0 until array.length()) {
        val entry = array.optJSONObject(index)
        val filename = entry?.opt("filename") as? String
        if (filename != null) {
            val title = entry.opt("title") as? String
            playlist.add(MPVView.PlaylistItem(index = index, filename = filename, title = title))
        }
    }
    return playlist
}

// Null means unavailable; only an explicit zero count is a definitive empty list.
internal fun MPVView.loadChapters(): List<MPVView.Chapter>? {
    val rawJson = mpvGetPropertyString(CHAPTER_LIST_PROPERTY)
    if (rawJson != null) {
        parseChaptersJson(rawJson)?.let { return it }
    }
    val count = mpvGetPropertyInt("chapter-list/count") ?: return null
    return if (count == 0) emptyList() else buildList {
        for (index in 0 until count) {
            val time = mpvGetPropertyDouble("chapter-list/$index/time")
            if (time != null && time.isFinite()) {
                val title = mpvGetPropertyString("chapter-list/$index/title")
                add(MPVView.Chapter(index = index, title = title, time = time))
            }
        }
    }.takeIf { it.isNotEmpty() }
}

private fun parseChaptersJson(rawJson: String): List<MPVView.Chapter>? {
    val array = try {
        JSONArray(rawJson)
    } catch (_: JSONException) {
        return null
    }
    if (array.length() == 0) return emptyList()
    return buildList(array.length()) {
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index) ?: continue
            val time = entry.optDouble("time", Double.NaN)
            if (time.isFinite()) {
                val title = entry.opt("title") as? String
                add(MPVView.Chapter(index = index, title = title, time = time))
            }
        }
    }.takeIf { it.isNotEmpty() }
}
