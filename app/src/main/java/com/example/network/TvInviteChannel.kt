package com.example.network

import android.os.Build
import android.util.Log
import com.example.model.DiscoveredTv
import com.example.model.IncomingMirrorInvite
import com.example.model.TvProtocol
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct LAN Quick-Connect channel for companion My Cast Local TV Receivers:
 *  - TV broadcasts its availability on UDP port 45455 (works even on mobile hotspots)
 *  - TV listens for direct mirror invites on TCP port 45456 (LAN peers only, user approves)
 *  - Sender phone sends an invite when user selects that TV and taps Start Mirroring
 */
object TvInviteChannel {
    const val TV_BEACON_PORT = 45455
    const val TV_INVITE_PORT = 45456
    private const val BEACON_PREFIX = "CASTLOCAL_TV|1"
    private const val INVITE_PREFIX = "CASTLOCAL_INVITE|1"
    private const val TAG = "TvInviteChannel"

    fun buildTvBeacon(tvName: String, invitePort: Int = TV_INVITE_PORT): String {
        val safeName = tvName.replace("|", " ").trim().ifBlank { "Android TV" }
        return "$BEACON_PREFIX|$safeName|$invitePort"
    }

    fun parseTvBeacon(raw: String, senderIp: String, nowMs: Long): DiscoveredTv? {
        val parts = raw.trim().split("|")
        if (parts.size < 4) return null
        if (parts[0] != "CASTLOCAL_TV" || parts[1] != "1") return null
        val tvName = parts[2].ifBlank { "Android TV" }
        val invitePort = parts[3].toIntOrNull() ?: return null
        if (invitePort !in 1..65535) return null
        return DiscoveredTv(
            id = "COMPANION:$senderIp",
            name = tvName,
            ipAddress = senderIp,
            manufacturer = "My Cast Local TV",
            protocol = TvProtocol.COMPANION_TV,
            invitePort = invitePort,
            lastSeenMs = nowMs
        )
    }

    fun buildInvitePayload(senderName: String, httpPort: Int, pin: String): String {
        val safeName = senderName.replace("|", " ").trim().ifBlank { "Android Phone" }
        val safePin = pin.filter(Char::isDigit).take(6)
        return "$INVITE_PREFIX|$safeName|$httpPort|$safePin"
    }

    fun parseInvitePayload(raw: String, senderIp: String): IncomingMirrorInvite? {
        val parts = raw.trim().split("|")
        if (parts.size < 4) return null
        if (parts[0] != "CASTLOCAL_INVITE" || parts[1] != "1") return null
        val senderName = parts[2].ifBlank { "Android Phone" }
        val httpPort = parts[3].toIntOrNull() ?: return null
        if (httpPort !in 1..65535) return null
        val pin = parts.getOrNull(4).orEmpty().filter(Char::isDigit).take(6)
        return IncomingMirrorInvite(
            senderName = senderName,
            senderIp = senderIp,
            httpPort = httpPort,
            pin = pin
        )
    }

    /** Sends a direct Quick-Connect mirror invite to a selected companion TV Receiver. */
    fun sendInvite(targetIp: String, targetPort: Int, httpPort: Int, pin: String): Boolean {
        if (!NetworkUtils.isPrivateOrLoopbackHost(targetIp)) return false
        val deviceName = buildDeviceLabel()
        val payload = buildInvitePayload(deviceName, httpPort, pin)
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(targetIp, targetPort), 2_500)
                sock.soTimeout = 2_000
                val out = sock.getOutputStream()
                out.write((payload + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Direct TV invite failed", e)
            false
        }
    }

    /** Broadcasts this TV Receiver's name on the local LAN so phones can Quick Scan it. */
    class TvBroadcaster {
        private val running = AtomicBoolean(false)
        private var scheduler: ScheduledExecutorService? = null
        private var socket: DatagramSocket? = null

        fun start(tvName: String = buildDeviceLabel(), invitePort: Int = TV_INVITE_PORT) {
            if (!running.compareAndSet(false, true)) return
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    reuseAddress = true
                }
            } catch (e: SocketException) {
                Log.w(TAG, "Unable to open TV beacon socket", e)
                running.set(false)
                return
            }

            scheduler = Executors.newSingleThreadScheduledExecutor().also { exec ->
                exec.scheduleAtFixedRate({
                    if (!running.get()) return@scheduleAtFixedRate
                    val sock = socket ?: return@scheduleAtFixedRate
                    val bytes = buildTvBeacon(tvName, invitePort).toByteArray(Charsets.UTF_8)
                    for (addr in NetworkUtils.getBroadcastAddresses()) {
                        try {
                            sock.send(DatagramPacket(bytes, bytes.size, addr, TV_BEACON_PORT))
                        } catch (_: Exception) {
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

    /** Listens for direct phone Quick-Connect mirror invites on TCP port 45456 (LAN peers only). */
    class InviteServer(private val onInviteReceived: (IncomingMirrorInvite) -> Unit) {
        private val running = AtomicBoolean(false)
        private var serverSocket: ServerSocket? = null
        private var thread: Thread? = null

        fun start(port: Int = TV_INVITE_PORT) {
            if (!running.compareAndSet(false, true)) return
            thread = Thread {
                try {
                    val server = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(port), 8)
                    }
                    serverSocket = server
                    while (running.get() && !server.isClosed) {
                        try {
                            val client = server.accept()
                            client.use { sock ->
                                if (!NetworkUtils.isLocalPeer(sock.inetAddress)) return@use
                                sock.soTimeout = 2_000
                                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                                val line = reader.readLine()?.take(256) ?: return@use
                                val senderIp = sock.inetAddress?.hostAddress ?: return@use
                                val invite = parseInvitePayload(line, senderIp)
                                if (invite != null) {
                                    onInviteReceived(invite)
                                }
                            }
                        } catch (_: SocketException) {
                            break
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "InviteServer exited", e)
                } finally {
                    stop()
                }
            }.apply {
                isDaemon = true
                name = "MyCastLocalInviteServer"
                start()
            }
        }

        fun stop() {
            if (!running.compareAndSet(true, false)) return
            try {
                serverSocket?.close()
            } catch (_: Exception) {
            }
            serverSocket = null
            thread = null
        }
    }

    fun buildDeviceLabel(): String {
        val mfg = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val raw = if (model.startsWith(mfg, ignoreCase = true)) model else "$mfg $model"
        return raw.trim().replaceFirstChar { it.uppercase() }.ifBlank { "Android Device" }
    }
}
