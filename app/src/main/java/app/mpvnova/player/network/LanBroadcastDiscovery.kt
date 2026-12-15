package app.mpvnova.player.network

import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale

private const val SSDP_MULTICAST_ADDR = "239.255.255.250"
private const val SSDP_PORT = 1900
private const val SSDP_TIMEOUT_MS = 2_500
private const val JELLYFIN_DISCOVERY_PORT = 7359
private const val JELLYFIN_DISCOVERY_TIMEOUT_MS = 2_000
private const val UDP_BUFFER_SIZE = 4096
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443

internal object LanBroadcastDiscovery {
    private val SSDP_SEARCH_TARGETS = listOf(
        "urn:schemas-upnp-org:device:MediaServer:1",
        "urn:schemas-upnp-org:service:ContentDirectory:1",
    )

    private fun buildSsdpPayload(searchTarget: String): ByteArray = (
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $SSDP_MULTICAST_ADDR:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $searchTarget\r\n\r\n"
        ).toByteArray(Charsets.US_ASCII)

    private val JELLYFIN_QUERY_PAYLOAD = "Who is JellyfinServer?".toByteArray(Charsets.UTF_8)

    fun discoverDlnaServers(
        isStillActive: () -> Boolean,
        onFound: (DiscoveredLanServer) -> Unit,
    ) {
        val seenLocations = HashSet<String>()
        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return
        try {
            val group = InetAddress.getByName(SSDP_MULTICAST_ADDR)
            SSDP_SEARCH_TARGETS.forEach { target ->
                val payload = buildSsdpPayload(target)
                socket.send(DatagramPacket(payload, payload.size, group, SSDP_PORT))
            }
            val deadline = System.currentTimeMillis() + SSDP_TIMEOUT_MS
            val buf = ByteArray(UDP_BUFFER_SIZE)
            var receiving = true
            while (receiving && isStillActive()) {
                val remaining = deadline - System.currentTimeMillis()
                val text = if (remaining > 0L) {
                    socket.soTimeout = remaining.coerceAtLeast(1L).toInt()
                    receiveUdpPacketText(socket, buf)
                } else {
                    null
                }
                if (text == null) {
                    receiving = false
                } else {
                    val location = extractHttpHeader(text, "location")
                    if (location != null && seenLocations.add(location)) {
                        parseDlnaLocation(location)?.let(onFound)
                    }
                }
            }
        } catch (_: IOException) {
            // Network multicast unavailable on interface.
        } finally {
            runCatching { socket.close() }
        }
    }

    fun discoverJellyfinServers(
        isStillActive: () -> Boolean,
        onFound: (DiscoveredLanServer) -> Unit,
    ) {
        val seenKeys = HashSet<String>()
        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return
        try {
            socket.broadcast = true
            val broadcastAddr = InetAddress.getByName("255.255.255.255")
            socket.send(
                DatagramPacket(
                    JELLYFIN_QUERY_PAYLOAD,
                    JELLYFIN_QUERY_PAYLOAD.size,
                    broadcastAddr,
                    JELLYFIN_DISCOVERY_PORT,
                ),
            )
            val deadline = System.currentTimeMillis() + JELLYFIN_DISCOVERY_TIMEOUT_MS
            val buf = ByteArray(UDP_BUFFER_SIZE)
            var receiving = true
            while (receiving && isStillActive()) {
                val remaining = deadline - System.currentTimeMillis()
                val text = if (remaining > 0L) {
                    socket.soTimeout = remaining.coerceAtLeast(1L).toInt()
                    receiveUdpPacketText(socket, buf)?.trim()
                } else {
                    null
                }
                if (text == null) {
                    receiving = false
                } else {
                    val discovered = parseJellyfinDiscoveryJson(text)
                    if (discovered != null && seenKeys.add(discovered.stableKey)) {
                        onFound(discovered)
                    }
                }
            }
        } catch (_: IOException) {
            // UDP broadcast unavailable on interface.
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun receiveUdpPacketText(socket: DatagramSocket, buf: ByteArray): String? {
        val packet = DatagramPacket(buf, buf.size)
        return try {
            socket.receive(packet)
            String(packet.data, 0, packet.length, Charsets.UTF_8)
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    private fun parseDlnaLocation(locationUrl: String): DiscoveredLanServer? {
        val uri = runCatching { URI(locationUrl) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val https = uri.scheme.equals("https", ignoreCase = true)
        val port = uri.port.takeIf { it > 0 } ?: if (https) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val desc = DlnaClient.fetchDeviceDescription(locationUrl) ?: return null
        val path = NetworkModels.normalizeRelativePath(uri.path.orEmpty())
        return DiscoveredLanServer(
            serviceName = desc.friendlyName,
            protocol = NetworkProtocol.DLNA,
            host = host,
            port = port,
            useHttps = https,
            basePath = path,
        )
    }

    internal fun parseJellyfinDiscoveryJson(rawJson: String): DiscoveredLanServer? = runCatching {
        val obj = JSONObject(rawJson)
        val address = obj.optString("Address", "").trim()
        val name = obj.optString("Name", "").trim().ifEmpty { "Jellyfin" }
        val uri = URI(address)
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val https = uri.scheme.equals("https", ignoreCase = true)
        val port = uri.port.takeIf { it > 0 } ?: if (https) DEFAULT_HTTPS_PORT else DEFAULT_HTTP_PORT
        val path = NetworkModels.normalizeRelativePath(uri.path.orEmpty())
        DiscoveredLanServer(
            serviceName = name,
            protocol = NetworkProtocol.JELLYFIN,
            host = host,
            port = port,
            useHttps = https,
            basePath = path,
        )
    }.getOrNull()

    private fun extractHttpHeader(raw: String, headerNameLower: String): String? {
        raw.lineSequence().forEach { line ->
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().lowercase(Locale.US) == headerNameLower) {
                return line.substring(colon + 1).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }
}
