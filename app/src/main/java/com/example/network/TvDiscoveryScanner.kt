package com.example.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.model.DiscoveredTv
import com.example.model.TvProtocol
import java.io.BufferedInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Multi-engine real nearby TV scanner (zero external SDKs, zero placeholder TVs):
 *  1. My Cast Local TV Receiver UDP beacon (port 45455)
 *  2. Android NSD (mDNS) with a STRICT SERIAL resolve queue (fixes FAILURE_ALREADY_ACTIVE
 *     on Android 6.0.1 through Android 16) for Google Cast & Android TV
 *  3. Multi-burst SSDP/UPnP M-SEARCH (239.255.255.250:1900) bound to active Wi-Fi interface
 *  4. Fast parallel /24 local subnet TCP probe for smart TV ports (works even when routers
 *     or hotspots block UDP multicast!)
 *  5. Wi-Fi Direct / Miracast peer scan (WifiP2pManager) so wireless-mirroring TVs appear
 *     just like Android's built-in Screen Cast / Smart View
 */
class TvDiscoveryScanner(
    private val context: Context,
    private val onTvListUpdated: (List<DiscoveredTv>) -> Unit
) {
    private val appContext = context.applicationContext
    private val isScanning = AtomicBoolean(false)
    private val tvsByKey = ConcurrentHashMap<String, DiscoveredTv>()
    private val fetchedLocations = ConcurrentHashMap.newKeySet<String>()

    private var executor = Executors.newCachedThreadPool()
    private var probeExecutor = Executors.newFixedThreadPool(24)

    private var multicastLock: WifiManager.MulticastLock? = null
    private var ssdpSocket: DatagramSocket? = null
    private var companionSocket: DatagramSocket? = null

    private val nsdManager: NsdManager? by lazy {
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }
    private val activeNsdListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private data class PendingResolve(val service: NsdServiceInfo, val protocol: TvProtocol, val retries: Int = 0)
    private val resolveQueue = ArrayDeque<PendingResolve>()
    private val resolveInFlight = AtomicBoolean(false)

    // Wi-Fi Direct / Miracast
    private var p2pManager: WifiP2pManager? = null
    private var p2pChannel: WifiP2pManager.Channel? = null
    private var p2pReceiver: BroadcastReceiver? = null
    private var p2pReceiverRegistered = false

    fun hasNearbyWifiPermission(): Boolean {
        val perm = requiredWifiDirectPermission() ?: return true
        return ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun startScan(timeoutMs: Long = 12_000L, onFinished: () -> Unit = {}) {
        stop()
        tvsByKey.clear()
        fetchedLocations.clear()
        synchronized(resolveQueue) { resolveQueue.clear() }
        resolveInFlight.set(false)
        onTvListUpdated(emptyList())

        if (!isScanning.compareAndSet(false, true)) return
        executor = Executors.newCachedThreadPool()
        probeExecutor = Executors.newFixedThreadPool(24)

        acquireMulticastLock()
        startCompanionBeaconListener()
        startNsdDiscovery("_googlecast._tcp.", TvProtocol.GOOGLE_CAST)
        startNsdDiscovery("_androidtvremote2._tcp.", TvProtocol.ANDROID_TV)
        startNsdDiscovery("_amzn-wplay._tcp.", TvProtocol.ANDROID_TV)
        startSsdpSearch(timeoutMs)
        startFastSubnetProbe()
        startWifiDirectDiscovery()

        executor.execute {
            try {
                Thread.sleep(timeoutMs)
            } catch (_: InterruptedException) {
            } finally {
                if (isScanning.get()) {
                    stop()
                    onFinished()
                }
            }
        }
    }

    fun stop() {
        if (!isScanning.compareAndSet(true, false)) return

        try {
            ssdpSocket?.close()
        } catch (_: Exception) {
        }
        ssdpSocket = null

        try {
            companionSocket?.close()
        } catch (_: Exception) {
        }
        companionSocket = null

        val manager = nsdManager
        synchronized(activeNsdListeners) {
            for (listener in activeNsdListeners) {
                try {
                    manager?.stopServiceDiscovery(listener)
                } catch (_: Exception) {
                }
            }
            activeNsdListeners.clear()
        }
        synchronized(resolveQueue) { resolveQueue.clear() }
        resolveInFlight.set(false)

        stopWifiDirectDiscovery()
        releaseMulticastLock()

        probeExecutor.shutdownNow()
        executor.shutdownNow()
    }

    private fun acquireMulticastLock() {
        try {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("MyCastLocalTvScan")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "MulticastLock unavailable", e)
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun recordTv(tv: DiscoveredTv) {
        val key = when {
            tv.ipAddress.isNotBlank() -> "ip:${tv.ipAddress}"
            tv.deviceAddress.isNotBlank() -> "p2p:${tv.deviceAddress.lowercase(Locale.ROOT)}"
            else -> tv.id
        }
        val existing = tvsByKey[key]
        val shouldReplace = when {
            existing == null -> true
            tv.protocol.priority < existing.protocol.priority -> true
            tv.protocol == existing.protocol && isBetterName(tv.name, existing.name) -> true
            else -> false
        }
        if (shouldReplace) {
            tvsByKey[key] = tv
            val sorted = tvsByKey.values.sortedWith(
                compareBy<DiscoveredTv> { it.protocol.priority }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
            onTvListUpdated(sorted)
        }
    }

    private fun isBetterName(candidate: String, current: String): Boolean {
        if (candidate.isBlank()) return false
        if (current.isBlank()) return true
        val currentGeneric = current.startsWith("Smart TV", ignoreCase = true) ||
            current.startsWith("Google Cast TV", ignoreCase = true) ||
            current.startsWith("Sony Bravia", ignoreCase = true) && current.contains('(')
        val candGeneric = candidate.startsWith("Smart TV", ignoreCase = true) ||
            candidate.startsWith("Google Cast TV", ignoreCase = true)
        if (currentGeneric && !candGeneric) return true
        return candidate.length > current.length && !candGeneric
    }

    // -------------------------------------------------------------------------
    // 1. Companion TV Receiver UDP beacon (port 45455)
    // -------------------------------------------------------------------------
    private fun startCompanionBeaconListener() {
        executor.execute {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(TvInviteChannel.TV_BEACON_PORT))
                    soTimeout = 1_000
                }
                companionSocket = sock
                val buf = ByteArray(512)
                while (isScanning.get()) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        if (!NetworkUtils.isLocalPeer(packet.address)) continue
                        val raw = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val ip = packet.address?.hostAddress ?: continue
                        val tv = TvInviteChannel.parseTvBeacon(raw, ip, System.currentTimeMillis())
                        if (tv != null) recordTv(tv)
                    } catch (_: SocketTimeoutException) {
                    }
                }
            } catch (e: Exception) {
                if (isScanning.get()) Log.w(TAG, "Companion TV listener error", e)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Android NSD (mDNS) with strict serial resolve queue
    // -------------------------------------------------------------------------
    private fun startNsdDiscovery(serviceType: String, protocol: TvProtocol) {
        val manager = nsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                try {
                    manager.stopServiceDiscovery(this)
                } catch (_: Exception) {
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!isScanning.get()) return
                enqueueResolve(PendingResolve(service, protocol))
            }
        }
        synchronized(activeNsdListeners) {
            activeNsdListeners.add(listener)
        }
        try {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "NSD start failed for $serviceType", e)
        }
    }

    private fun enqueueResolve(item: PendingResolve) {
        synchronized(resolveQueue) {
            if (resolveQueue.size < 40) {
                resolveQueue.addLast(item)
            }
        }
        drainNextResolve()
    }

    private fun drainNextResolve() {
        if (!isScanning.get()) return
        if (!resolveInFlight.compareAndSet(false, true)) return

        val next = synchronized(resolveQueue) {
            if (resolveQueue.isEmpty()) null else resolveQueue.removeFirst()
        }
        if (next == null) {
            resolveInFlight.set(false)
            return
        }

        val manager = nsdManager
        if (manager == null) {
            resolveInFlight.set(false)
            return
        }

        try {
            @Suppress("DEPRECATION")
            manager.resolveService(next.service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    resolveInFlight.set(false)
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && next.retries < 2 && isScanning.get()) {
                        executor.execute {
                            try {
                                Thread.sleep(180L)
                            } catch (_: InterruptedException) {
                            }
                            enqueueResolve(next.copy(retries = next.retries + 1))
                        }
                    } else {
                        drainNextResolve()
                    }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    try {
                        if (isScanning.get()) {
                            @Suppress("DEPRECATION")
                            val host = info.host
                            if (host is Inet4Address && NetworkUtils.isLocalPeer(host)) {
                                val ip = host.hostAddress.orEmpty()
                                if (ip.isNotBlank()) {
                                    val attrs = try {
                                        info.attributes
                                    } catch (_: Exception) {
                                        emptyMap()
                                    }
                                    val fn = attrs["fn"]?.toString(Charsets.UTF_8)?.trim()
                                    val md = attrs["md"]?.toString(Charsets.UTF_8)?.trim().orEmpty()
                                    val name = if (!fn.isNullOrBlank()) fn else cleanServiceName(info.serviceName)
                                    recordTv(
                                        DiscoveredTv(
                                            id = "${next.protocol}:$ip",
                                            name = name,
                                            ipAddress = ip,
                                            manufacturer = md,
                                            protocol = next.protocol
                                        )
                                    )
                                }
                            }
                        }
                    } finally {
                        resolveInFlight.set(false)
                        drainNextResolve()
                    }
                }
            })
        } catch (_: Exception) {
            resolveInFlight.set(false)
            drainNextResolve()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Multi-burst SSDP / UPnP M-SEARCH (239.255.255.250:1900)
    // -------------------------------------------------------------------------
    private fun startSsdpSearch(timeoutMs: Long) {
        executor.execute {
            try {
                val activeIp = NetworkUtils.getActiveLocalNetwork().ipAddress
                val bindAddr = if (!activeIp.isNullOrBlank()) {
                    try {
                        InetSocketAddress(InetAddress.getByName(activeIp), 0)
                    } catch (_: Exception) {
                        InetSocketAddress(0)
                    }
                } else {
                    InetSocketAddress(0)
                }

                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 900
                    bind(bindAddr)
                }
                ssdpSocket = sock

                val targets = listOf(
                    "urn:dial-multiscreen-org:service:dial:1",
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    "urn:schemas-upnp-org:service:AVTransport:1",
                    "ssdp:all"
                )
                val dests = mutableListOf<InetAddress>()
                dests.add(InetAddress.getByName(SSDP_ADDRESS))
                // Also try direct subnet broadcast for routers dropping multicast.
                NetworkUtils.getBroadcastAddresses().forEach { b ->
                    if (dests.none { it.hostAddress == b.hostAddress }) dests.add(b)
                }

                // Send 3 rapid discovery bursts to overcome UDP packet loss.
                executor.execute {
                    for (burst in 0 until 3) {
                        if (!isScanning.get()) break
                        for (st in targets) {
                            val payload = buildString {
                                append("M-SEARCH * HTTP/1.1\r\n")
                                append("HOST: ").append(SSDP_ADDRESS).append(':').append(SSDP_PORT).append("\r\n")
                                append("MAN: \"ssdp:discover\"\r\n")
                                append("MX: 2\r\n")
                                append("ST: ").append(st).append("\r\n\r\n")
                            }.toByteArray(Charsets.UTF_8)
                            for (dest in dests) {
                                if (!isScanning.get()) break
                                try {
                                    sock.send(DatagramPacket(payload, payload.size, dest, SSDP_PORT))
                                } catch (_: Exception) {
                                }
                            }
                        }
                        try {
                            Thread.sleep(900L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                val deadline = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(2048)
                while (isScanning.get() && System.currentTimeMillis() < deadline) {
                    try {
                        val response = DatagramPacket(buffer, buffer.size)
                        sock.receive(response)
                        val senderAddr = response.address ?: continue
                        if (senderAddr !is Inet4Address || !NetworkUtils.isLocalPeer(senderAddr)) continue
                        val ip = senderAddr.hostAddress ?: continue
                        if (ip == activeIp) continue

                        val text = String(response.data, 0, response.length, Charsets.UTF_8)
                        val headers = parseSsdpHeaders(text)
                        val stHeader = headers["st"].orEmpty().lowercase(Locale.ROOT)
                        val serverHeader = headers["server"].orEmpty().lowercase(Locale.ROOT)
                        val usnHeader = headers["usn"].orEmpty().lowercase(Locale.ROOT)
                        val location = headers["location"].orEmpty()

                        val isKnownTvType = stHeader.contains("dial") ||
                            stHeader.contains("mediarenderer") ||
                            stHeader.contains("avtransport") ||
                            stHeader.contains("renderingcontrol") ||
                            usnHeader.contains("mediarenderer") ||
                            usnHeader.contains("dial") ||
                            serverHeader.contains("sony") ||
                            serverHeader.contains("bravia") ||
                            serverHeader.contains("samsung") ||
                            serverHeader.contains("lg") ||
                            serverHeader.contains("webos") ||
                            serverHeader.contains("roku") ||
                            serverHeader.contains("chromecast") ||
                            serverHeader.contains("tizen") ||
                            serverHeader.contains("android")

                        if (!isKnownTvType) continue

                        // Show TV immediately from headers, then enrich friendly name from XML!
                        val quickLabel = guessTvNameFromHeaders(serverHeader, ip)
                        recordTv(
                            DiscoveredTv(
                                id = "SSDP:$ip",
                                name = quickLabel,
                                ipAddress = ip,
                                protocol = TvProtocol.SSDP_DIAL
                            )
                        )

                        if (location.isNotBlank() && fetchedLocations.add(location)) {
                            executor.execute {
                                val meta = fetchUpnpFriendlyName(location)
                                val name = meta?.first.orEmpty()
                                val mfg = meta?.second.orEmpty()
                                val combined = "$name $mfg".lowercase(Locale.ROOT)
                                if (combined.contains("router") || combined.contains("gateway") || combined.contains("modem")) {
                                    tvsByKey.remove("ip:$ip")
                                    return@execute
                                }
                                if (name.isNotBlank()) {
                                    recordTv(
                                        DiscoveredTv(
                                            id = "SSDP:$ip",
                                            name = name,
                                            ipAddress = ip,
                                            manufacturer = mfg,
                                            protocol = TvProtocol.SSDP_DIAL
                                        )
                                    )
                                }
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
            } catch (e: Exception) {
                if (isScanning.get()) Log.w(TAG, "SSDP scan error", e)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Fast /24 LAN TCP probe (works even when routers block UDP multicast!)
    // -------------------------------------------------------------------------
    private fun startFastSubnetProbe() {
        executor.execute {
            val myIp = NetworkUtils.getActiveLocalNetwork().ipAddress ?: return@execute
            val prefix = extractIpv4SubnetPrefix(myIp) ?: return@execute

            for (hostOctet in 1..254) {
                if (!isScanning.get()) break
                val targetIp = "$prefix.$hostOctet"
                if (targetIp == myIp) continue
                try {
                    probeExecutor.execute {
                        if (!isScanning.get()) return@execute
                        probeHostForSmartTv(targetIp)
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private fun probeHostForSmartTv(ip: String) {
        // Check well-known local TV ports with short connect timeouts.
        if (isTcpPortOpen(ip, 45456, 180)) {
            recordTv(
                DiscoveredTv(
                    id = "COMPANION:$ip",
                    name = "My Cast Local TV ($ip)",
                    ipAddress = ip,
                    manufacturer = "My Cast Local TV",
                    protocol = TvProtocol.COMPANION_TV,
                    invitePort = TvInviteChannel.TV_INVITE_PORT
                )
            )
            return
        }

        if (isTcpPortOpen(ip, 8008, 160)) {
            val desc = fetchUpnpFriendlyName("http://$ip:8008/ssdp/device-desc.xml")
            val name = desc?.first?.ifBlank { null } ?: "Google Cast TV ($ip)"
            val mfg = desc?.second.orEmpty()
            recordTv(
                DiscoveredTv(
                    id = "GOOGLE_CAST:$ip",
                    name = name,
                    ipAddress = ip,
                    manufacturer = mfg,
                    protocol = TvProtocol.GOOGLE_CAST
                )
            )
            return
        }

        if (isTcpPortOpen(ip, 52323, 140)) {
            val desc = fetchUpnpFriendlyName("http://$ip:52323/dmr.xml")
            val name = desc?.first?.ifBlank { null } ?: "Sony Bravia TV ($ip)"
            recordTv(
                DiscoveredTv(
                    id = "LAN:$ip",
                    name = name,
                    ipAddress = ip,
                    manufacturer = desc?.second.orEmpty().ifBlank { "Sony" },
                    protocol = TvProtocol.LAN_PROBE
                )
            )
            return
        }

        if (isTcpPortOpen(ip, 8060, 140)) {
            val desc = fetchUpnpFriendlyName("http://$ip:8060/query/device-info")
            val name = desc?.first?.ifBlank { null } ?: "Roku TV ($ip)"
            recordTv(
                DiscoveredTv(
                    id = "LAN:$ip",
                    name = name,
                    ipAddress = ip,
                    manufacturer = "Roku",
                    protocol = TvProtocol.LAN_PROBE
                )
            )
            return
        }

        if (isTcpPortOpen(ip, 7236, 120)) {
            recordTv(
                DiscoveredTv(
                    id = "LAN:$ip",
                    name = "Smart TV ($ip)",
                    ipAddress = ip,
                    manufacturer = "Wi-Fi Display",
                    protocol = TvProtocol.MIRACAST
                )
            )
            return
        }

        if (isTcpPortOpen(ip, 3000, 120)) {
            // Confirm LG webOS / smart TV port gently without false positives on dev servers.
            val serverHeader = probeHttpServerHeader("http://$ip:3000/")
            if (serverHeader.contains("lg", true) || serverHeader.contains("webos", true)) {
                recordTv(
                    DiscoveredTv(
                        id = "LAN:$ip",
                        name = "LG Smart TV ($ip)",
                        ipAddress = ip,
                        manufacturer = "LG",
                        protocol = TvProtocol.LAN_PROBE
                    )
                )
            }
        }
    }

    private fun isTcpPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun probeHttpServerHeader(urlStr: String): String {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 500
                readTimeout = 500
                requestMethod = "HEAD"
                instanceFollowRedirects = false
            }
            try {
                conn.getHeaderField("Server").orEmpty()
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            ""
        }
    }

    // -------------------------------------------------------------------------
    // 5. Wi-Fi Direct / Miracast peer discovery (WifiP2pManager)
    // -------------------------------------------------------------------------
    @SuppressLint("MissingPermission")
    private fun startWifiDirectDiscovery() {
        if (!hasNearbyWifiPermission()) return
        try {
            val manager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return
            val channel = manager.initialize(appContext, Looper.getMainLooper(), null) ?: return
            p2pManager = manager
            p2pChannel = channel

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (!isScanning.get()) return
                    if (intent?.action == WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION) {
                        requestWifiP2pPeers()
                    }
                }
            }
            p2pReceiver = receiver
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(receiver, filter)
            }
            p2pReceiverRegistered = true

            manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    requestWifiP2pPeers()
                }
                override fun onFailure(reason: Int) {
                    Log.w(TAG, "Wi-Fi Direct discoverPeers failed: $reason")
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Wi-Fi Direct unavailable", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestWifiP2pPeers() {
        if (!isScanning.get() || !hasNearbyWifiPermission()) return
        val manager = p2pManager ?: return
        val channel = p2pChannel ?: return
        try {
            manager.requestPeers(channel) { peers ->
                if (!isScanning.get() || peers == null) return@requestPeers
                for (device in peers.deviceList) {
                    val primaryType = device.primaryDeviceType.orEmpty()
                    val name = device.deviceName.orEmpty().trim()
                    val isDisplayLike = primaryType.startsWith("7-") || // Display category per Wi-Fi Alliance WPS spec
                        name.contains("tv", ignoreCase = true) ||
                        name.contains("bravia", ignoreCase = true) ||
                        name.contains("sony", ignoreCase = true) ||
                        name.contains("samsung", ignoreCase = true) ||
                        name.contains("lg", ignoreCase = true) ||
                        name.contains("cast", ignoreCase = true) ||
                        name.contains("display", ignoreCase = true) ||
                        name.contains("mirror", ignoreCase = true) ||
                        name.contains("roku", ignoreCase = true) ||
                        name.contains("fire", ignoreCase = true) ||
                        device.status == WifiP2pDevice.AVAILABLE
                    if (isDisplayLike && name.isNotBlank()) {
                        recordTv(
                            DiscoveredTv(
                                id = "P2P:${device.deviceAddress}",
                                name = name,
                                ipAddress = "",
                                manufacturer = if (primaryType.startsWith("7-")) "Miracast Display" else "Wi-Fi Direct",
                                protocol = TvProtocol.MIRACAST,
                                deviceAddress = device.deviceAddress.orEmpty()
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun stopWifiDirectDiscovery() {
        val manager = p2pManager
        val channel = p2pChannel
        try {
            if (manager != null && channel != null) {
                manager.stopPeerDiscovery(channel, null)
            }
        } catch (_: Exception) {
        }
        if (p2pReceiverRegistered && p2pReceiver != null) {
            try {
                appContext.unregisterReceiver(p2pReceiver)
            } catch (_: Exception) {
            }
        }
        p2pReceiverRegistered = false
        p2pReceiver = null
        p2pChannel = null
        p2pManager = null
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private fun fetchUpnpFriendlyName(locationUrl: String): Pair<String, String>? {
        return try {
            val url = URL(locationUrl)
            if (url.protocol != "http" && url.protocol != "https") return null
            if (!NetworkUtils.isPrivateOrLoopbackHost(url.host)) return null
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1_800
                readTimeout = 1_800
                instanceFollowRedirects = false
                useCaches = false
            }
            try {
                if (conn.responseCode !in 200..299) return null
                val input = BufferedInputStream(conn.inputStream, 8 * 1024)
                val out = ByteArray(MAX_XML_BYTES)
                var total = 0
                while (total < MAX_XML_BYTES) {
                    val read = input.read(out, total, MAX_XML_BYTES - total)
                    if (read == -1) break
                    total += read
                }
                val xml = String(out, 0, total, Charsets.UTF_8)
                val friendly = extractXmlTag(xml, "friendlyName")
                    .ifBlank { extractXmlTag(xml, "user-device-name") }
                    .ifBlank { extractXmlTag(xml, "model-name") }
                val manufacturer = extractXmlTag(xml, "manufacturer")
                    .ifBlank { extractXmlTag(xml, "vendor-name") }
                if (friendly.isBlank() && manufacturer.isBlank()) null
                else friendly to manufacturer
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "TvDiscoveryScanner"
        private const val SSDP_ADDRESS = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val MAX_XML_BYTES = 48 * 1024

        fun requiredWifiDirectPermission(): String? = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> Manifest.permission.NEARBY_WIFI_DEVICES
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> Manifest.permission.ACCESS_FINE_LOCATION
            else -> null
        }

        internal fun extractIpv4SubnetPrefix(ip: String): String? {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return null
            if (parts.any { it.toIntOrNull() !in 0..255 }) return null
            return "${parts[0]}.${parts[1]}.${parts[2]}"
        }

        internal fun guessTvNameFromHeaders(serverLower: String, ip: String): String = when {
            serverLower.contains("sony") || serverLower.contains("bravia") -> "Sony Bravia TV ($ip)"
            serverLower.contains("samsung") || serverLower.contains("tizen") -> "Samsung Smart TV ($ip)"
            serverLower.contains("lg") || serverLower.contains("webos") -> "LG Smart TV ($ip)"
            serverLower.contains("roku") -> "Roku TV ($ip)"
            serverLower.contains("chromecast") || serverLower.contains("eureka") -> "Google Cast TV ($ip)"
            else -> "Smart TV ($ip)"
        }

        internal fun parseSsdpHeaders(raw: String): Map<String, String> {
            val map = HashMap<String, String>()
            for (line in raw.split("\r\n", "\n")) {
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val key = line.substring(0, idx).trim().lowercase(Locale.ROOT)
                val value = line.substring(idx + 1).trim()
                map[key] = value
            }
            return map
        }

        internal fun extractXmlTag(xml: String, tagName: String): String {
            val regex = Regex("<$tagName[^>]*>([^<]{1,120})</$tagName>", RegexOption.IGNORE_CASE)
            return regex.find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }

        internal fun cleanServiceName(raw: String): String {
            val cleaned = raw.replace(Regex("-[0-9a-f]{16,}$", RegexOption.IGNORE_CASE), "")
                .replace("_", " ")
                .trim()
            return cleaned.ifBlank { "Smart TV" }
        }
    }
}
