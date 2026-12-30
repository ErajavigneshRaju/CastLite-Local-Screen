package com.example.network

import android.os.Build
import android.util.Log
import com.example.model.DiscoveredHost
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight UDP broadcast discovery so a CastLocal TV receiver APK automatically
 * finds mirroring phones on the same Wi-Fi or mobile hotspot without typing an IP.
 *
 * Security note: Only advertises device name, port, resolution, and whether a PIN is
 * required. Never transmits the Access PIN over unencrypted UDP broadcast.
 */
object DiscoveryBeacon {
    const val DISCOVERY_PORT = 45454
    private const val PROTOCOL_PREFIX = "CASTLOCAL|1"
    private const val TAG = "DiscoveryBeacon"

    fun buildPayload(
        deviceName: String,
        httpPort: Int,
        resolutionLabel: String,
        pinRequired: Boolean = false
    ): String {
        val safeName = deviceName.replace("|", " ").trim().ifBlank { "Android Phone" }
        val pinFlag = if (pinRequired) "1" else "0"
        return "$PROTOCOL_PREFIX|$safeName|$httpPort|$resolutionLabel|$pinFlag"
    }

    fun parsePayload(raw: String, senderIp: String, nowMs: Long): DiscoveredHost? {
        val parts = raw.trim().split("|")
        if (parts.size < 5) return null
        if (parts[0] != "CASTLOCAL" || parts[1] != "1") return null
        val deviceName = parts[2].ifBlank { "Android Phone" }
        val port = parts[3].toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val resolution = parts[4].ifBlank { "720p" }
        val pinRequired = parts.getOrNull(5) == "1"
        return DiscoveredHost(
            ipAddress = senderIp,
            port = port,
            deviceName = deviceName,
            resolutionLabel = resolution,
            lastSeenMs = nowMs,
            pinRequired = pinRequired
        )
    }

    /** Periodically broadcasts sender availability while screen mirroring is active. */
    class Broadcaster {
        private val running = AtomicBoolean(false)
        private var scheduler: ScheduledExecutorService? = null
        private var socket: DatagramSocket? = null

        fun start(
            httpPort: Int,
            resolutionProvider: () -> String,
            pinRequiredProvider: () -> Boolean
        ) {
            if (!running.compareAndSet(false, true)) return
            val deviceName = buildString {
                val mfg = Build.MANUFACTURER.orEmpty().trim()
                val model = Build.MODEL.orEmpty().trim()
                if (model.startsWith(mfg, ignoreCase = true)) {
                    append(model)
                } else {
                    append(mfg).append(' ').append(model)
                }
            }.trim().replaceFirstChar { it.uppercase() }

            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    reuseAddress = true
                }
            } catch (e: SocketException) {
                Log.w(TAG, "Unable to open UDP broadcast socket", e)
                running.set(false)
                return
            }

            scheduler = Executors.newSingleThreadScheduledExecutor().also { exec ->
                exec.scheduleAtFixedRate({
                    if (!running.get()) return@scheduleAtFixedRate
                    val sock = socket ?: return@scheduleAtFixedRate
                    val payload = buildPayload(
                        deviceName = deviceName,
                        httpPort = httpPort,
                        resolutionLabel = resolutionProvider(),
                        pinRequired = pinRequiredProvider()
                    )
                    val bytes = payload.toByteArray(Charsets.UTF_8)
                    val targets = NetworkUtils.getBroadcastAddresses()
                    for (addr in targets) {
                        try {
                            val packet = DatagramPacket(bytes, bytes.size, addr, DISCOVERY_PORT)
                            sock.send(packet)
                        } catch (_: Exception) {
                            // Best-effort beacon on each LAN interface.
                        }
                    }
                }, 0L, 2L, TimeUnit.SECONDS)
            }
        }

        fun stop() {
            if (!running.compareAndSet(true, false)) return
            scheduler?.shutdownNow()
            scheduler = null
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
        }
    }

    /** Listens for broadcasting CastLocal sender phones on the local network. */
    class Listener(private val onHostDiscovered: (DiscoveredHost) -> Unit) {
        private val running = AtomicBoolean(false)
        private var socket: DatagramSocket? = null
        private var thread: Thread? = null

        fun start() {
            if (!running.compareAndSet(false, true)) return
            thread = Thread {
                try {
                    val sock = DatagramSocket(null).apply {
                        reuseAddress = true
                        broadcast = true
                        bind(InetSocketAddress(DISCOVERY_PORT))
                        soTimeout = 1500
                    }
                    socket = sock
                    val buffer = ByteArray(512)
                    while (running.get()) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            sock.receive(packet)
                            if (!NetworkUtils.isLocalPeer(packet.address)) continue
                            val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val senderIp = packet.address?.hostAddress ?: continue
                            val host = parsePayload(msg, senderIp, System.currentTimeMillis())
                            if (host != null) {
                                onHostDiscovered(host)
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            // Loop to re-check running flag.
                        } catch (_: SocketException) {
                            break
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "UDP discovery listener exited", e)
                } finally {
                    stop()
                }
            }.apply {
                isDaemon = true
                name = "CastLocalDiscoveryListener"
                start()
            }
        }

        fun stop() {
            if (!running.compareAndSet(true, false)) return
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
            thread = null
        }
    }
}
