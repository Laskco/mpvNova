package app.mpvnova.player.network

import android.os.Build
import app.mpvnova.player.BuildConfig
import app.mpvnova.player.Utils
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private const val JELLYFIN_CONNECT_TIMEOUT_MS = 10_000
private const val JELLYFIN_READ_TIMEOUT_MS = 15_000
private const val JELLYFIN_HTTP_OK_MIN = 200
private const val JELLYFIN_HTTP_NO_CONTENT = 204
private const val JELLYFIN_HTTP_OK_MAX = 299
private const val JELLYFIN_HTTP_UNAUTHORIZED = 401
private const val JELLYFIN_RESUME_PATH = "_resume"
private const val JELLYFIN_ITEMS_LIMIT = 500
private const val JELLYFIN_MAX_PAGES = 20
private const val JELLYFIN_RESUME_LIMIT = 40
private const val TICKS_PER_MS = 10_000L

internal data class JellyfinStreamRequest(
    val url: String,
    val headers: Map<String, String>,
)

internal data class JellyfinSubtitleTrack(
    val title: String,
    val url: String,
)

private data class JellyfinSession(
    val connectionKey: String,
    val userId: String,
    val accessToken: String,
)

private data class JsonWithSession(
    val json: JSONObject,
    val session: JellyfinSession,
)

internal object JellyfinClient {
    private val sessionLock = Any()
    private val sessions = LinkedHashMap<String, JellyfinSession>()
    private val audioItemKeys = HashSet<String>()

    fun invalidateServer(serverId: String) {
        synchronized(sessionLock) {
            sessions.remove(serverId)
            val prefix = "$serverId|"
            audioItemKeys.removeAll { it.startsWith(prefix) }
        }
    }

    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val session = ensureSession(server)
        val cleanRel = NetworkModels.normalizeRelativePath(relativePath)
        return when {
            cleanRel.isEmpty() -> listRootViews(server, session)
            cleanRel == JELLYFIN_RESUME_PATH -> listResumeItems(server, session)
            else -> listFolderItems(server, session, cleanRel)
        }
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val startMs = System.currentTimeMillis()
        invalidateServer(server.id)
        val entries = listDirectory(server, "")
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        return NetworkTestResult(true, "Connected (${entries.size} libraries, ${elapsed}ms)")
    }

    fun buildStreamRequest(server: NetworkServer, relativePath: String): JellyfinStreamRequest {
        val session = ensureSession(server)
        val itemId = extractItemId(relativePath)
        val encodedId = NetworkModels.percentEncodeSegment(itemId)
        val base = server.buildHttpBaseUrl().trimEnd('/')
        val isAudio = synchronized(sessionLock) { "${server.id}|$itemId" in audioItemKeys }
        val streamUrl = if (isAudio) {
            "$base/Audio/$encodedId/stream?static=true"
        } else {
            "$base/Videos/$encodedId/stream?static=true"
        }
        return JellyfinStreamRequest(
            url = streamUrl,
            headers = authHeaders(session.accessToken),
        )
    }

    fun fetchExternalSubtitles(server: NetworkServer, relativePath: String): List<JellyfinSubtitleTrack> =
        runCatching {
            val session = ensureSession(server)
            val itemId = extractItemId(relativePath)
            val encodedId = NetworkModels.percentEncodeSegment(itemId)
            val base = server.buildHttpBaseUrl().trimEnd('/')
            val resp = getJsonWithRetry(server, session) { s ->
                val encodedUser = NetworkModels.percentEncodeSegment(s.userId)
                "$base/Users/$encodedUser/Items/$encodedId"
            }
            val activeSession = resp.session
            val sources = resp.json.optJSONArray("MediaSources") ?: return@runCatching emptyList()
            val firstSource = sources.optJSONObject(0) ?: return@runCatching emptyList()
            val mediaSourceId = firstSource.optString("Id", itemId)
            val streams = firstSource.optJSONArray("MediaStreams") ?: return@runCatching emptyList()
            val result = ArrayList<JellyfinSubtitleTrack>()
            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i)
                val track = st?.let {
                    parseExternalSubtitleStream(base, itemId, mediaSourceId, activeSession.accessToken, it)
                }
                if (track != null) result.add(track)
            }
            result
        }.getOrDefault(emptyList())

    private fun parseExternalSubtitleStream(
        base: String,
        itemId: String,
        mediaSourceId: String,
        accessToken: String,
        st: JSONObject,
    ): JellyfinSubtitleTrack? {
        if (!st.optString("Type").equals("Subtitle", ignoreCase = true)) return null
        if (!st.optBoolean("IsExternal", false)) return null
        val index = st.optInt("Index", -1)
        if (index < 0) return null
        val codec = st.optString("Codec", "srt").lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]"), "")
            .ifEmpty { "srt" }
        val lang = st.optString("Language", "").ifEmpty { st.optString("DisplayTitle", "sub$index") }
        val encodedItem = NetworkModels.percentEncodeSegment(itemId)
        val encodedSource = NetworkModels.percentEncodeSegment(mediaSourceId)
        val subUrl = "$base/Videos/$encodedItem/$encodedSource/Subtitles/$index/Stream.$codec?api_key=${
            NetworkModels.percentEncodeSegment(accessToken)
        }"
        return JellyfinSubtitleTrack(title = "$lang.$codec", url = subUrl)
    }

    private fun listRootViews(server: NetworkServer, session: JellyfinSession): List<NetworkEntry> {
        val base = server.buildHttpBaseUrl().trimEnd('/')
        val json = getJsonWithRetry(server, session) { s ->
            "$base/Users/${NetworkModels.percentEncodeSegment(s.userId)}/Views"
        }.json
        val items = json.optJSONArray("Items") ?: JSONArray()
        val entries = ArrayList<NetworkEntry>(items.length() + 1)
        entries.add(
            NetworkEntry(
                name = "Continue Watching",
                path = JELLYFIN_RESUME_PATH,
                isDirectory = true,
                isShareRoot = true,
            ),
        )
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val id = obj.optString("Id", "").trim()
            val name = obj.optString("Name", "").trim()
            if (id.isNotEmpty() && name.isNotEmpty()) {
                entries.add(
                    NetworkEntry(
                        name = name,
                        path = NetworkModels.percentEncodeSegment(id),
                        isDirectory = true,
                        isShareRoot = true,
                    ),
                )
            }
        }
        return entries
    }

    private fun listResumeItems(server: NetworkServer, session: JellyfinSession): List<NetworkEntry> {
        val base = server.buildHttpBaseUrl().trimEnd('/')
        val json = getJsonWithRetry(server, session) { s ->
            "$base/Users/${NetworkModels.percentEncodeSegment(s.userId)}/Items/Resume?Limit=$JELLYFIN_RESUME_LIMIT" +
                "&Fields=Path,MediaSources,UserData&MediaTypes=Video,Audio"
        }.json
        return parseItemsArray(server.id, json.optJSONArray("Items"), JELLYFIN_RESUME_PATH)
    }

    private fun listFolderItems(
        server: NetworkServer,
        session: JellyfinSession,
        cleanRel: String,
    ): List<NetworkEntry> {
        val parentId = NetworkModels.percentEncodeSegment(extractItemId(cleanRel))
        val base = server.buildHttpBaseUrl().trimEnd('/')
        val allEntries = ArrayList<NetworkEntry>()
        var activeSession = session
        var startIndex = 0
        var page = 0
        var hasMore = true
        while (hasMore && page < JELLYFIN_MAX_PAGES) {
            val resp = getJsonWithRetry(server, activeSession) { s ->
                "$base/Users/${NetworkModels.percentEncodeSegment(s.userId)}/Items?ParentId=$parentId" +
                    "&SortBy=IsFolder,IndexNumber,SortName&SortOrder=Ascending" +
                    "&Fields=Path,MediaSources,UserData&StartIndex=$startIndex&Limit=$JELLYFIN_ITEMS_LIMIT"
            }
            activeSession = resp.session
            val batch = resp.json.optJSONArray("Items")
            val returned = batch?.length() ?: 0
            if (returned > 0) {
                allEntries.addAll(parseItemsArray(server.id, batch, cleanRel))
                startIndex += returned
                val total = resp.json.optInt("TotalRecordCount", -1)
                hasMore = if (total >= 0) startIndex < total else returned >= JELLYFIN_ITEMS_LIMIT
            } else {
                hasMore = false
            }
            page++
        }
        return allEntries
    }

    private fun parseItemsArray(serverId: String, items: JSONArray?, parentRel: String): List<NetworkEntry> {
        if (items == null) return emptyList()
        val entries = ArrayList<NetworkEntry>(items.length())
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val entry = parseJellyfinItem(serverId, obj, parentRel)
            if (entry != null) entries.add(entry)
        }
        return entries
    }

    internal fun parseJellyfinItem(serverId: String, obj: JSONObject, parentRel: String): NetworkEntry? {
        val id = obj.optString("Id", "").trim()
        val rawName = obj.optString("Name", "").trim()
        if (id.isEmpty() || rawName.isEmpty()) return null
        val type = obj.optString("Type", "")
        val isFolder = obj.optBoolean("IsFolder", false) || type in FOLDER_ITEM_TYPES
        val path = NetworkModels.joinRelativePath(parentRel, NetworkModels.percentEncodeSegment(id))
        if (isFolder) {
            return NetworkEntry(name = rawName, path = path, isDirectory = true)
        }
        val mediaType = obj.optString("MediaType", "")
        val isAudio = mediaType.equals("Audio", ignoreCase = true) || type.equals("Audio", ignoreCase = true)
        if (isAudio) synchronized(sessionLock) { audioItemKeys.add("$serverId|$id") }
        val ext = inferItemExtension(obj, isAudio)
        val formattedTitle = formatItemTitle(obj, rawName, type)
        val displayName = if (formattedTitle.endsWith(".$ext", ignoreCase = true)) {
            formattedTitle
        } else {
            "$formattedTitle.$ext"
        }
        val sizeBytes = obj.optJSONArray("MediaSources")?.optJSONObject(0)?.optLong("Size", -1L) ?: -1L
        val durationMs = (obj.optLong("RunTimeTicks", 0L) / TICKS_PER_MS).coerceAtLeast(0L)
        val userData = obj.optJSONObject("UserData")
        val played = userData?.optBoolean("Played", false) == true
        val resumeMs = ((userData?.optLong("PlaybackPositionTicks", 0L) ?: 0L) / TICKS_PER_MS).coerceAtLeast(0L)
        return NetworkEntry(
            name = displayName,
            path = path,
            isDirectory = false,
            sizeBytes = sizeBytes,
            played = played,
            resumePositionMs = resumeMs,
            durationMs = durationMs,
        )
    }

    private fun formatItemTitle(obj: JSONObject, rawName: String, type: String): String {
        if (!type.equals("Episode", ignoreCase = true)) return rawName
        val season = obj.optInt("ParentIndexNumber", -1)
        val ep = obj.optInt("IndexNumber", -1)
        val series = obj.optString("SeriesName", "").trim()
        val code = when {
            season >= 0 && ep >= 0 -> String.format(Locale.US, "S%02dE%02d", season, ep)
            ep >= 0 -> String.format(Locale.US, "E%02d", ep)
            else -> ""
        }
        return when {
            code.isNotEmpty() && series.isNotEmpty() -> "$series $code - $rawName"
            code.isNotEmpty() -> "$code - $rawName"
            else -> rawName
        }
    }

    private fun inferItemExtension(obj: JSONObject, isAudio: Boolean): String {
        val rawPath = obj.optString("Path", "")
        val fromPath = rawPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (fromPath in Utils.MEDIA_EXTENSIONS) return fromPath
        val rawContainer = obj.optJSONArray("MediaSources")?.optJSONObject(0)?.optString("Container", "")
            ?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (rawContainer.isNotEmpty()) {
            for (token in rawContainer.split(',')) {
                val cleaned = token.trim()
                val mapped = CONTAINER_TO_EXT[cleaned] ?: cleaned
                if (mapped in Utils.MEDIA_EXTENSIONS) return mapped
            }
        }
        return if (isAudio) "mp3" else "mkv"
    }

    internal fun extractItemId(relativePath: String): String {
        val clean = NetworkModels.normalizeRelativePath(relativePath)
        val last = clean.substringAfterLast('/')
        return NetworkModels.percentDecodeSegment(last)
    }

    internal fun postNoContentWithRetry(
        server: NetworkServer,
        body: String?,
        buildUrl: (userId: String) -> String,
    ) {
        val session = ensureSession(server)
        val first = httpRequestOrUnauthorized(buildUrl(session.userId), "POST", body, authHeaders(session.accessToken))
        if (first != null) return
        invalidateServer(server.id)
        val refreshed = ensureSession(server)
        httpRequest(buildUrl(refreshed.userId), "POST", body, authHeaders(refreshed.accessToken))
    }

    private fun ensureSession(server: NetworkServer): JellyfinSession {
        val key = "${server.host}|${server.effectivePort()}|${server.useHttps}|${server.basePath}|" +
            "${server.username}|${server.password.hashCode()}"
        synchronized(sessionLock) {
            val cached = sessions[server.id]
            if (cached != null && cached.connectionKey == key) return cached
        }
        val fresh = authenticate(server, key)
        synchronized(sessionLock) { sessions[server.id] = fresh }
        return fresh
    }

    private fun authenticate(server: NetworkServer, connectionKey: String): JellyfinSession {
        val base = server.buildHttpBaseUrl().trimEnd('/')
        val user = server.username.trim()
        val pass = server.password
        if (user.isEmpty() && pass.isNotBlank()) {
            return authenticateApiKey(base, connectionKey, pass)
        }
        if (user.isEmpty()) throw IOException("Jellyfin requires a username and password (or API key)")
        val payload = JSONObject().apply {
            put("Username", user)
            put("Pw", pass)
        }.toString()
        val resp = postJson("$base/Users/AuthenticateByName", payload, authHeaders(token = null))
        val token = resp.optString("AccessToken", "").trim()
        val userId = resp.optJSONObject("User")?.optString("Id", "")?.trim().orEmpty()
        if (token.isEmpty() || userId.isEmpty()) {
            throw IOException("Jellyfin login failed")
        }
        return JellyfinSession(connectionKey, userId, token)
    }

    private fun authenticateApiKey(base: String, connectionKey: String, rawApiKey: String): JellyfinSession {
        val apiKey = sanitizeHeaderToken(rawApiKey)
        if (apiKey.isEmpty()) throw IOException("Jellyfin API key is invalid")
        val usersArr = getJsonArray("$base/Users", authHeaders(apiKey))
        val firstUserId = usersArr.optJSONObject(0)?.optString("Id", "")?.trim().orEmpty()
        if (firstUserId.isEmpty()) throw IOException("Jellyfin API key did not return any users")
        return JellyfinSession(connectionKey, firstUserId, apiKey)
    }

    private fun getJsonWithRetry(
        server: NetworkServer,
        session: JellyfinSession,
        buildUrl: (JellyfinSession) -> String,
    ): JsonWithSession {
        val first = httpRequestOrUnauthorized(buildUrl(session), "GET", null, authHeaders(session.accessToken))
        if (first != null) return JsonWithSession(JSONObject(first), session)
        invalidateServer(server.id)
        val refreshed = ensureSession(server)
        return JsonWithSession(getJson(buildUrl(refreshed), authHeaders(refreshed.accessToken)), refreshed)
    }

    private fun sanitizeHeaderToken(token: String): String =
        token.replace(Regex("[\r\n\"]"), "").trim()

    private fun authHeaders(token: String?): Map<String, String> {
        val cleanToken = token?.let(::sanitizeHeaderToken).orEmpty()
        val deviceId = "mpvnova-${Build.MODEL.replace(Regex("[^A-Za-z0-9]"), "")}"
        val auth = buildString {
            append("MediaBrowser Client=\"mpvNova\", Device=\"Android TV\", ")
            append("DeviceId=\"$deviceId\", Version=\"${BuildConfig.VERSION_NAME}\"")
            if (cleanToken.isNotEmpty()) append(", Token=\"$cleanToken\"")
        }
        val map = LinkedHashMap<String, String>()
        map["Authorization"] = auth
        map["X-Emby-Authorization"] = auth
        if (cleanToken.isNotEmpty()) map["X-Emby-Token"] = cleanToken
        return map
    }

    private fun getJson(urlString: String, headers: Map<String, String>): JSONObject =
        JSONObject(httpRequest(urlString, "GET", null, headers))

    private fun getJsonArray(urlString: String, headers: Map<String, String>): JSONArray =
        JSONArray(httpRequest(urlString, "GET", null, headers))

    private fun postJson(urlString: String, body: String, headers: Map<String, String>): JSONObject =
        JSONObject(httpRequest(urlString, "POST", body, headers))

    private fun httpRequest(
        urlString: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String = httpRequestOrUnauthorized(urlString, method, body, headers)
        ?: throw IOException("Jellyfin authentication failed (HTTP 401)")

    private fun httpRequestOrUnauthorized(
        urlString: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String? {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = JELLYFIN_CONNECT_TIMEOUT_MS
            readTimeout = JELLYFIN_READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            } else if (method == "POST") {
                doOutput = true
                setFixedLengthStreamingMode(0)
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            } else if (method == "POST") {
                conn.outputStream.close()
            }
            val code = conn.responseCode
            return when {
                code == JELLYFIN_HTTP_UNAUTHORIZED -> null
                code !in JELLYFIN_HTTP_OK_MIN..JELLYFIN_HTTP_OK_MAX -> throw IOException("Jellyfin HTTP error $code")
                code == JELLYFIN_HTTP_NO_CONTENT -> ""
                else -> conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            }
        } finally {
            conn.disconnect()
        }
    }

    private val FOLDER_ITEM_TYPES = setOf(
        "Folder", "CollectionFolder", "Series", "Season", "BoxSet", "MusicArtist", "MusicAlbum", "Playlist",
    )

    private val CONTAINER_TO_EXT = mapOf(
        "matroska" to "mkv",
        "mpegts" to "ts",
        "mpeg" to "mpg",
        "quicktime" to "mov",
        "asf" to "wmv",
        "alac" to "m4a",
        "mov" to "mov",
        "mp4" to "mp4",
        "m4v" to "m4v",
        "webm" to "webm",
        "avi" to "avi",
        "flv" to "flv",
        "ogg" to "ogg",
        "opus" to "opus",
        "flac" to "flac",
        "aac" to "aac",
        "mp3" to "mp3",
        "wav" to "wav",
    )
}
