package com.example.network

import com.example.model.LocalNetworkInfo
import com.example.model.NetworkKind
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.util.Locale

/**
 * Resolves the best local IPv4 address for LAN or phone-hotspot screen mirroring
 * and enforces strict local-network-only address validation.
 */
object NetworkUtils {

    data class Candidate(
        val interfaceName: String,
        val ipAddress: String,
        val kind: NetworkKind,
        val priority: Int
    )

    fun getActiveLocalNetwork(): LocalNetworkInfo {
        val candidates = collectIpv4Candidates()
        val best = candidates.minByOrNull { it.priority } ?: return LocalNetworkInfo(
            ipAddress = null,
            interfaceName = null,
            kind = NetworkKind.OFFLINE
        )
        return LocalNetworkInfo(
            ipAddress = best.ipAddress,
            interfaceName = best.interfaceName,
            kind = best.kind
        )
    }

    /** Returns broadcast addresses for all active Wi-Fi/hotspot IPv4 interfaces. */
    fun getBroadcastAddresses(): List<InetAddress> {
        val results = mutableSetOf<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase(Locale.ROOT)
                if (shouldIgnoreInterface(name)) continue
                for (addr in iface.interfaceAddresses) {
                    val ipv4 = addr.address as? Inet4Address ?: continue
                    if (ipv4.isLoopbackAddress) continue
                    val broadcast = addr.broadcast
                    if (broadcast is Inet4Address) {
                        results.add(broadcast)
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to global limited broadcast below.
        }
        try {
            results.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
            // Ignore.
        }
        return results.toList()
    }

    /** Returns true only for loopback, link-local, or private RFC1918 LAN peer addresses. */
    fun isLocalPeer(address: InetAddress?): Boolean {
        if (address == null) return false
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) {
            return true
        }
        val ip = address.hostAddress ?: return false
        return isPrivateIpv4(ip)
    }

    /** Returns true only for private LAN IPv4 literals or localhost (blocks public URLs). */
    fun isPrivateOrLoopbackHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val clean = host.trim().lowercase(Locale.ROOT)
        if (clean == "localhost" || clean == "127.0.0.1" || clean == "::1") return true
        return isPrivateIpv4(clean)
    }

    private fun collectIpv4Candidates(): List<Candidate> {
        val list = mutableListOf<Candidate>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val lowerName = iface.name.lowercase(Locale.ROOT)
                if (shouldIgnoreInterface(lowerName)) continue

                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val (kind, priority) = classifyInterface(lowerName, ip)
                        list.add(Candidate(iface.name, ip, kind, priority))
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return list
    }

    internal fun shouldIgnoreInterface(lowerName: String): Boolean {
        return lowerName.startsWith("lo") ||
            lowerName.startsWith("tun") ||
            lowerName.startsWith("tap") ||
            lowerName.startsWith("ppp") ||
            lowerName.startsWith("rmnet") ||
            lowerName.startsWith("ccmni") ||
            lowerName.startsWith("pdp") ||
            lowerName.startsWith("dummy") ||
            lowerName.startsWith("ipsec") ||
            lowerName.startsWith("v4-")
    }

    internal fun classifyInterface(lowerName: String, ip: String): Pair<NetworkKind, Int> {
        return when {
            lowerName.startsWith("swlan") ||
                lowerName.startsWith("ap") ||
                lowerName.startsWith("softap") ||
                lowerName.contains("hotspot") ||
                lowerName.startsWith("wlan1") -> NetworkKind.HOTSPOT to 1

            lowerName.startsWith("wlan0") || lowerName.startsWith("wlan") -> NetworkKind.WIFI to 2

            lowerName.startsWith("eth") || lowerName.startsWith("en") -> NetworkKind.ETHERNET to 3
            lowerName.startsWith("rndis") || lowerName.startsWith("usb") -> NetworkKind.HOTSPOT to 4

            isPrivateIpv4(ip) -> NetworkKind.LOCAL to 5
            else -> NetworkKind.LOCAL to 10
        }
    }

    internal fun isPrivateIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        val o0 = parts[0].toIntOrNull() ?: return false
        val o1 = parts[1].toIntOrNull() ?: return false
        val o2 = parts[2].toIntOrNull() ?: return false
        val o3 = parts[3].toIntOrNull() ?: return false
        if (o0 !in 0..255 || o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255) return false
        return o0 == 10 ||
            (o0 == 172 && o1 in 16..31) ||
            (o0 == 192 && o1 == 168) ||
            (o0 == 169 && o1 == 254)
    }

    /**
     * Normalizes a user-typed local sender address into "http://<local-ip>:<port>/stream.mjpg".
     * Rejects public internet hosts so TV Receiver Mode stays strictly on the local network.
     */
    fun normalizeStreamUrl(rawInput: String, defaultPort: Int = 8080): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
        return try {
            val uri = URI(withScheme)
            val host = uri.host ?: return null
            if (!isPrivateOrLoopbackHost(host)) return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "http"
            if (scheme != "http" && scheme != "https") return null
            val port = if (uri.port > 0) uri.port else defaultPort
            if (port !in 1..65535) return null
            val path = uri.path.orEmpty()
            val finalPath = if (path.isEmpty() || path == "/") "/stream.mjpg" else path
            val queryPin = extractQueryParam(uri.rawQuery, "pin")
            val querySuffix = if (!queryPin.isNullOrBlank()) "?pin=$queryPin" else ""
            "$scheme://$host:$port$finalPath$querySuffix"
        } catch (_: Exception) {
            null
        }
    }

    fun appendPinToUrl(url: String, pin: String): String {
        val cleanPin = pin.trim().filter { it.isDigit() }
        if (cleanPin.isEmpty()) return url
        return try {
            val uri = URI(url)
            val base = "${uri.scheme}://${uri.host}${if (uri.port > 0) ":${uri.port}" else ""}${uri.path.ifEmpty { "/stream.mjpg" }}"
            "$base?pin=$cleanPin"
        } catch (_: Exception) {
            if (url.contains('?')) "$url&pin=$cleanPin" else "$url?pin=$cleanPin"
        }
    }

    internal fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq)
            if (k == key) return pair.substring(eq + 1)
        }
        return null
    }
}
