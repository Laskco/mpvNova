package app.mpvnova.player.network

import java.io.IOException
import java.util.Locale

private const val HTTP_REDIRECT_MIN = 300
private const val HTTP_NOT_MODIFIED = 304
private const val HTTP_REDIRECT_MAX = 399
private const val MAX_DIRECT_REDIRECTS = 5
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443

internal fun openDirectHttpWithRedirects(
    initialUrl: String,
    method: String,
    extraHeaders: Map<String, String>,
    rangeHeader: String?,
): java.net.HttpURLConnection {
    var currentUrl = initialUrl
    val originUri = runCatching { java.net.URI(initialUrl) }.getOrNull()
    for (hop in 0..MAX_DIRECT_REDIRECTS) {
        val sameOrigin = isSameOrigin(originUri, currentUrl)
        val timeoutMs = NetworkStreamProxy.currentStreamTimeoutMs()
        val conn = (java.net.URL(currentUrl).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = false
            setRequestProperty("Accept-Encoding", "identity")
            extraHeaders.forEach { (k, v) ->
                if (sameOrigin || !isSensitiveAuthHeader(k)) {
                    setRequestProperty(k, v)
                }
            }
            rangeHeader?.let { setRequestProperty("Range", it) }
        }
        val code = conn.responseCode
        val location = conn.getHeaderField("Location")
        if (code !in HTTP_REDIRECT_MIN..HTTP_REDIRECT_MAX ||
            code == HTTP_NOT_MODIFIED ||
            location.isNullOrBlank() ||
            hop == MAX_DIRECT_REDIRECTS
        ) {
            return conn
        }
        val nextUrl = runCatching { java.net.URI(currentUrl).resolve(location).toString() }.getOrDefault(location)
        conn.disconnect()
        currentUrl = nextUrl
    }
    throw IOException("Too many HTTP redirects")
}

private fun isSameOrigin(origin: java.net.URI?, targetUrl: String): Boolean {
    if (origin == null) return false
    val target = runCatching { java.net.URI(targetUrl) }.getOrNull() ?: return false
    val oScheme = origin.scheme?.lowercase(Locale.US) ?: return false
    val tScheme = target.scheme?.lowercase(Locale.US) ?: return false
    if (oScheme != tScheme) return false
    if (!origin.host.equals(target.host, ignoreCase = true)) return false
    val oPort = origin.port.takeIf { it > 0 } ?: if (oScheme == "https") DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
    val tPort = target.port.takeIf { it > 0 } ?: if (tScheme == "https") DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
    return oPort == tPort
}

private fun isSensitiveAuthHeader(name: String): Boolean {
    val lower = name.lowercase(Locale.US)
    return lower == "authorization" || lower == "x-emby-authorization" || lower == "x-emby-token"
}
