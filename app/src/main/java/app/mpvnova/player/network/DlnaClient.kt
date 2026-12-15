package app.mpvnova.player.network

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

private const val DLNA_CONNECT_TIMEOUT_MS = 8_000
private const val DLNA_READ_TIMEOUT_MS = 12_000
private const val DLNA_PAGE_SIZE = 200
private const val DLNA_MAX_PAGES = 20
private const val DLNA_MAX_URL_CACHE = 2_048
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val CONTENT_DIR_SERVICE = "urn:schemas-upnp-org:service:ContentDirectory:1"
private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L

internal data class DlnaDeviceDescription(
    val friendlyName: String,
    val controlUrl: String,
)

internal object DlnaClient {
    private val cacheLock = Any()
    private val controlUrlCache = LinkedHashMap<String, String>()
    private val streamUrlCache = object : LinkedHashMap<String, String>(DLNA_MAX_URL_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > DLNA_MAX_URL_CACHE
    }

    fun invalidateServer(serverId: String) = synchronized(cacheLock) {
        controlUrlCache.remove(serverId)
        val prefix = "$serverId|"
        val iter = streamUrlCache.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().key.startsWith(prefix)) iter.remove()
        }
    }

    fun fetchDeviceDescription(locationUrl: String): DlnaDeviceDescription? = runCatching {
        val xml = httpGetText(locationUrl)
        parseDeviceDescription(locationUrl, xml)
    }.getOrNull()

    fun listDirectory(server: NetworkServer, relativePath: String): List<NetworkEntry> {
        val controlUrl = resolveControlUrl(server)
        val cleanRel = NetworkModels.normalizeRelativePath(relativePath)
        val objectId = extractLastObjectId(cleanRel)
        val allEntries = ArrayList<NetworkEntry>()
        var startIndex = 0
        var hasMore = true
        var page = 0
        while (hasMore && page < DLNA_MAX_PAGES) {
            val soapResponse = sendBrowseSoap(controlUrl, objectId, "BrowseDirectChildren", startIndex, DLNA_PAGE_SIZE)
            val parsed = parseBrowseResponse(soapResponse)
            val pageEntries = parseDidlLite(server.id, cleanRel, parsed.didlXml)
            allEntries.addAll(pageEntries)
            val returned = parsed.numberReturned
            startIndex += returned
            hasMore = returned > 0 && if (parsed.totalMatches > 0) {
                startIndex < parsed.totalMatches
            } else {
                returned >= DLNA_PAGE_SIZE
            }
            page++
        }
        return allEntries
    }

    fun testConnection(server: NetworkServer): NetworkTestResult {
        val startMs = System.currentTimeMillis()
        val entries = listDirectory(server, "")
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        return NetworkTestResult(true, "Connected (${entries.size} items, ${elapsed}ms)")
    }

    fun resolveStreamUrl(server: NetworkServer, relativePath: String): String {
        val cleanRel = NetworkModels.normalizeRelativePath(relativePath)
        val cacheKey = "${server.id}|$cleanRel"
        synchronized(cacheLock) {
            streamUrlCache[cacheKey]?.let { return it }
        }
        val controlUrl = resolveControlUrl(server)
        val objectId = extractLastObjectId(cleanRel)
        val soapResponse = sendBrowseSoap(controlUrl, objectId, "BrowseMetadata", 0, 1)
        val parsed = parseBrowseResponse(soapResponse)
        val items = parseDidlLite(server.id, NetworkModels.parentRelativePath(cleanRel), parsed.didlXml)
        return items.firstOrNull()?.directStreamUrl
            ?: synchronized(cacheLock) { streamUrlCache[cacheKey] }
            ?: throw IOException("Could not resolve DLNA stream URL")
    }

    private fun resolveControlUrl(server: NetworkServer): String {
        synchronized(cacheLock) {
            controlUrlCache[server.id]?.let { return it }
        }
        val baseUrl = server.buildHttpBaseUrl().trimEnd('/')
        val descXml = httpGetText(baseUrl)
        val desc = parseDeviceDescription(baseUrl, descXml)
            ?: throw IOException("UPnP ContentDirectory service not found at $baseUrl")
        synchronized(cacheLock) {
            controlUrlCache[server.id] = desc.controlUrl
        }
        return desc.controlUrl
    }

    private fun extractLastObjectId(cleanRel: String): String {
        if (cleanRel.isEmpty()) return "0"
        val seg = cleanRel.substringAfterLast('/')
        return NetworkModels.percentDecodeSegment(seg).ifEmpty { "0" }
    }

    private fun sendBrowseSoap(
        controlUrl: String,
        objectId: String,
        browseFlag: String,
        startIndex: Int,
        count: Int,
    ): String {
        val escapedId = escapeXml(objectId)
        val body = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:Browse xmlns:u="$CONTENT_DIR_SERVICE">
      <ObjectID>$escapedId</ObjectID>
      <BrowseFlag>$browseFlag</BrowseFlag>
      <Filter>*</Filter>
      <StartingIndex>$startIndex</StartingIndex>
      <RequestedCount>$count</RequestedCount>
      <SortCriteria></SortCriteria>
    </u:Browse>
  </s:Body>
</s:Envelope>"""
        val conn = (URL(controlUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = DLNA_CONNECT_TIMEOUT_MS
            readTimeout = DLNA_READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", "\"$CONTENT_DIR_SERVICE#Browse\"")
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in HTTP_OK_MIN..HTTP_OK_MAX) {
                throw IOException("DLNA Browse failed (HTTP $code)")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetText(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = DLNA_CONNECT_TIMEOUT_MS
            readTimeout = DLNA_READ_TIMEOUT_MS
        }
        try {
            val code = conn.responseCode
            if (code !in HTTP_OK_MIN..HTTP_OK_MAX) {
                throw IOException("DLNA HTTP error $code")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseDeviceDescription(locationUrl: String, xml: String): DlnaDeviceDescription? {
        val state = DeviceDescParseState(locationUrl)
        val parser = createXmlParser(xml)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            state.consume(parser, event)
            event = parser.next()
        }
        return state.toDescription()
    }

    private class DeviceDescParseState(private val locationUrl: String) {
        private val textBuf = StringBuilder()
        private var friendlyName = ""
        private var inService = false
        private var serviceType = ""
        private var controlUrl = ""
        private var foundControlUrl = ""
        private var currentTag = ""

        fun consume(parser: XmlPullParser, event: Int) {
            when (event) {
                XmlPullParser.START_TAG -> onStart(parser.name.orEmpty().lowercase(Locale.US))
                XmlPullParser.TEXT -> textBuf.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> onEnd(parser.name.orEmpty().lowercase(Locale.US))
            }
        }

        private fun onStart(tag: String) {
            textBuf.setLength(0)
            currentTag = tag
            if (tag == "service") {
                inService = true
                serviceType = ""
                controlUrl = ""
            }
        }

        private fun onEnd(name: String) {
            val text = textBuf.toString().trim()
            if (text.isNotEmpty() && name == currentTag) {
                if (name == "friendlyname" && friendlyName.isEmpty()) friendlyName = text
                if (inService && name == "servicetype") serviceType = text
                if (inService && name == "controlurl") controlUrl = text
            }
            if (name == "service") {
                if (serviceType.contains("ContentDirectory", ignoreCase = true) && controlUrl.isNotEmpty()) {
                    foundControlUrl = resolveRelativeUrl(locationUrl, controlUrl)
                }
                inService = false
            }
            textBuf.setLength(0)
            currentTag = ""
        }

        fun toDescription(): DlnaDeviceDescription? = if (foundControlUrl.isEmpty()) {
            null
        } else {
            DlnaDeviceDescription(friendlyName = friendlyName.ifEmpty { "DLNA Server" }, controlUrl = foundControlUrl)
        }
    }

    private data class BrowseResult(
        val didlXml: String,
        val numberReturned: Int,
        val totalMatches: Int,
    )

    private fun parseBrowseResponse(soapXml: String): BrowseResult {
        val parser = createXmlParser(soapXml)
        val textBuf = StringBuilder()
        var didl = ""
        var returned = 0
        var total = 0
        var tag = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    textBuf.setLength(0)
                    tag = parser.name.orEmpty().lowercase(Locale.US)
                }
                XmlPullParser.TEXT -> textBuf.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> {
                    val endTag = parser.name.orEmpty().lowercase(Locale.US)
                    if (endTag == tag) {
                        when (endTag) {
                            "result" -> didl = textBuf.toString()
                            "numberreturned" -> returned = textBuf.toString().trim().toIntOrNull() ?: returned
                            "totalmatches" -> total = textBuf.toString().trim().toIntOrNull() ?: total
                        }
                    }
                    textBuf.setLength(0)
                    tag = ""
                }
            }
            event = parser.next()
        }
        return BrowseResult(didl, returned, total)
    }

    internal fun parseDidlLite(serverId: String, parentRel: String, didlXml: String): List<NetworkEntry> {
        if (didlXml.isBlank()) return emptyList()
        val state = DidlParseState(serverId, parentRel)
        val parser = createXmlParser(didlXml)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            state.consume(parser, event)
            event = parser.next()
        }
        return state.entries
    }

    private class DidlParseState(
        private val serverId: String,
        private val parentRel: String,
    ) {
        val entries = ArrayList<NetworkEntry>()
        private val textBuf = StringBuilder()
        private var inContainer = false
        private var inItem = false
        private var objId = ""
        private var title = ""
        private var bestResUrl = ""
        private var bestResScore = -1
        private var bestResSize = -1L
        private var bestResDurationMs = 0L
        private var bestResProtocol = ""
        private var curResProtocol = ""
        private var curResSize = -1L
        private var curResDurationMs = 0L
        private var currentTag = ""

        fun consume(parser: XmlPullParser, event: Int) {
            when (event) {
                XmlPullParser.START_TAG -> onStart(parser)
                XmlPullParser.TEXT -> textBuf.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> onEnd(parser.name.orEmpty().lowercase(Locale.US))
            }
        }

        private fun onStart(parser: XmlPullParser) {
            textBuf.setLength(0)
            val name = parser.name.orEmpty().lowercase(Locale.US)
            currentTag = name
            when (name) {
                "container" -> startContainer(parser.getAttributeValue(null, "id").orEmpty())
                "item" -> startItem(parser.getAttributeValue(null, "id").orEmpty())
                "res" -> if (inItem) {
                    curResProtocol = parser.getAttributeValue(null, "protocolInfo").orEmpty()
                    curResSize = parser.getAttributeValue(null, "size")?.toLongOrNull() ?: -1L
                    curResDurationMs = parseDlnaDurationMs(parser.getAttributeValue(null, "duration"))
                }
            }
        }

        private fun startContainer(id: String) {
            inContainer = true
            objId = id
            title = ""
        }

        private fun startItem(id: String) {
            inItem = true
            objId = id
            title = ""
            bestResUrl = ""
            bestResScore = -1
            bestResSize = -1L
            bestResDurationMs = 0L
            bestResProtocol = ""
        }

        private fun onEnd(name: String) {
            val text = textBuf.toString().trim()
            if (text.isNotEmpty() && name == currentTag) {
                if ((inContainer || inItem) && name == "title") {
                    title = text
                } else if (inItem && name == "res") {
                    val score = scoreDlnaResource(curResProtocol)
                    if (score > bestResScore) {
                        bestResScore = score
                        bestResUrl = text
                        bestResSize = curResSize
                        bestResDurationMs = curResDurationMs
                        bestResProtocol = curResProtocol
                    }
                }
            }
            if (name == "container" && inContainer) {
                finishContainer()
            } else if (name == "item" && inItem) {
                finishItem()
            }
            textBuf.setLength(0)
            currentTag = ""
        }

        private fun finishContainer() {
            if (objId.isNotEmpty() && title.isNotEmpty()) {
                val encodedId = NetworkModels.percentEncodeSegment(objId)
                val path = NetworkModels.joinRelativePath(parentRel, encodedId)
                entries.add(NetworkEntry(name = title, path = path, isDirectory = true))
            }
            inContainer = false
        }

        private fun finishItem() {
            if (objId.isNotEmpty() && bestResUrl.isNotEmpty()) {
                val displayName = ensureMediaExtension(title.ifEmpty { objId }, bestResProtocol, bestResUrl)
                val encodedId = NetworkModels.percentEncodeSegment(objId)
                val path = NetworkModels.joinRelativePath(parentRel, encodedId)
                synchronized(cacheLock) { streamUrlCache["$serverId|$path"] = bestResUrl }
                entries.add(
                    NetworkEntry(
                        name = displayName,
                        path = path,
                        isDirectory = false,
                        sizeBytes = bestResSize,
                        directStreamUrl = bestResUrl,
                        durationMs = bestResDurationMs,
                    ),
                )
            }
            inItem = false
        }
    }

    private fun scoreDlnaResource(protocolInfo: String): Int {
        val lower = protocolInfo.lowercase(Locale.US)
        return when {
            "video/" in lower -> SCORE_VIDEO
            "audio/" in lower -> SCORE_AUDIO
            "image/" in lower -> SCORE_IMAGE
            else -> SCORE_OTHER
        }
    }

    private fun ensureMediaExtension(title: String, protocolInfo: String, url: String): String {
        val currentExt = title.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (currentExt in KNOWN_PLAYABLE_EXTS) return title
        val urlExt = url.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (urlExt in KNOWN_PLAYABLE_EXTS) return "$title.$urlExt"
        val mime = protocolInfo.split(':').getOrNull(2).orEmpty().lowercase(Locale.US)
        val inferred = MIME_TO_EXT[mime] ?: when {
            mime.startsWith("video/") -> "mkv"
            mime.startsWith("audio/") -> "mp3"
            else -> null
        } ?: return title
        return "$title.$inferred"
    }

    private fun parseDlnaDurationMs(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        val parts = text.split(':')
        if (parts.size != DURATION_PARTS) return 0L
        val hours = parts[0].toLongOrNull() ?: return 0L
        val mins = parts[1].toLongOrNull() ?: return 0L
        val secs = parts[2].substringBefore('.').toLongOrNull() ?: return 0L
        return (hours * SECONDS_PER_HOUR + mins * SECONDS_PER_MINUTE + secs) * MILLIS_PER_SECOND
    }

    private fun resolveRelativeUrl(baseUrl: String, relative: String): String =
        runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun createXmlParser(xml: String): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(StringReader(xml))
    }

    private const val SCORE_VIDEO = 3
    private const val SCORE_AUDIO = 2
    private const val SCORE_OTHER = 1
    private const val SCORE_IMAGE = 0
    private const val DURATION_PARTS = 3
    private val KNOWN_PLAYABLE_EXTS = setOf(
        "mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "flv", "wmv", "mpg", "mpeg",
        "mp3", "flac", "aac", "ogg", "opus", "wav", "m4a",
    )
    private val MIME_TO_EXT = mapOf(
        "video/x-matroska" to "mkv",
        "video/mkv" to "mkv",
        "video/mp4" to "mp4",
        "video/x-m4v" to "m4v",
        "video/webm" to "webm",
        "video/mp2t" to "ts",
        "video/vnd.dlna.mpeg-tts" to "ts",
        "video/mpeg" to "mpg",
        "video/x-msvideo" to "avi",
        "video/x-ms-wmv" to "wmv",
        "video/x-flv" to "flv",
        "video/quicktime" to "mov",
        "audio/mpeg" to "mp3",
        "audio/flac" to "flac",
        "audio/x-flac" to "flac",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
    )
}
