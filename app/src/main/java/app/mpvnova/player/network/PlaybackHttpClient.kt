package app.mpvnova.player.network

import android.util.Log
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

private const val PLAYBACK_HTTP_TAG = "PlaybackHttpClient"
private const val DISPATCHER_MAX_REQUESTS = 64
private const val DISPATCHER_MAX_PER_HOST = 32
private const val POOL_MAX_IDLE = 16
private const val POOL_KEEP_ALIVE_MINUTES = 5L
private const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
private const val DEFAULT_READ_TIMEOUT_MS = 30_000
private const val MAX_REDIRECT_HOPS = 5
private const val MAX_REMEMBERED_HOSTS = 64
private const val KIB_BYTES = 1024
private const val RECEIVE_WINDOW_REQUEST_BYTES = 8 * KIB_BYTES * KIB_BYTES
private const val UNKNOWN_CEILING_MIN_GRANT = 2 * RECEIVE_WINDOW_REQUEST_BYTES
private const val HTTP_MOVED_PERMANENTLY = 301
private const val HTTP_FOUND = 302
private const val HTTP_SEE_OTHER = 303
private const val HTTP_TEMP_REDIRECT = 307
private const val HTTP_PERM_REDIRECT = 308
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val HTTP_GONE = 410
private const val HTTP_UPGRADE_REQUIRED = 426
private const val HTTP_PRECONDITION_REQUIRED = 428
private const val HTTP_VERSION_NOT_SUPPORTED = 505
private const val RETRY_AFTER_MAX_MS = 60_000L
private const val MILLIS_PER_SECOND = 1_000L
private const val FALLBACK_USER_AGENT = "mpvNova/1.0"

private val REDIRECT_STATUS_CODES = setOf(
    HTTP_MOVED_PERMANENTLY,
    HTTP_FOUND,
    HTTP_SEE_OTHER,
    HTTP_TEMP_REDIRECT,
    HTTP_PERM_REDIRECT,
)

private val SENSITIVE_REDIRECT_HEADERS = setOf(
    "authorization",
    "cookie",
    "host",
    "proxy-authorization",
    "x-emby-authorization",
    "x-emby-token",
    "x-mediabrowser-token",
    "x-plex-token",
)

private val ALWAYS_STRIPPED_HEADERS = setOf(
    "accept-encoding",
    "connection",
    "content-length",
    "range",
)

private val HTTP2_UPGRADE_CODES = setOf(HTTP_UPGRADE_REQUIRED, HTTP_VERSION_NOT_SUPPORTED)
private val UA_FALLBACK_CODES = setOf(HTTP_FORBIDDEN, HTTP_PRECONDITION_REQUIRED)
private val PINNED_EXPIRED_CODES = setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_NOT_FOUND, HTTP_GONE)

internal object PlaybackHttpClient {
    private val sharedPool = ConnectionPool(POOL_MAX_IDLE, POOL_KEEP_ALIVE_MINUTES, TimeUnit.MINUTES)
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = DISPATCHER_MAX_REQUESTS
        maxRequestsPerHost = DISPATCHER_MAX_PER_HOST
    }

    private val fallbackUaHosts: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val http2OnlyHosts: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private val baseHttp1Client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedPool)
            .dns(IPv4FirstDns)
            .socketFactory(PlaybackSocketFactory)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(DEFAULT_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(DEFAULT_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val baseHttp2Client: OkHttpClient by lazy {
        baseHttp1Client.newBuilder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .build()
    }

    fun clientFor(timeoutMs: Int?, useHttp2: Boolean): OkHttpClient {
        val base = if (useHttp2) baseHttp2Client else baseHttp1Client
        val effectiveRead = (timeoutMs ?: DEFAULT_READ_TIMEOUT_MS).toLong()
        val effectiveConnect = minOf(effectiveRead, DEFAULT_CONNECT_TIMEOUT_MS.toLong())
        if (effectiveRead == DEFAULT_READ_TIMEOUT_MS.toLong() &&
            effectiveConnect == DEFAULT_CONNECT_TIMEOUT_MS.toLong()
        ) {
            return base
        }
        return base.newBuilder()
            .connectTimeout(effectiveConnect, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveRead, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveConnect, TimeUnit.MILLISECONDS)
            .build()
    }

    @Suppress("LongParameterList")
    fun openWithRedirectPinning(
        initialUrl: String,
        pinnedUrlRef: AtomicReference<String?>?,
        method: String,
        headers: Map<String, String>,
        rangeHeader: String?,
        timeoutMs: Int?,
        onCallCreated: ((Call) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): PlaybackHttpResult {
        val originHttpUrl = initialUrl.toHttpUrlOrNull()
        val pinned = pinnedUrlRef?.get()
        if (pinned != null && pinned != initialUrl) {
            val pinnedResult = tryOpenPinned(
                pinnedUrl = pinned,
                originHttpUrl = originHttpUrl,
                pinnedUrlRef = pinnedUrlRef,
                method = method,
                headers = headers,
                rangeHeader = rangeHeader,
                timeoutMs = timeoutMs,
                onCallCreated = onCallCreated,
                isCancelled = isCancelled,
            )
            if (pinnedResult != null) return pinnedResult
        }

        val result = executeFollowingRedirects(
            startUrl = initialUrl,
            originHttpUrl = originHttpUrl,
            method = method,
            headers = headers,
            rangeHeader = rangeHeader,
            timeoutMs = timeoutMs,
            onCallCreated = onCallCreated,
            isCancelled = isCancelled,
        )
        if (result.response.isSuccessful && pinnedUrlRef != null && result.finalUrl != initialUrl) {
            pinnedUrlRef.set(result.finalUrl)
        }
        return result
    }

    @Suppress("LongParameterList")
    private fun tryOpenPinned(
        pinnedUrl: String,
        originHttpUrl: HttpUrl?,
        pinnedUrlRef: AtomicReference<String?>,
        method: String,
        headers: Map<String, String>,
        rangeHeader: String?,
        timeoutMs: Int?,
        onCallCreated: ((Call) -> Unit)?,
        isCancelled: (() -> Boolean)?,
    ): PlaybackHttpResult? {
        try {
            val result = executeFollowingRedirects(
                startUrl = pinnedUrl,
                originHttpUrl = originHttpUrl,
                method = method,
                headers = headers,
                rangeHeader = rangeHeader,
                timeoutMs = timeoutMs,
                onCallCreated = onCallCreated,
                isCancelled = isCancelled,
            )
            if (result.response.code !in PINNED_EXPIRED_CODES) {
                if (result.response.isSuccessful && result.finalUrl != pinnedUrl) {
                    pinnedUrlRef.compareAndSet(pinnedUrl, result.finalUrl)
                }
                return result
            }
            result.response.close()
            pinnedUrlRef.compareAndSet(pinnedUrl, null)
            Log.d(PLAYBACK_HTTP_TAG, "Pinned URL returned ${result.response.code}; falling back to original URL")
        } catch (error: IOException) {
            if (isCancelled?.invoke() == true || Thread.currentThread().isInterrupted) throw error
            pinnedUrlRef.compareAndSet(pinnedUrl, null)
            Log.d(PLAYBACK_HTTP_TAG, "Pinned URL failed (${error.javaClass.simpleName}); falling back to original URL")
        }
        return null
    }

    @Suppress("LongParameterList")
    private fun executeFollowingRedirects(
        startUrl: String,
        originHttpUrl: HttpUrl?,
        method: String,
        headers: Map<String, String>,
        rangeHeader: String?,
        timeoutMs: Int?,
        onCallCreated: ((Call) -> Unit)?,
        isCancelled: (() -> Boolean)?,
    ): PlaybackHttpResult {
        var currentUrl = startUrl
        for (hop in 0..MAX_REDIRECT_HOPS) {
            checkNotCancelled(isCancelled)
            val currentHttpUrl = currentUrl.toHttpUrlOrNull() ?: throw IOException("Invalid HTTP URL")
            val sameOrigin = isSameOrigin(originHttpUrl, currentHttpUrl)
            val response = executeSingleHopWithFallbacks(
                httpUrl = currentHttpUrl,
                method = method,
                headers = headers,
                sameOrigin = sameOrigin,
                rangeHeader = rangeHeader,
                timeoutMs = timeoutMs,
                onCallCreated = onCallCreated,
                isCancelled = isCancelled,
            )
            val location = response.header("Location")
            val hasRedirect = response.code in REDIRECT_STATUS_CODES && !location.isNullOrBlank()
            if (!hasRedirect) {
                return PlaybackHttpResult(response = response, finalUrl = currentUrl)
            }
            val resolved = if (hop < MAX_REDIRECT_HOPS) currentHttpUrl.resolve(location)?.toString() else null
            response.close()
            currentUrl = resolved ?: throw IOException(
                if (hop == MAX_REDIRECT_HOPS) "Too many HTTP redirects" else "Invalid redirect target",
            )
        }
        error("Unreachable")
    }

    @Suppress("LongParameterList")
    private fun executeSingleHopWithFallbacks(
        httpUrl: HttpUrl,
        method: String,
        headers: Map<String, String>,
        sameOrigin: Boolean,
        rangeHeader: String?,
        timeoutMs: Int?,
        onCallCreated: ((Call) -> Unit)?,
        isCancelled: (() -> Boolean)?,
    ): Response {
        val hostKey = httpUrl.host.lowercase(Locale.ROOT)
        val useFallbackUa = hostKey in fallbackUaHosts
        val useHttp2 = hostKey in http2OnlyHosts
        var response = executeCall(
            httpUrl = httpUrl,
            method = method,
            headers = headers,
            sameOrigin = sameOrigin,
            rangeHeader = rangeHeader,
            timeoutMs = timeoutMs,
            useHttp2 = useHttp2,
            overrideUserAgent = if (useFallbackUa) FALLBACK_USER_AGENT else null,
            onCallCreated = onCallCreated,
        )
        if (!useHttp2 && response.code in HTTP2_UPGRADE_CODES) {
            response.close()
            checkNotCancelled(isCancelled)
            rememberBoundedHost(http2OnlyHosts, hostKey)
            response = executeCall(
                httpUrl = httpUrl,
                method = method,
                headers = headers,
                sameOrigin = sameOrigin,
                rangeHeader = rangeHeader,
                timeoutMs = timeoutMs,
                useHttp2 = true,
                overrideUserAgent = if (useFallbackUa) FALLBACK_USER_AGENT else null,
                onCallCreated = onCallCreated,
            )
        }
        if (!useFallbackUa && response.code in UA_FALLBACK_CODES && isBrowserUserAgent(headers)) {
            response.close()
            checkNotCancelled(isCancelled)
            val retried = executeCall(
                httpUrl = httpUrl,
                method = method,
                headers = headers,
                sameOrigin = sameOrigin,
                rangeHeader = rangeHeader,
                timeoutMs = timeoutMs,
                useHttp2 = hostKey in http2OnlyHosts,
                overrideUserAgent = FALLBACK_USER_AGENT,
                onCallCreated = onCallCreated,
            )
            if (retried.isSuccessful || retried.code in REDIRECT_STATUS_CODES) {
                rememberBoundedHost(fallbackUaHosts, hostKey)
            }
            response = retried
        }
        return response
    }

    @Suppress("LongParameterList")
    private fun executeCall(
        httpUrl: HttpUrl,
        method: String,
        headers: Map<String, String>,
        sameOrigin: Boolean,
        rangeHeader: String?,
        timeoutMs: Int?,
        useHttp2: Boolean,
        overrideUserAgent: String?,
        onCallCreated: ((Call) -> Unit)?,
    ): Response {
        val builder = Request.Builder().url(httpUrl)
        if (method == "HEAD") builder.head() else builder.get()
        builder.header("Accept-Encoding", "identity")
        var hasUserAgent = false
        headers.forEach { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || value.isEmpty()) return@forEach
            val lower = key.lowercase(Locale.ROOT)
            if (lower in ALWAYS_STRIPPED_HEADERS) return@forEach
            if (!sameOrigin && lower in SENSITIVE_REDIRECT_HEADERS) return@forEach
            val finalValue = if (lower == "user-agent") {
                hasUserAgent = true
                overrideUserAgent ?: value
            } else {
                value
            }
            try {
                builder.header(key, finalValue)
            } catch (error: IllegalArgumentException) {
                Log.v(PLAYBACK_HTTP_TAG, "Skipping invalid HTTP header $key: ${error.message}")
            }
        }
        if (!hasUserAgent && overrideUserAgent != null) {
            builder.header("User-Agent", overrideUserAgent)
        }
        rangeHeader?.takeIf { it.isNotBlank() }?.let { builder.header("Range", it) }

        val call = clientFor(timeoutMs, useHttp2).newCall(builder.build())
        onCallCreated?.invoke(call)
        return call.execute()
    }

    private fun checkNotCancelled(isCancelled: (() -> Boolean)?) {
        if (isCancelled?.invoke() == true || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("HTTP request cancelled")
        }
    }

    private fun isSameOrigin(origin: HttpUrl?, target: HttpUrl?): Boolean {
        if (origin == null || target == null) return false
        return origin.scheme.equals(target.scheme, ignoreCase = true) &&
            origin.host.equals(target.host, ignoreCase = true) &&
            origin.port == target.port
    }

    private fun isBrowserUserAgent(headers: Map<String, String>): Boolean {
        val ua = headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.trim()
            ?: return false
        return ua.startsWith("Mozilla/", ignoreCase = true)
    }

    private fun rememberBoundedHost(target: MutableSet<String>, hostKey: String) {
        if (target.size >= MAX_REMEMBERED_HOSTS) target.clear()
        target.add(hostKey)
    }

    fun parseRetryAfterMs(headerValue: String?): Long? {
        val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val seconds = raw.toLongOrNull()
        val parsedMs = if (seconds != null) {
            seconds * MILLIS_PER_SECOND
        } else {
            try {
                val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
                fmt.parse(raw)?.time?.minus(System.currentTimeMillis())
            } catch (_: ParseException) {
                null
            }
        }
        return parsedMs?.coerceIn(0L, RETRY_AFTER_MAX_MS)
    }
}

internal data class PlaybackHttpResult(
    val response: Response,
    val finalUrl: String,
)

internal object IPv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        if (addresses.size <= 1) return addresses
        val ipv4 = ArrayList<InetAddress>(addresses.size)
        val other = ArrayList<InetAddress>(addresses.size)
        for (addr in addresses) {
            if (addr is Inet4Address) ipv4.add(addr) else other.add(addr)
        }
        return if (ipv4.isEmpty() || other.isEmpty()) addresses else ipv4 + other
    }
}

internal object PlaybackReceiveWindow {
    val bytes: Int by lazy { decide(::grantFor, ::readTuningCeiling) }

    internal fun decide(grant: (Int) -> Int, ceiling: () -> Int?): Int {
        val granted = runCatching { grant(RECEIVE_WINDOW_REQUEST_BYTES) }.getOrDefault(0)
        val tuningMax = ceiling()
        val useFixed = if (tuningMax != null) {
            granted > tuningMax
        } else {
            granted >= UNKNOWN_CEILING_MIN_GRANT
        }
        Log.d(
            PLAYBACK_HTTP_TAG,
            "ReceiveWindow: reqKb=${RECEIVE_WINDOW_REQUEST_BYTES / KIB_BYTES} " +
                "grantedKb=${granted / KIB_BYTES} " +
                "tuningMaxKb=${tuningMax?.let { it / KIB_BYTES } ?: "-"} used=$useFixed",
        )
        return if (useFixed) RECEIVE_WINDOW_REQUEST_BYTES else 0
    }

    private fun grantFor(size: Int): Int = Socket().use { socket ->
        socket.receiveBufferSize = size
        socket.receiveBufferSize
    }

    private fun readTuningCeiling(): Int? = runCatching {
        File("/proc/sys/net/ipv4/tcp_rmem")
            .readText()
            .trim()
            .split(Regex("\\s+"))
            .lastOrNull()
            ?.toIntOrNull()
    }.getOrNull()
}

internal object PlaybackSocketFactory : SocketFactory() {
    private val delegate: SocketFactory = getDefault()

    override fun createSocket(): Socket = delegate.createSocket().configurePlaybackSocket()

    override fun createSocket(host: String?, port: Int): Socket =
        delegate.createSocket(host, port).configurePlaybackSocket()

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(host, port, localHost, localPort).configurePlaybackSocket()

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        delegate.createSocket(host, port).configurePlaybackSocket()

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = delegate.createSocket(address, port, localAddress, localPort).configurePlaybackSocket()

    private fun Socket.configurePlaybackSocket(): Socket = apply {
        try {
            tcpNoDelay = true
        } catch (error: SocketException) {
            Log.v(PLAYBACK_HTTP_TAG, "Unable to set TCP_NODELAY: ${error.message}")
        }
        val windowBytes = PlaybackReceiveWindow.bytes
        if (windowBytes > 0) {
            try {
                receiveBufferSize = windowBytes
            } catch (error: SocketException) {
                Log.v(PLAYBACK_HTTP_TAG, "Unable to set SO_RCVBUF: ${error.message}")
            }
        }
    }
}
