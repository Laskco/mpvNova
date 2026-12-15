package app.mpvnova.player

import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal enum class LanUrlAction {
    PLAY,
    SAVE,
}

internal data class LanUrlSubmission(
    val url: String,
    val label: String,
    val action: LanUrlAction,
)

internal data class LanUrlShareInfo(
    val hostIp: String,
    val port: Int,
    val pairingCode: String,
) {
    val desktopUrl: String get() = "http://$hostIp:$port"
    val qrUrl: String get() = "http://$hostIp:$port/?code=$pairingCode"
    val formattedCode: String get() = pairingCode.toCharArray().joinToString(" ")
}

internal class LanUrlShareServer(
    private val theme: LanUrlShareTheme,
    private val onSubmission: (LanUrlSubmission) -> Unit,
    private val onCodeRotated: (LanUrlShareInfo) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val random = SecureRandom()
    private val running = AtomicBoolean(false)
    private val failedAttempts = AtomicInteger(0)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptExecutor: ExecutorService? = null

    @Volatile
    private var workerExecutor: ExecutorService? = null

    @Volatile
    private var hostIp: String = ""

    @Volatile
    private var boundPort: Int = 0

    @Volatile
    private var pairingCode: String = generateCode()

    fun start(): LanUrlShareInfo? {
        if (running.get()) return currentInfo()
        val ip = detectLanIpv4Address() ?: return null
        val socket = openPreferredSocket() ?: return null
        hostIp = ip
        boundPort = socket.localPort
        pairingCode = generateCode()
        failedAttempts.set(0)
        serverSocket = socket
        running.set(true)

        val acceptPool = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mpvNova-url-share-accept").apply { isDaemon = true }
        }
        val workerPool = Executors.newFixedThreadPool(MAX_WORKERS) { runnable ->
            Thread(runnable, "mpvNova-url-share-worker").apply { isDaemon = true }
        }
        acceptExecutor = acceptPool
        workerExecutor = workerPool
        acceptPool.execute { acceptLoop(socket, workerPool) }
        return currentInfo()
    }

    fun rotateCode(): LanUrlShareInfo {
        pairingCode = generateCode()
        failedAttempts.set(0)
        return currentInfo()
    }

    fun currentInfo(): LanUrlShareInfo = LanUrlShareInfo(
        hostIp = hostIp,
        port = boundPort,
        pairingCode = pairingCode,
    )

    fun stop() {
        if (!running.getAndSet(false)) return
        val socket = serverSocket
        serverSocket = null
        if (socket != null) {
            try {
                socket.close()
            } catch (_: IOException) {
                // Closing listening socket intentionally interrupts accept().
            }
        }
        acceptExecutor?.shutdownNow()
        workerExecutor?.shutdownNow()
        acceptExecutor = null
        workerExecutor = null
    }

    private fun acceptLoop(socket: ServerSocket, workers: ExecutorService) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                workers.execute { handleClient(client) }
            } catch (_: IOException) {
                if (!running.get()) return
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val request = parseHttpRequest(input)
            if (request == null) {
                writeJson(output, STATUS_BAD_REQUEST, false, "Malformed HTTP request.")
                return
            }
            when {
                request.method == "GET" && request.path == "/" -> {
                    val html = LanUrlSharePage.renderHtml(theme, request.queryCode)
                    writeHtml(output, html)
                }
                request.method == "POST" && request.path == "/api/send" -> {
                    handleSendPost(request.body, output)
                }
                else -> {
                    writeJson(output, STATUS_NOT_FOUND, false, "Not found.")
                }
            }
        } catch (_: IOException) {
            // Client disconnected or timed out.
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
                // Ignore close failure.
            }
        }
    }

    private fun handleSendPost(body: String, output: OutputStream) {
        val json = try {
            JSONObject(body)
        } catch (_: JSONException) {
            writeJson(output, STATUS_BAD_REQUEST, false, "Invalid request payload.")
            return
        }
        val submittedCode = json.optString("code", "").trim()
        if (!isCodeMatch(submittedCode)) {
            val attempts = failedAttempts.incrementAndGet()
            if (attempts >= MAX_FAILED_PIN_ATTEMPTS) {
                val rotated = rotateCode()
                mainHandler.post { onCodeRotated(rotated) }
                writeJson(
                    output,
                    STATUS_FORBIDDEN,
                    false,
                    "Too many wrong codes. A new pairing code is now shown on your TV.",
                )
            } else {
                writeJson(output, STATUS_FORBIDDEN, false, "Incorrect pairing code. Check your TV screen.")
            }
            return
        }
        val rawUrl = json.optString("url", "").trim()
        val rawLabel = json.optString("label", "").trim().take(MAX_LABEL_LENGTH)
        val actionRaw = json.optString("action", "play").trim().lowercase(Locale.ROOT)
        if (!isAllowedStreamUrl(rawUrl)) {
            writeJson(
                output,
                STATUS_BAD_REQUEST,
                false,
                "Enter a valid stream URL (http, https, rtsp, rtmp, udp, srt, etc.).",
            )
            return
        }
        failedAttempts.set(0)
        val action = if (actionRaw == "save") LanUrlAction.SAVE else LanUrlAction.PLAY
        val submission = LanUrlSubmission(url = rawUrl, label = rawLabel, action = action)
        mainHandler.post { onSubmission(submission) }
        val responseMsg = if (action == LanUrlAction.SAVE) {
            "Saved to Open URL on your TV."
        } else {
            "Opening stream on your TV..."
        }
        writeJson(output, STATUS_OK, true, responseMsg)
    }

    private fun isCodeMatch(candidate: String): Boolean {
        val expected = pairingCode.toByteArray(Charsets.UTF_8)
        val actual = candidate.toByteArray(Charsets.UTF_8)
        return actual.size == expected.size && MessageDigest.isEqual(expected, actual)
    }

    private fun generateCode(): String =
        (PIN_MIN + random.nextInt(PIN_RANGE)).toString()

    private fun openPreferredSocket(): ServerSocket? {
        for (port in PREFERRED_PORTS) {
            val socket = tryBind(port)
            if (socket != null) return socket
        }
        return tryBind(0)
    }

    private fun tryBind(port: Int): ServerSocket? = try {
        ServerSocket(port)
    } catch (_: IOException) {
        null
    }

    private data class ParsedRequest(
        val method: String,
        val path: String,
        val queryCode: String?,
        val body: String,
    )

    private fun parseHttpRequest(input: BufferedInputStream): ParsedRequest? {
        val requestLine = readLineCrlf(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < MIN_REQUEST_LINE_PARTS) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val rawTarget = parts[1]
        val path = rawTarget.substringBefore('?')
        val query = rawTarget.substringAfter('?', "")
        val queryCode = extractQueryCode(query)
        var contentLength = 0
        var headerCount = 0
        var line = readLineCrlf(input)
        while (headerCount < MAX_HEADERS && !line.isNullOrEmpty()) {
            headerCount++
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("content-length", ignoreCase = true)) {
                contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
            }
            line = readLineCrlf(input)
        }
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null
        val body = if (contentLength > 0) readExactBytes(input, contentLength) else ""
        return ParsedRequest(method = method, path = path, queryCode = queryCode, body = body)
    }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (buffer.size() < MAX_HEADER_LINE_BYTES) {
            val next = input.read()
            if (next == -1) return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
            if (next == '\n'.code) break
            if (next != '\r'.code) buffer.write(next)
        }
        return buffer.toString(Charsets.UTF_8.name())
    }

    private fun readExactBytes(input: BufferedInputStream, count: Int): String {
        val bytes = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(bytes, offset, count - offset)
            if (read <= 0) break
            offset += read
        }
        return String(bytes, 0, offset, Charsets.UTF_8)
    }

    private fun extractQueryCode(query: String): String? {
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val key = pair.substringBefore('=')
            if (key == "code") {
                val value = pair.substringAfter('=', "").filter { it.isDigit() }
                if (value.length == PIN_DIGITS) return value
            }
        }
        return null
    }

    private fun writeHtml(output: OutputStream, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append(SECURITY_HEADERS)
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun writeJson(output: OutputStream, status: String, ok: Boolean, message: String) {
        val payload = JSONObject()
            .put("ok", ok)
            .put("message", message)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(payload.size).append("\r\n")
            append(SECURITY_HEADERS)
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(payload)
        output.flush()
    }

    companion object {
        private val PREFERRED_PORTS = intArrayOf(8765, 8766, 8767)
        private const val MAX_WORKERS = 4
        private const val SOCKET_TIMEOUT_MS = 5_000
        private const val MAX_BODY_BYTES = 8_192
        private const val MAX_HEADER_LINE_BYTES = 2_048
        private const val MAX_HEADERS = 64
        private const val MAX_LABEL_LENGTH = 120
        private const val MAX_URL_LENGTH = 4_096
        private const val MIN_REQUEST_LINE_PARTS = 2
        private const val PIN_MIN = 1_000
        private const val PIN_RANGE = 9_000
        private const val PIN_DIGITS = 4
        private const val MAX_FAILED_PIN_ATTEMPTS = 10
        private const val STATUS_OK = "200 OK"
        private const val STATUS_BAD_REQUEST = "400 Bad Request"
        private const val STATUS_FORBIDDEN = "403 Forbidden"
        private const val STATUS_NOT_FOUND = "404 Not Found"
        private const val SECURITY_HEADERS =
            "Cache-Control: no-store\r\n" +
                "X-Content-Type-Options: nosniff\r\n" +
                "X-Frame-Options: DENY\r\n" +
                "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; " +
                "script-src 'unsafe-inline'; connect-src 'self'\r\n"

        private val BLOCKED_SCHEMES = setOf("file", "content", "data", "fd", "fdclose")

        internal fun isAllowedStreamUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            val hasControlChar = trimmed.any { it.code < 0x20 || it.code == 0x7F }
            if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || hasControlChar) return false
            val scheme = Uri.parse(trimmed).scheme?.lowercase(Locale.ROOT) ?: return false
            return scheme !in BLOCKED_SCHEMES && Utils.isValidOpenUrl(trimmed)
        }

        internal fun detectLanIpv4Address(): String? {
            val interfaces = try {
                NetworkInterface.getNetworkInterfaces()
            } catch (_: SocketException) {
                null
            } ?: return null
            var fallback: String? = null
            for (iface in interfaces.asSequence()) {
                val addr = extractUsableIpv4(iface) ?: continue
                if (isPreferredLanInterface(iface.name) && addr.isSiteLocalAddress) {
                    return addr.hostAddress
                }
                if (fallback == null || (addr.isSiteLocalAddress && !isPreferredLanInterface(iface.name))) {
                    fallback = addr.hostAddress
                }
            }
            return fallback
        }

        private fun extractUsableIpv4(iface: NetworkInterface): Inet4Address? {
            val usable = try {
                iface.isUp && !iface.isLoopback && !iface.isVirtual
            } catch (_: SocketException) {
                false
            }
            if (!usable || isIgnoredInterface(iface.name)) return null
            return iface.inetAddresses.asSequence()
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        }

        private fun isPreferredLanInterface(name: String?): Boolean {
            val lower = name.orEmpty().lowercase(Locale.ROOT)
            return lower.startsWith("eth") || lower.startsWith("wlan") || lower.startsWith("en")
        }

        private fun isIgnoredInterface(name: String?): Boolean {
            val lower = name.orEmpty().lowercase(Locale.ROOT)
            return lower.startsWith("tun") ||
                lower.startsWith("tap") ||
                lower.startsWith("dummy") ||
                lower.startsWith("rmnet") ||
                lower.startsWith("ccmni")
        }
    }
}
