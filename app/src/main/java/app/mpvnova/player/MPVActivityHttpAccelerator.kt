package app.mpvnova.player

import android.content.Intent
import android.util.Log
import app.mpvnova.player.network.DirectHttpStreamRegistry
import app.mpvnova.player.network.NetworkStreamProxy
import java.util.Locale

private const val HTTP_ACCEL_EXTRA_HEADERS = "headers"
private const val HTTP_HEADER_ASCII_MIN = 0x20
private const val HTTP_HEADER_ASCII_DEL = 0x7F
private val HEADER_LINE_REGEX = Regex("""^[!#$%&'*+\-.^_`|~0-9A-Za-z]+:\s*\S.*$""")

internal fun MPVActivity.prewarmPlaybackPathBeforeInit(
    sourceIntent: Intent?,
    filepath: String,
) {
    val config = applicationContext.currentHttpAcceleratorConfig()
    NetworkStreamProxy.setHttpAcceleratorConfig(config)
    if (!config.enabled) return
    if (DirectHttpStreamRegistry.isEligibleForHttpAcceleration(filepath)) {
        val intentHeaders = parseIntentHttpHeaders(sourceIntent)
        val fileName = pendingFileName
            ?: MediaTitleResolver.fileNameFromPathLike(filepath)
            ?: "stream"
        NetworkStreamProxy.registerAcceleratedHttpUrl(
            originalUrl = filepath,
            headers = intentHeaders,
            fileName = fileName,
            prewarm = true,
        )
        return
    }
    NetworkStreamProxy.prewarmAcceleratedStreamAsync(filepath)
}

internal fun MPVActivity.resolvePlaybackPathWithHttpAccelerator(
    sourceIntent: Intent?,
    filepath: String,
    prewarm: Boolean = true,
): String {
    val config = applicationContext.currentHttpAcceleratorConfig()
    NetworkStreamProxy.setHttpAcceleratorConfig(config)
    val intentHeaders = parseIntentHttpHeaders(sourceIntent)

    if (config.enabled && DirectHttpStreamRegistry.isEligibleForHttpAcceleration(filepath)) {
        val fileName = pendingFileName
            ?: MediaTitleResolver.fileNameFromPathLike(filepath)
            ?: "stream"
        val proxyUrl = NetworkStreamProxy.registerAcceleratedHttpUrl(
            originalUrl = filepath,
            headers = intentHeaders,
            fileName = fileName,
            prewarm = prewarm,
        )
        if (proxyUrl != null) {
            Log.d(
                MPV_ACTIVITY_TAG,
                "HTTP accelerator active (connections=${config.parallelConnections}, chunk=${config.chunkSizeMiB}MiB)",
            )
            return proxyUrl
        }
    }
    if (config.enabled && prewarm) {
        NetworkStreamProxy.prewarmAcceleratedStreamAsync(filepath)
    }

    applyFallbackIntentHeadersToMpv(intentHeaders)
    return filepath
}

internal fun parseIntentHttpHeaders(intent: Intent?): Map<String, String> {
    val raw = intent?.getStringArrayExtra(HTTP_ACCEL_EXTRA_HEADERS) ?: return emptyMap()
    if (raw.isEmpty()) return emptyMap()
    val parsed = LinkedHashMap<String, String>()
    val nonBlank = raw.filter { it.isNotBlank() }
    val allColonLines = nonBlank.isNotEmpty() && nonBlank.all(::isColonHeaderLine)
    if (allColonLines) {
        nonBlank.forEach { entry ->
            val colon = entry.indexOf(':')
            if (colon > 0) {
                putSanitizedHeader(parsed, entry.substring(0, colon), entry.substring(colon + 1))
            }
        }
    } else if (raw.size % 2 == 0) {
        var i = 0
        while (i + 1 < raw.size) {
            putSanitizedHeader(parsed, raw[i], raw[i + 1])
            i += 2
        }
    }
    return parsed
}

private fun isColonHeaderLine(entry: String): Boolean {
    val trimmed = entry.trim()
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return false
    }
    return HEADER_LINE_REGEX.matches(trimmed)
}

private fun putSanitizedHeader(target: MutableMap<String, String>, rawKey: String, rawValue: String) {
    val key = rawKey.trim()
    val value = rawValue.trim()
    if (key.isEmpty() || value.isEmpty()) return
    if (key.any(::isInvalidHeaderChar) || value.any(::isInvalidHeaderChar)) return
    target[key] = value
}

private fun isInvalidHeaderChar(ch: Char): Boolean =
    ch.code < HTTP_HEADER_ASCII_MIN || ch.code == HTTP_HEADER_ASCII_DEL

private fun MPVActivity.applyFallbackIntentHeadersToMpv(headers: Map<String, String>) {
    if (headers.isEmpty()) return
    headers.forEach { (key, value) ->
        when (key.lowercase(Locale.ROOT)) {
            "user-agent" -> addOnloadOption("user-agent", value)
            "referer", "referrer" -> addOnloadOption("referrer", value)
            else -> playbackSession.onloadCommands.add(
                arrayOf("change-list", "file-local-options/http-header-fields", "append", "$key: $value"),
            )
        }
    }
}
