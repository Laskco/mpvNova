package app.mpvnova.player.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private const val DISCOVERY_TAG = "LanDiscoveryManager"
private const val SERVICE_SMB = "_smb._tcp."
private const val SERVICE_WEBDAV = "_webdav._tcp."
private const val SERVICE_WEBDAVS = "_webdavs._tcp."
private const val SERVICE_FTP = "_ftp._tcp."
private const val SERVICE_SFTP = "_sftp-ssh._tcp."
private const val SERVICE_NFS = "_nfs._tcp."
private const val SMB_PORT = 445
private const val SCAN_TIMEOUT_MS = 8_000L
private const val PROBE_TIMEOUT_MS = 220
private const val PROBE_THREADS = 12
private const val SNAPSHOT_COALESCE_MS = 180L
private const val BROADCAST_THREADS = 3
private const val MAX_SUBNET_HOST = 254
private const val IPV4_BYTES = 4
private const val BYTE_MASK = 0xFF

internal class LanDiscoveryManager(
    context: Context,
    private val onServersChanged: (List<DiscoveredLanServer>) -> Unit,
    private val onScanFinished: (Int) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpvNova-lan-discovery").apply { isDaemon = true }
    }
    private val broadcastExecutor = Executors.newFixedThreadPool(BROADCAST_THREADS) { runnable ->
        Thread(runnable, "mpvNova-lan-broadcast").apply { isDaemon = true }
    }

    private val lock = Any()
    private val activeListeners = ArrayList<NsdManager.DiscoveryListener>()
    private var snapshotPostPending = false
    private val publishSnapshotRunnable = Runnable {
        val snapshot = synchronized(lock) {
            snapshotPostPending = false
            discovered.values.toList()
        }
        onServersChanged(snapshot)
    }
    private val activeServiceCallbacks = ArrayList<NsdManager.ServiceInfoCallback>()
    private val legacyResolveQueue = ArrayDeque<Pair<NsdServiceInfo, String>>()
    private var legacyResolveInFlight = false
    private var activeProbePool: ExecutorService? = null
    private val discovered = LinkedHashMap<String, DiscoveredLanServer>()
    private val scanGeneration = AtomicInteger(0)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var scanning = false
    private var stopTimeoutRunnable: Runnable? = null

    fun isScanning(): Boolean = synchronized(lock) { scanning }

    fun startScan(): Boolean {
        stopScan(notifyFinished = false)
        val gen = scanGeneration.incrementAndGet()
        synchronized(lock) {
            discovered.clear()
            scanning = true
        }
        acquireMulticastLock()
        startNsdDiscovery()
        startBroadcastDiscovery(gen)
        startSubnetSmbProbe(gen)
        scheduleAutoStop(gen)
        publishSnapshot()
        return true
    }

    fun stopScan(notifyFinished: Boolean = false) {
        scanGeneration.incrementAndGet()
        cancelAutoStop()
        val manager = nsdManager
        val count: Int
        val finalSnapshot: List<DiscoveredLanServer>?
        val listenersToStop: List<NsdManager.DiscoveryListener>
        val callbacksToStop: List<NsdManager.ServiceInfoCallback>
        val probePoolToStop: ExecutorService?
        synchronized(lock) {
            val wasScanning = scanning
            scanning = false
            snapshotPostPending = false
            count = if (wasScanning) discovered.size else -1
            finalSnapshot = if (notifyFinished && wasScanning) discovered.values.toList() else null
            listenersToStop = activeListeners.toList()
            activeListeners.clear()
            callbacksToStop = activeServiceCallbacks.toList()
            activeServiceCallbacks.clear()
            legacyResolveQueue.clear()
            legacyResolveInFlight = false
            probePoolToStop = activeProbePool
            activeProbePool = null
        }
        mainHandler.removeCallbacks(publishSnapshotRunnable)
        probePoolToStop?.shutdownNow()
        if (manager != null) {
            listenersToStop.forEach { listener ->
                try {
                    manager.stopServiceDiscovery(listener)
                } catch (e: IllegalArgumentException) {
                    Log.d(DISCOVERY_TAG, "NSD listener already stopped", e)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                unregisterApi34Callbacks(manager, callbacksToStop)
            }
        }
        releaseMulticastLock()
        if (notifyFinished && count >= 0) {
            mainHandler.post {
                finalSnapshot?.let(onServersChanged)
                onScanFinished(count)
            }
        }
    }

    fun release() {
        stopScan(notifyFinished = false)
        broadcastExecutor.shutdownNow()
        callbackExecutor.shutdownNow()
    }

    @Suppress("NewApi")
    private fun unregisterApi34Callbacks(
        manager: NsdManager,
        callbacks: List<NsdManager.ServiceInfoCallback>,
    ) {
        callbacks.forEach { cb ->
            try {
                manager.unregisterServiceInfoCallback(cb)
            } catch (e: IllegalArgumentException) {
                Log.d(DISCOVERY_TAG, "NSD callback already unregistered", e)
            }
        }
    }

    private fun startNsdDiscovery() {
        val manager = nsdManager ?: return
        listOf(SERVICE_SMB, SERVICE_WEBDAV, SERVICE_WEBDAVS, SERVICE_FTP, SERVICE_SFTP, SERVICE_NFS)
            .forEach { serviceType ->
            val listener = createDiscoveryListener(serviceType)
            try {
                manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                synchronized(lock) { activeListeners.add(listener) }
            } catch (e: IllegalArgumentException) {
                Log.w(DISCOVERY_TAG, "Failed starting NSD discovery for $serviceType", e)
            } catch (e: SecurityException) {
                Log.w(DISCOVERY_TAG, "Permission denied starting NSD discovery for $serviceType", e)
            }
        }
    }

    private fun startBroadcastDiscovery(gen: Int) {
        val isActive = { scanning && scanGeneration.get() == gen }
        broadcastExecutor.execute {
            if (!isActive()) return@execute
            LanBroadcastDiscovery.discoverDlnaServers(isActive) { entry ->
                recordDiscoveredEntry(entry, gen)
            }
        }
        broadcastExecutor.execute {
            if (!isActive()) return@execute
            LanBroadcastDiscovery.discoverJellyfinServers(isActive) { entry ->
                recordDiscoveredEntry(entry, gen)
            }
        }
    }

    private fun recordDiscoveredEntry(entry: DiscoveredLanServer, gen: Int) {
        synchronized(lock) {
            if (!scanning || scanGeneration.get() != gen) return
            val existing = discovered[entry.stableKey]
            if (existing == null || existing.serviceName == existing.host) {
                discovered[entry.stableKey] = entry
            }
        }
        publishSnapshot()
    }

    private fun startSubnetSmbProbe(gen: Int) {
        broadcastExecutor.execute {
            if (scanGeneration.get() != gen) return@execute
            val localIps = findLocalPrivateIpv4Addresses()
            if (localIps.isEmpty() || scanGeneration.get() != gen) return@execute
            val pool = Executors.newFixedThreadPool(PROBE_THREADS) { runnable ->
                Thread(
                    {
                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                        runnable.run()
                    },
                    "mpvNova-smb-probe",
                ).apply { isDaemon = true }
            }
            val accepted = synchronized(lock) {
                if (scanning && scanGeneration.get() == gen) {
                    activeProbePool = pool
                    true
                } else {
                    false
                }
            }
            if (!accepted) {
                pool.shutdownNow()
                return@execute
            }
            try {
                localIps.forEach { localBytes ->
                    val prefix = "${localBytes[0].toInt() and BYTE_MASK}." +
                        "${localBytes[1].toInt() and BYTE_MASK}." +
                        "${localBytes[2].toInt() and BYTE_MASK}."
                    val selfLastOctet = localBytes[IPV4_BYTES - 1].toInt() and BYTE_MASK
                    for (hostOctet in 1..MAX_SUBNET_HOST) {
                        if (hostOctet == selfLastOctet) continue
                        val candidateIp = "$prefix$hostOctet"
                        pool.execute {
                            if (scanGeneration.get() == gen) {
                                probeSmbHost(candidateIp, gen)
                            }
                        }
                    }
                }
            } finally {
                pool.shutdown()
            }
        }
    }

    private fun probeSmbHost(ip: String, gen: Int) {
        val reachable = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, SMB_PORT), PROBE_TIMEOUT_MS)
                true
            }
        } catch (_: IOException) {
            false
        }
        if (!reachable || scanGeneration.get() != gen) return
        // Emit immediately using IP instead of blocking on reverse-DNS PTR timeouts;
        // mDNS discovery upgrades the display name automatically when available.
        recordResolved(ip, SERVICE_SMB, ip, SMB_PORT, gen)
    }

    private fun findLocalPrivateIpv4Addresses(): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()
        } catch (e: SocketException) {
            Log.d(DISCOVERY_TAG, "Failed enumerating network interfaces", e)
            return result
        } ?: return result
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            val usable = runCatching { nif.isUp && !nif.isLoopback && !nif.isVirtual }.getOrDefault(false)
            if (!usable) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && addr.isSiteLocalAddress) {
                    val bytes = addr.address
                    if (bytes.size == IPV4_BYTES) result.add(bytes)
                }
            }
        }
        return result
    }

    private fun scheduleAutoStop(gen: Int) {
        val runnable = Runnable {
            if (scanGeneration.get() == gen) {
                stopScan(notifyFinished = true)
            }
        }
        stopTimeoutRunnable = runnable
        mainHandler.postDelayed(runnable, SCAN_TIMEOUT_MS)
    }

    private fun cancelAutoStop() {
        stopTimeoutRunnable?.let(mainHandler::removeCallbacks)
        stopTimeoutRunnable = null
    }

    private fun createDiscoveryListener(serviceType: String): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolveDiscoveredService(serviceInfo, serviceType, scanGeneration.get())
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(DISCOVERY_TAG, "NSD start failed for $serviceType (code=$errorCode)")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.d(DISCOVERY_TAG, "NSD stop failed for $serviceType (code=$errorCode)")
            }
        }

    private fun resolveDiscoveredService(serviceInfo: NsdServiceInfo, serviceType: String, gen: Int) {
        val manager = nsdManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resolveServiceApi34(manager, serviceInfo, serviceType, gen)
        } else {
            resolveServiceLegacy(manager, serviceInfo, serviceType, gen)
        }
    }

    @Suppress("NewApi")
    private fun resolveServiceApi34(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        serviceType: String,
        gen: Int,
    ) {
        var callbackRef: NsdManager.ServiceInfoCallback? = null
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                callbackRef?.let { cb -> synchronized(lock) { activeServiceCallbacks.remove(cb) } }
            }

            override fun onServiceUpdated(updated: NsdServiceInfo) {
                val hostAddr = updated.hostAddresses.firstOrNull { it is Inet4Address }
                    ?: updated.hostAddresses.firstOrNull { !it.isLinkLocalAddress }
                    ?: updated.hostAddresses.firstOrNull()
                val host = hostAddr?.hostAddress?.substringBefore('%') ?: return
                recordResolved(updated.serviceName, serviceType, host, updated.port, gen)
                callbackRef?.let { cb ->
                    synchronized(lock) { activeServiceCallbacks.remove(cb) }
                    try {
                        manager.unregisterServiceInfoCallback(cb)
                    } catch (e: IllegalArgumentException) {
                        Log.d(DISCOVERY_TAG, "NSD callback already unregistered", e)
                    }
                }
            }

            override fun onServiceLost() = Unit

            override fun onServiceInfoCallbackUnregistered() {
                callbackRef?.let { cb -> synchronized(lock) { activeServiceCallbacks.remove(cb) } }
            }
        }
        callbackRef = callback
        val registered = synchronized(lock) {
            if (!scanning || scanGeneration.get() != gen) {
                false
            } else {
                activeServiceCallbacks.add(callback)
                true
            }
        }
        if (!registered) return
        try {
            manager.registerServiceInfoCallback(serviceInfo, callbackExecutor, callback)
        } catch (e: IllegalArgumentException) {
            synchronized(lock) { activeServiceCallbacks.remove(callback) }
            Log.d(DISCOVERY_TAG, "Failed registering NSD callback", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveServiceLegacy(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        serviceType: String,
        gen: Int,
    ) {
        val shouldStart = synchronized(lock) {
            if (!scanning || scanGeneration.get() != gen) return
            legacyResolveQueue.addLast(serviceInfo to serviceType)
            if (legacyResolveInFlight) {
                false
            } else {
                legacyResolveInFlight = true
                true
            }
        }
        if (shouldStart) {
            pumpLegacyResolveQueue(manager, gen)
        }
    }

    @Suppress("DEPRECATION")
    private fun pumpLegacyResolveQueue(manager: NsdManager, gen: Int) {
        val next = synchronized(lock) {
            if (!scanning || scanGeneration.get() != gen || legacyResolveQueue.isEmpty()) {
                legacyResolveInFlight = false
                null
            } else {
                legacyResolveQueue.removeFirst()
            }
        } ?: return
        val (serviceInfo, serviceType) = next
        try {
            manager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        Log.d(DISCOVERY_TAG, "NSD resolve failed ($errorCode)")
                        pumpLegacyResolveQueue(manager, gen)
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val host = resolved.host?.hostAddress?.substringBefore('%')
                        if (!host.isNullOrBlank()) {
                            recordResolved(resolved.serviceName, serviceType, host, resolved.port, gen)
                        }
                        pumpLegacyResolveQueue(manager, gen)
                    }
                },
            )
        } catch (e: IllegalArgumentException) {
            Log.d(DISCOVERY_TAG, "NSD legacy resolve rejected", e)
            pumpLegacyResolveQueue(manager, gen)
        }
    }

    private fun recordResolved(serviceName: String, serviceType: String, host: String, port: Int, gen: Int) {
        if (host.isBlank() || port <= 0) return
        val protocol = when (serviceType) {
            SERVICE_WEBDAV, SERVICE_WEBDAVS -> NetworkProtocol.WEBDAV
            SERVICE_FTP -> NetworkProtocol.FTP
            SERVICE_SFTP -> NetworkProtocol.SFTP
            SERVICE_NFS -> NetworkProtocol.NFS
            else -> NetworkProtocol.SMB
        }
        val entry = DiscoveredLanServer(
            serviceName = serviceName.trim().ifEmpty { host },
            protocol = protocol,
            host = host,
            port = port,
            useHttps = serviceType == SERVICE_WEBDAVS,
        )
        synchronized(lock) {
            if (!scanning || scanGeneration.get() != gen) return
            val existing = discovered[entry.stableKey]
            // Prefer mDNS service name over raw IP if both NSD and port-445 probe find the same host.
            if (existing == null || existing.serviceName == existing.host) {
                discovered[entry.stableKey] = entry
            }
        }
        publishSnapshot()
    }

    private fun publishSnapshot() {
        val shouldPost = synchronized(lock) {
            if (snapshotPostPending) {
                false
            } else {
                snapshotPostPending = true
                true
            }
        }
        if (shouldPost) {
            mainHandler.postDelayed(publishSnapshotRunnable, SNAPSHOT_COALESCE_MS)
        }
    }

    private fun acquireMulticastLock() {
        val manager = wifiManager ?: return
        try {
            val lockObj = manager.createMulticastLock("mpvNova-lan-scan").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lockObj
        } catch (e: SecurityException) {
            Log.d(DISCOVERY_TAG, "MulticastLock unavailable", e)
        }
    }

    private fun releaseMulticastLock() {
        val lockObj = multicastLock ?: return
        multicastLock = null
        try {
            if (lockObj.isHeld) lockObj.release()
        } catch (e: IllegalStateException) {
            Log.d(DISCOVERY_TAG, "Failed releasing MulticastLock", e)
        } catch (e: SecurityException) {
            Log.d(DISCOVERY_TAG, "Failed releasing MulticastLock", e)
        }
    }
}
