@file:Suppress("TooManyFunctions")

package app.mpvnova.player

import android.content.Context
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private const val PROVIDER_CONNECT_TIMEOUT_MS = 10_000
private const val PROVIDER_READ_TIMEOUT_MS = 15_000
private const val PROVIDER_MAX_JSON_BYTES = 2 * 1024 * 1024
private const val PROVIDER_MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024
private const val PROVIDER_MAX_REDIRECTS = 3
private const val PROVIDER_MAX_URL_LENGTH = 8192
private const val PROVIDER_MAX_RESULTS = 200
private const val PROVIDER_MAX_ZIP_ENTRIES = 256
private const val HTTPS_DEFAULT_PORT = 443
private const val BUFFER_BYTES = 8192
private const val ZIP_MAGIC_LEN = 4
private const val ZIP_MAGIC_0: Byte = 0x50
private const val ZIP_MAGIC_1: Byte = 0x4B
private const val ZIP_MAGIC_2: Byte = 0x03
private const val ZIP_MAGIC_3: Byte = 0x04
private const val ZIP_SCORE_PREFERRED_EXT = 10
private const val ZIP_SCORE_OTHER_EXT = 5
private const val ZIP_SCORE_EXACT_EPISODE = 100
private const val ZIP_SCORE_PARTIAL_EPISODE = 40

private val WYZIE_HOSTS = setOf("sub.wyzie.io", "sub.wyzie.ru")
private val SUBDL_API_HOSTS = setOf("api.subdl.com")
private val SUBDL_DOWNLOAD_HOSTS = setOf("dl.subdl.com", "api.subdl.com")
private val SUBDL_AUTH_ERROR_PHRASES = listOf("api_key", "unauthorized", "invalid key", "invalid token")
private val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt", "sub", "mpl")

@Suppress("MagicNumber")
private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

internal val COMMON_SUBTITLE_LANGUAGES: List<OpenSubtitlesLanguage> = listOf(
    OpenSubtitlesLanguage("ar", "Arabic"),
    OpenSubtitlesLanguage("bg", "Bulgarian"),
    OpenSubtitlesLanguage("zh-cn", "Chinese (Simplified)"),
    OpenSubtitlesLanguage("zh-tw", "Chinese (Traditional)"),
    OpenSubtitlesLanguage("hr", "Croatian"),
    OpenSubtitlesLanguage("cs", "Czech"),
    OpenSubtitlesLanguage("da", "Danish"),
    OpenSubtitlesLanguage("nl", "Dutch"),
    OpenSubtitlesLanguage("en", "English"),
    OpenSubtitlesLanguage("et", "Estonian"),
    OpenSubtitlesLanguage("fi", "Finnish"),
    OpenSubtitlesLanguage("fr", "French"),
    OpenSubtitlesLanguage("de", "German"),
    OpenSubtitlesLanguage("el", "Greek"),
    OpenSubtitlesLanguage("he", "Hebrew"),
    OpenSubtitlesLanguage("hi", "Hindi"),
    OpenSubtitlesLanguage("hu", "Hungarian"),
    OpenSubtitlesLanguage("id", "Indonesian"),
    OpenSubtitlesLanguage("it", "Italian"),
    OpenSubtitlesLanguage("ja", "Japanese"),
    OpenSubtitlesLanguage("ko", "Korean"),
    OpenSubtitlesLanguage("lv", "Latvian"),
    OpenSubtitlesLanguage("lt", "Lithuanian"),
    OpenSubtitlesLanguage("ms", "Malay"),
    OpenSubtitlesLanguage("no", "Norwegian"),
    OpenSubtitlesLanguage("fa", "Persian"),
    OpenSubtitlesLanguage("pl", "Polish"),
    OpenSubtitlesLanguage("pt", "Portuguese"),
    OpenSubtitlesLanguage("pt-br", "Portuguese (Brazil)"),
    OpenSubtitlesLanguage("ro", "Romanian"),
    OpenSubtitlesLanguage("ru", "Russian"),
    OpenSubtitlesLanguage("sr", "Serbian"),
    OpenSubtitlesLanguage("sk", "Slovak"),
    OpenSubtitlesLanguage("sl", "Slovenian"),
    OpenSubtitlesLanguage("es", "Spanish"),
    OpenSubtitlesLanguage("sv", "Swedish"),
    OpenSubtitlesLanguage("ta", "Tamil"),
    OpenSubtitlesLanguage("te", "Telugu"),
    OpenSubtitlesLanguage("th", "Thai"),
    OpenSubtitlesLanguage("tr", "Turkish"),
    OpenSubtitlesLanguage("uk", "Ukrainian"),
    OpenSubtitlesLanguage("vi", "Vietnamese"),
)

internal class WyzieSubtitlesClient(
    private val userAgent: String = "mpvNova v${BuildConfig.VERSION_NAME}",
) {
    private val active = AtomicReference<OpenSubtitlesCall?>()

    fun cancel() {
        active.get()?.cancel()
    }

    fun verifyApiKey(apiKey: String) = executeProviderCall(active) { operation ->
        if (!SubtitleProviderSettings.validApiKey(apiKey)) fail(OpenSubtitlesFailureReason.INVALID_REQUEST)
        val encoded = URLEncoder.encode(apiKey, "UTF-8")
        val url = "https://sub.wyzie.io/search?id=tt0133093&language=en&key=$encoded"
        val text = fetchProviderText(
            operation = operation,
            url = url,
            allowedHosts = WYZIE_HOSTS,
            userAgent = userAgent,
            allowNotFound = true,
        ) ?: return@executeProviderCall
        parseJsonArrayOrNull(text) ?: fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
        Unit
    }

    fun search(
        apiKey: String,
        query: OpenSubtitlesQuery,
        imdbId: String?,
    ): List<OpenSubtitlesResult> = executeProviderCall(active) { operation ->
        if (!SubtitleProviderSettings.validApiKey(apiKey)) fail(OpenSubtitlesFailureReason.AUTHENTICATION)
        val resolvedId = imdbId?.takeIf { it.isNotBlank() } ?: return@executeProviderCall emptyList()
        val lang = wyzieLanguageCode(query.language)
        val url = buildString {
            append("https://sub.wyzie.io/search?id=")
            append(URLEncoder.encode(resolvedId, "UTF-8"))
            if (lang.isNotEmpty()) {
                append("&language=")
                append(URLEncoder.encode(lang, "UTF-8"))
            }
            if (query.season != null && query.episode != null) {
                append("&season=").append(query.season)
                append("&episode=").append(query.episode)
            }
            append("&key=").append(URLEncoder.encode(apiKey, "UTF-8"))
        }
        val text = fetchProviderText(
            operation = operation,
            url = url,
            allowedHosts = WYZIE_HOSTS,
            userAgent = userAgent,
            allowNotFound = true,
        ) ?: return@executeProviderCall emptyList()
        val array = parseJsonArrayOrNull(text) ?: return@executeProviderCall emptyList()
        parseWyzieResults(operation, array, query.language)
    }

    fun download(
        apiKey: String,
        result: OpenSubtitlesResult,
        cacheDir: File,
    ): OpenSubtitlesDownload = executeProviderCall(active) { operation ->
        if (result.downloadUrl.isBlank()) fail(OpenSubtitlesFailureReason.INVALID_REQUEST)
        OpenSubtitlesCache.reserve(cacheDir).use { slot ->
            val partial = OpenSubtitlesCache.createPartial(slot)
            try {
                downloadToFile(
                    operation = operation,
                    url = result.downloadUrl,
                    allowedHosts = WYZIE_HOSTS,
                    userAgent = userAgent,
                    destination = partial,
                    headers = mapOf("X-Wyzie-Key" to apiKey),
                )
                val published = validateAndPublishSubtitle(
                    operation = operation,
                    slot = slot,
                    partial = partial,
                    fileName = result.fileName,
                )
                OpenSubtitlesDownload(published)
            } finally {
                partial.delete()
            }
        }
    }

    private fun parseWyzieResults(
        operation: OpenSubtitlesCall,
        array: JSONArray,
        fallbackLanguage: String,
    ): List<OpenSubtitlesResult> {
        val out = ArrayList<OpenSubtitlesResult>(minOf(array.length(), PROVIDER_MAX_RESULTS))
        for (i in 0 until array.length()) {
            operation.checkActive()
            if (out.size >= PROVIDER_MAX_RESULTS) break
            parseWyzieItem(array.optJSONObject(i), fallbackLanguage)?.let(out::add)
        }
        return out
    }

    private fun parseWyzieItem(obj: JSONObject?, fallbackLanguage: String): OpenSubtitlesResult? {
        if (obj == null) return null
        val url = obj.nonNullText("url")
        if (url.isEmpty() || !isAllowedHttpsUrl(url, WYZIE_HOSTS)) return null
        val release = obj.nonNullText("release")
        val fileName = obj.nonNullText("fileName")
            .ifEmpty { release }
            .ifEmpty { obj.nonNullText("media") }
            .ifEmpty { "subtitle.srt" }
        val language = obj.nonNullText("language").ifEmpty { fallbackLanguage }
        val hi = obj.optBoolean("isHearingImpaired", false)
        val stableKey = "${url.substringBefore('?')}|$fileName|$language"
        return OpenSubtitlesResult(
            fileId = syntheticSubtitleId(SubtitleProvider.WYZIE, stableKey),
            fileName = fileName,
            language = language,
            release = release.ifEmpty { obj.nonNullText("display") },
            hearingImpaired = hi,
            downloadCount = 0,
            hashMatched = false,
            provider = SubtitleProvider.WYZIE,
            downloadUrl = url,
        )
    }
}

internal class SubDlSubtitlesClient(
    private val userAgent: String = "mpvNova v${BuildConfig.VERSION_NAME}",
) {
    private val active = AtomicReference<OpenSubtitlesCall?>()

    fun cancel() {
        active.get()?.cancel()
    }

    fun verifyApiKey(apiKey: String) = executeProviderCall(active) { operation ->
        if (!SubtitleProviderSettings.validApiKey(apiKey)) fail(OpenSubtitlesFailureReason.INVALID_REQUEST)
        val encoded = URLEncoder.encode(apiKey, "UTF-8")
        val url = "https://api.subdl.com/api/v1/subtitles?api_key=$encoded" +
            "&film_name=matrix&type=movie&languages=EN&subs_per_page=1"
        val text = fetchProviderText(
            operation = operation,
            url = url,
            allowedHosts = SUBDL_API_HOSTS,
            userAgent = userAgent,
            allowNotFound = false,
        ) ?: fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
        val json = parseJsonObjectOrFail(text)
        verifySubDlStatus(json)
    }

    fun search(
        apiKey: String,
        query: OpenSubtitlesQuery,
        imdbId: String?,
    ): List<OpenSubtitlesResult> = executeProviderCall(active) { operation ->
        if (!SubtitleProviderSettings.validApiKey(apiKey)) fail(OpenSubtitlesFailureReason.AUTHENTICATION)
        val embeddedId = extractEmbeddedImdbId(query.title)
        val preferredId = embeddedId ?: imdbId
        if (preferredId != null) {
            val byId = querySubDl(operation, apiKey, query, imdbId = preferredId)
            if (byId.isNotEmpty() || embeddedId != null) return@executeProviderCall byId
        }
        if (query.title.isBlank()) return@executeProviderCall emptyList()
        querySubDl(operation, apiKey, query, imdbId = null)
    }

    fun download(
        apiKey: String,
        result: OpenSubtitlesResult,
        cacheDir: File,
        query: OpenSubtitlesQuery?,
    ): OpenSubtitlesDownload = executeProviderCall(active) { operation ->
        if (result.downloadUrl.isBlank()) fail(OpenSubtitlesFailureReason.INVALID_REQUEST)
        OpenSubtitlesCache.reserve(cacheDir).use { slot ->
            val partial = OpenSubtitlesCache.createPartial(slot)
            try {
                val downloadUrl = appendSubDlKeyIfNeeded(result.downloadUrl, apiKey)
                downloadToFile(
                    operation = operation,
                    url = downloadUrl,
                    allowedHosts = SUBDL_DOWNLOAD_HOSTS,
                    userAgent = userAgent,
                    destination = partial,
                )
                val targetName = if (isZipFile(partial)) {
                    extractBestSubtitleInPlace(operation, partial, query)
                } else {
                    result.fileName
                }
                val published = validateAndPublishSubtitle(
                    operation = operation,
                    slot = slot,
                    partial = partial,
                    fileName = targetName,
                )
                OpenSubtitlesDownload(published)
            } finally {
                partial.delete()
            }
        }
    }

    private fun querySubDl(
        operation: OpenSubtitlesCall,
        apiKey: String,
        query: OpenSubtitlesQuery,
        imdbId: String?,
    ): List<OpenSubtitlesResult> {
        val isEpisode = query.season != null || query.episode != null
        val subdlLang = subdlLanguageCode(query.language)
        val url = buildString {
            append("https://api.subdl.com/api/v1/subtitles?api_key=")
            append(URLEncoder.encode(apiKey, "UTF-8"))
            if (imdbId != null) {
                append("&imdb_id=").append(URLEncoder.encode(imdbId, "UTF-8"))
            } else {
                append("&film_name=").append(URLEncoder.encode(query.title.trim(), "UTF-8"))
            }
            append("&type=").append(if (isEpisode) "tv" else "movie")
            query.season?.let { append("&season_number=").append(it) }
            query.episode?.let { append("&episode_number=").append(it) }
            if (subdlLang.isNotEmpty()) {
                append("&languages=").append(URLEncoder.encode(subdlLang, "UTF-8"))
            }
            append("&subs_per_page=30")
        }
        val text = fetchProviderText(
            operation = operation,
            url = url,
            allowedHosts = SUBDL_API_HOSTS,
            userAgent = userAgent,
            allowNotFound = true,
        ) ?: return emptyList()
        val json = parseJsonObjectOrFail(text)
        verifySubDlStatus(json)
        val array = json.optJSONArray("subtitles") ?: return emptyList()
        return parseSubDlResults(operation, array, query)
    }

    private fun verifySubDlStatus(json: JSONObject) {
        if (json.optBoolean("status", false)) return
        val err = json.nonNullText("error").lowercase(Locale.US)
        if (isSubDlAuthError(err)) {
            throw OpenSubtitlesException(OpenSubtitlesFailureReason.AUTHENTICATION, HttpURLConnection.HTTP_UNAUTHORIZED)
        }
        if ("limit" in err || "quota" in err) {
            fail(OpenSubtitlesFailureReason.QUOTA)
        }
        fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
    }

    private fun isSubDlAuthError(err: String): Boolean =
        ("api" in err && "key" in err) || SUBDL_AUTH_ERROR_PHRASES.any { it in err }

    private fun parseSubDlResults(
        operation: OpenSubtitlesCall,
        array: JSONArray,
        query: OpenSubtitlesQuery,
    ): List<OpenSubtitlesResult> {
        val out = ArrayList<OpenSubtitlesResult>(minOf(array.length(), PROVIDER_MAX_RESULTS))
        for (i in 0 until array.length()) {
            operation.checkActive()
            if (out.size >= PROVIDER_MAX_RESULTS) break
            parseSubDlItem(array.optJSONObject(i), query)?.let(out::add)
        }
        return out
    }

    private fun parseSubDlItem(obj: JSONObject?, query: OpenSubtitlesQuery): OpenSubtitlesResult? {
        if (obj == null) return null
        val rawUrl = obj.nonNullText("url")
        if (rawUrl.isEmpty()) return null
        val fullUrl = when {
            rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
            rawUrl.startsWith("/") -> "https://dl.subdl.com$rawUrl"
            else -> "https://dl.subdl.com/$rawUrl"
        }
        if (!isAllowedHttpsUrl(fullUrl, SUBDL_DOWNLOAD_HOSTS)) return null
        val releaseName = obj.nonNullText("release_name").ifEmpty { obj.nonNullText("name") }
        val name = obj.nonNullText("name").ifEmpty { releaseName }.ifEmpty { "subtitle.srt" }
        val lang = normalizeSubDlLanguage(obj.nonNullText("lang"), query.language)
        val hi = obj.optBoolean("hi", false)
        val downloads = obj.optInt("download_count", 0).coerceAtLeast(0)
        val epKey = "${query.season ?: 0}:${query.episode ?: 0}"
        val key = "${obj.optLong("subtitle_id", 0L)}|$fullUrl|$epKey"
        return OpenSubtitlesResult(
            fileId = syntheticSubtitleId(SubtitleProvider.SUBDL, key),
            fileName = name,
            language = lang,
            release = releaseName,
            hearingImpaired = hi,
            downloadCount = downloads,
            hashMatched = false,
            provider = SubtitleProvider.SUBDL,
            downloadUrl = fullUrl,
        )
    }
}

internal class MultiProviderSubtitleService(
    private val context: Context,
    private val openSubtitles: OpenSubtitlesClient = OpenSubtitlesClient(),
    private val wyzie: WyzieSubtitlesClient = WyzieSubtitlesClient(),
    private val subdl: SubDlSubtitlesClient = SubDlSubtitlesClient(),
    private val introDb: IntroDbClient = IntroDbClient(),
) {
    fun cancel() {
        openSubtitles.cancel()
        wyzie.cancel()
        subdl.cancel()
        introDb.cancel()
    }

    fun languages(): List<OpenSubtitlesLanguage> {
        val osAuth = OpenSubtitlesSettings.takeIf { it.isAvailable(context) }?.credentials(context)
        if (osAuth != null) {
            val remote = runCatching { openSubtitles.languages(osAuth) }.getOrNull()
            if (!remote.isNullOrEmpty()) return remote
        }
        return COMMON_SUBTITLE_LANGUAGES
    }

    fun search(
        providerFilter: String,
        query: OpenSubtitlesQuery,
        page: Int,
    ): OpenSubtitlesSearchPage {
        val targets = resolveTargetProviders(providerFilter)
        if (targets.isEmpty()) fail(OpenSubtitlesFailureReason.AUTHENTICATION)
        val activeTargets = if (page > 1) {
            targets.filter { it == SubtitleProvider.OPENSUBTITLES }
        } else {
            targets
        }
        if (activeTargets.isEmpty()) return OpenSubtitlesSearchPage(emptyList(), page, 1)
        if (activeTargets.size == 1 && activeTargets.first() == SubtitleProvider.OPENSUBTITLES) {
            val auth = OpenSubtitlesSettings.credentials(context) ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            return openSubtitles.search(auth, query, page)
        }
        val needsImdb = SubtitleProvider.WYZIE in activeTargets || SubtitleProvider.SUBDL in activeTargets
        val imdbId = if (needsImdb) resolveImdbIdForQuery(query) else null
        return executeMultiProviderSearch(activeTargets, query, page, imdbId)
    }

    fun download(
        result: OpenSubtitlesResult,
        cacheDir: File,
        query: OpenSubtitlesQuery?,
    ): OpenSubtitlesDownload = when (result.provider) {
        SubtitleProvider.OPENSUBTITLES -> {
            val auth = OpenSubtitlesSettings.credentials(context) ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            openSubtitles.download(auth, result, cacheDir)
        }
        SubtitleProvider.WYZIE -> {
            val key = SubtitleProviderSettings.apiKey(context, SubtitleProvider.WYZIE)
                ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            wyzie.download(key, result, cacheDir)
        }
        SubtitleProvider.SUBDL -> {
            val key = SubtitleProviderSettings.apiKey(context, SubtitleProvider.SUBDL)
                ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            subdl.download(key, result, cacheDir, query)
        }
    }

    private fun resolveTargetProviders(providerFilter: String): List<SubtitleProvider> {
        val enabled = SubtitleProviderSettings.enabledProviders(context)
        val specific = SubtitleProvider.fromIdOrNull(providerFilter)
        return if (specific != null && specific in enabled) listOf(specific) else enabled
    }

    private fun resolveImdbIdForQuery(query: OpenSubtitlesQuery): String? {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val tmdbEnabled = prefs.getBoolean(TmdbSettings.ENABLED, TmdbSettings.DEFAULT_ENABLED)
        val tmdbToken = if (tmdbEnabled) TmdbSettings.token(context).trim() else ""
        return introDb.resolveImdbIdForSubtitleSearch(
            title = query.title,
            season = query.season,
            episode = query.episode,
            tmdbEnabled = tmdbEnabled,
            tmdbToken = tmdbToken,
        )
    }

    private fun executeMultiProviderSearch(
        targets: List<SubtitleProvider>,
        query: OpenSubtitlesQuery,
        page: Int,
        imdbId: String?,
    ): OpenSubtitlesSearchPage {
        val results = mutableListOf<OpenSubtitlesResult>()
        var totalPages = 1
        var firstError: Throwable? = null
        var succeeded = 0
        for (provider in targets) {
            if (Thread.currentThread().isInterrupted) fail(OpenSubtitlesFailureReason.CANCELLED)
            val outcome = runCatching { searchSingleProvider(provider, query, page, imdbId) }
            outcome.onSuccess { subPage ->
                succeeded++
                results.addAll(subPage.results)
                if (provider == SubtitleProvider.OPENSUBTITLES) {
                    totalPages = maxOf(totalPages, subPage.totalPages)
                }
            }.onFailure { err ->
                if (err is OpenSubtitlesException && err.reason == OpenSubtitlesFailureReason.CANCELLED) {
                    throw err
                }
                if (firstError == null) firstError = err
            }
        }
        if (succeeded == 0 && firstError != null) throw checkNotNull(firstError)
        return OpenSubtitlesSearchPage(results, page, totalPages)
    }

    private fun searchSingleProvider(
        provider: SubtitleProvider,
        query: OpenSubtitlesQuery,
        page: Int,
        imdbId: String?,
    ): OpenSubtitlesSearchPage = when (provider) {
        SubtitleProvider.OPENSUBTITLES -> {
            val auth = OpenSubtitlesSettings.credentials(context) ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            openSubtitles.search(auth, query, page)
        }
        SubtitleProvider.WYZIE -> {
            if (page > 1) return OpenSubtitlesSearchPage(emptyList(), page, 1)
            val key = SubtitleProviderSettings.apiKey(context, SubtitleProvider.WYZIE)
                ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            OpenSubtitlesSearchPage(wyzie.search(key, query, imdbId), 1, 1)
        }
        SubtitleProvider.SUBDL -> {
            if (page > 1) return OpenSubtitlesSearchPage(emptyList(), page, 1)
            val key = SubtitleProviderSettings.apiKey(context, SubtitleProvider.SUBDL)
                ?: fail(OpenSubtitlesFailureReason.AUTHENTICATION)
            OpenSubtitlesSearchPage(subdl.search(key, query, imdbId), 1, 1)
        }
    }
}

private fun syntheticSubtitleId(provider: SubtitleProvider, uniqueKey: String): Int {
    val raw = "${provider.id}:$uniqueKey".hashCode() and Int.MAX_VALUE
    return -raw - 1
}

private fun wyzieLanguageCode(code: String): String =
    code.trim().lowercase(Locale.US).substringBefore('-')

private fun subdlLanguageCode(code: String): String = when (val lower = code.trim().lowercase(Locale.US)) {
    "pt-br" -> "BR_PT"
    "zh-tw" -> "ZH_BG"
    "zh-cn" -> "ZH"
    else -> lower.substringBefore('-').uppercase(Locale.US)
}

private fun normalizeSubDlLanguage(raw: String, fallbackLanguage: String): String {
    val clean = raw.trim().lowercase(Locale.US).replace('_', '-')
    if (clean.isEmpty()) return fallbackLanguage
    if (OPEN_SUBTITLES_LANGUAGE_CODE.matches(clean)) return clean
    return when (clean) {
        "brazillian-portuguese", "brazilian-portuguese", "br-pt" -> "pt-br"
        "big-5-code", "zh-bg" -> "zh-tw"
        "chinese-bg-code", "chinese" -> "zh-cn"
        else -> COMMON_SUBTITLE_LANGUAGES.firstOrNull {
            it.name.equals(raw.trim(), ignoreCase = true)
        }?.code ?: fallbackLanguage
    }
}

private fun appendSubDlKeyIfNeeded(url: String, apiKey: String): String {
    if ("api_key=" in url) return url
    val sep = if ('?' in url) '&' else '?'
    return "$url${sep}api_key=${URLEncoder.encode(apiKey, "UTF-8")}"
}

private fun <T> executeProviderCall(
    active: AtomicReference<OpenSubtitlesCall?>,
    action: (OpenSubtitlesCall) -> T,
): T {
    val operation = OpenSubtitlesCall()
    if (!active.compareAndSet(null, operation)) fail(OpenSubtitlesFailureReason.BUSY)
    val deadline = operation.startDeadline()
    try {
        operation.checkActive()
        val result = action(operation)
        operation.complete()
        return result
    } catch (error: OpenSubtitlesException) {
        operation.checkActive()
        throw error
    } catch (_: JSONException) {
        operation.checkActive()
        fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
    } catch (_: IllegalArgumentException) {
        operation.checkActive()
        fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
    } catch (_: SocketTimeoutException) {
        operation.checkActive()
        fail(OpenSubtitlesFailureReason.TIMEOUT)
    } catch (_: SecurityException) {
        operation.checkActive()
        fail(OpenSubtitlesFailureReason.NETWORK)
    } catch (_: IOException) {
        operation.checkActive()
        fail(OpenSubtitlesFailureReason.NETWORK)
    } finally {
        deadline.cancel(false)
        operation.cleanup()
        active.compareAndSet(operation, null)
    }
}

private fun fetchProviderText(
    operation: OpenSubtitlesCall,
    url: String,
    allowedHosts: Set<String>,
    userAgent: String,
    allowNotFound: Boolean,
): String? {
    var uri = validateProviderUri(url, allowedHosts)
    var redirects = 0
    while (true) {
        val conn = openProviderConnection(operation, uri, userAgent)
        try {
            conn.setRequestProperty("Accept", "application/json")
            val status = conn.responseCode
            if (status in REDIRECT_STATUS_CODES) {
                if (redirects++ >= PROVIDER_MAX_REDIRECTS) fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
                uri = resolveProviderRedirect(conn, uri, allowedHosts)
                continue
            }
            if (allowNotFound && status == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (!openSubtitlesHttpSuccess(status)) throw openSubtitlesHttpFailure(status)
            val out = ByteArrayOutputStream()
            conn.inputStream.use { copyBounded(operation, it, out, PROVIDER_MAX_JSON_BYTES) }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            operation.release(conn)
        }
    }
}

@Suppress("LongParameterList")
private fun downloadToFile(
    operation: OpenSubtitlesCall,
    url: String,
    allowedHosts: Set<String>,
    userAgent: String,
    destination: File,
    headers: Map<String, String> = emptyMap(),
) {
    var uri = atOpenSubtitlesStage(OpenSubtitlesFailureStage.DOWNLOAD_ADDRESS) {
        validateProviderUri(url, allowedHosts)
    }
    var redirects = 0
    while (true) {
        val conn = openProviderConnection(operation, uri, userAgent)
        try {
            conn.setRequestProperty("Accept", "*/*")
            if (uri.host?.lowercase(Locale.ROOT) in allowedHosts) {
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            }
            val status = conn.responseCode
            if (status in REDIRECT_STATUS_CODES) {
                if (redirects++ >= PROVIDER_MAX_REDIRECTS) fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
                uri = resolveProviderRedirect(conn, uri, allowedHosts)
                continue
            }
            if (status != HttpURLConnection.HTTP_OK) throw openSubtitlesHttpFailure(status)
            FileOutputStream(destination).use { out ->
                conn.inputStream.use { input -> copyBounded(operation, input, out, PROVIDER_MAX_DOWNLOAD_BYTES) }
                out.fd.sync()
            }
            return
        } finally {
            operation.release(conn)
        }
    }
}

private fun openProviderConnection(
    operation: OpenSubtitlesCall,
    uri: URI,
    userAgent: String,
): HttpURLConnection {
    operation.checkActive()
    val conn = uri.toURL().openConnection() as HttpURLConnection
    operation.track(conn)
    var configured = false
    try {
        conn.connectTimeout = PROVIDER_CONNECT_TIMEOUT_MS
        conn.readTimeout = PROVIDER_READ_TIMEOUT_MS
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", userAgent)
        configured = true
        return conn
    } finally {
        if (!configured) operation.release(conn)
    }
}

private fun validateProviderUri(value: String, allowedHosts: Set<String>): URI {
    if (value.length > PROVIDER_MAX_URL_LENGTH || value.any { it < ' ' || it == '\u007F' }) {
        fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
    }
    val uri = try {
        URI(value)
    } catch (_: Exception) {
        fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
    }
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.rawFragment != null) {
        fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
    }
    if (uri.port !in listOf(-1, HTTPS_DEFAULT_PORT) || uri.host?.lowercase(Locale.ROOT) !in allowedHosts) {
        fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
    }
    return uri
}

private fun isAllowedHttpsUrl(value: String, allowedHosts: Set<String>): Boolean = try {
    validateProviderUri(value, allowedHosts)
    true
} catch (_: OpenSubtitlesException) {
    false
}

private fun resolveProviderRedirect(
    conn: HttpURLConnection,
    origin: URI,
    allowedHosts: Set<String>,
): URI {
    val location = conn.getHeaderField("Location") ?: fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
    if (location.length > PROVIDER_MAX_URL_LENGTH) fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
    return try {
        validateProviderUri(origin.resolve(location).toString(), allowedHosts)
    } catch (_: IllegalArgumentException) {
        fail(OpenSubtitlesFailureReason.UNSAFE_HOST)
    }
}

private fun copyBounded(
    operation: OpenSubtitlesCall,
    input: InputStream,
    output: OutputStream,
    limit: Int,
) {
    val buf = ByteArray(BUFFER_BYTES)
    var total = 0
    while (true) {
        operation.checkActive()
        val count = input.read(buf, 0, minOf(buf.size, limit - total + 1))
        if (count < 0) break
        total += count
        if (total > limit) fail(OpenSubtitlesFailureReason.SIZE_LIMIT)
        output.write(buf, 0, count)
    }
}

private fun isZipFile(file: File): Boolean {
    if (file.length() < ZIP_MAGIC_LEN.toLong()) return false
    val magic = ByteArray(ZIP_MAGIC_LEN)
    FileInputStream(file).use { input ->
        if (input.read(magic) < ZIP_MAGIC_LEN) return false
    }
    return magic[0] == ZIP_MAGIC_0 && magic[1] == ZIP_MAGIC_1 &&
        magic[2] == ZIP_MAGIC_2 && magic[ZIP_MAGIC_LEN - 1] == ZIP_MAGIC_3
}

private fun extractBestSubtitleInPlace(
    operation: OpenSubtitlesCall,
    zipFile: File,
    query: OpenSubtitlesQuery?,
): String {
    var bestEntry: ZipEntry? = null
    var bestName: String? = null
    var bestScore = Int.MIN_VALUE
    var entriesRead = 0
    val extractedBytes = ZipFile(zipFile).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements() && entriesRead < PROVIDER_MAX_ZIP_ENTRIES) {
            operation.checkActive()
            val entry = entries.nextElement()
            entriesRead++
            val candidate = validZipSubtitleEntry(entry.isDirectory, entry.name.orEmpty())
            if (candidate != null) {
                val score = scoreZipEntry(candidate.first, candidate.second, query)
                if (score > bestScore) {
                    bestEntry = entry
                    bestName = candidate.first
                    bestScore = score
                }
            }
        }
        val chosen = bestEntry ?: fail(OpenSubtitlesFailureReason.UNSUPPORTED_SUBTITLE)
        val out = ByteArrayOutputStream()
        zip.getInputStream(chosen).use { input ->
            copyBounded(operation, input, out, PROVIDER_MAX_DOWNLOAD_BYTES)
        }
        out.toByteArray()
    }
    FileOutputStream(zipFile).use { out ->
        out.write(extractedBytes)
        out.fd.sync()
    }
    return bestName ?: "subtitle.srt"
}

private fun validZipSubtitleEntry(isDirectory: Boolean, entryName: String): Pair<String, String>? {
    if (isDirectory || entryName.startsWith("__MACOSX/") || "/__MACOSX/" in entryName || ".." in entryName) {
        return null
    }
    val leaf = entryName.substringAfterLast('/').substringAfterLast('\\')
    if (leaf.startsWith("._") || leaf.isEmpty()) return null
    val ext = leaf.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return if (ext in SUBTITLE_EXTS) leaf to ext else null
}

private val ANY_SEASON_EPISODE_REGEX = Regex("""(?<![a-z0-9])(?:s\d{1,2}e\d{1,3}|\d{1,2}x\d{1,3})(?!\d)""")

private fun scoreZipEntry(fileName: String, ext: String, query: OpenSubtitlesQuery?): Int {
    var score = if (ext == "srt" || ext == "ass") ZIP_SCORE_PREFERRED_EXT else ZIP_SCORE_OTHER_EXT
    val season = query?.season
    val episode = query?.episode
    if (season != null && episode != null) {
        val lower = fileName.lowercase(Locale.US)
        val exactRegex = Regex("""(?<![a-z0-9])(?:s0*${season}e0*${episode}|0*${season}x0*${episode})(?!\d)""")
        val partialRegex = Regex("""(?<![a-z0-9])(?:e0*${episode}|ep\.?\s*0*${episode})(?!\d)""")
        if (exactRegex.containsMatchIn(lower)) {
            score += ZIP_SCORE_EXACT_EPISODE
        } else if (!ANY_SEASON_EPISODE_REGEX.containsMatchIn(lower) && partialRegex.containsMatchIn(lower)) {
            score += ZIP_SCORE_PARTIAL_EPISODE
        }
    }
    return score
}

private fun parseJsonArrayOrNull(text: String): JSONArray? {
    val value = JSONTokener(text).nextValue()
    return when (value) {
        is JSONArray -> value
        is JSONObject -> value.optJSONArray("subtitles") ?: value.optJSONArray("data")
        else -> null
    }
}

private fun parseJsonObjectOrFail(text: String): JSONObject {
    val value = JSONTokener(text).nextValue()
    return value as? JSONObject ?: fail(OpenSubtitlesFailureReason.INVALID_RESPONSE)
}

private fun JSONObject.nonNullText(key: String): String =
    (opt(key) as? String)?.trim().orEmpty()
