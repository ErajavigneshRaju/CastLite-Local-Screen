package com.example.model

/**
 * Target long-edge resolution preset for the captured VirtualDisplay.
 * Aspect ratio automatically follows the physical phone screen.
 */
enum class ResolutionPreset(
    val id: String,
    val label: String,
    val longEdgePx: Int
) {
    P480("480p", "480p", 854),
    P720("720p", "720p", 1280),
    P1080("1080p", "1080p", 1920);

    companion object {
        val DEFAULT = P720
        fun fromId(id: String?): ResolutionPreset =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Maximum frames encoded and broadcast per second. */
enum class FpsPreset(
    val fps: Int,
    val label: String
) {
    FPS_15(15, "15 fps"),
    FPS_24(24, "24 fps"),
    FPS_30(30, "30 fps");

    val minFrameIntervalMs: Long
        get() = (1000L / fps).coerceAtLeast(16L)

    companion object {
        val DEFAULT = FPS_30
        fun fromFps(fps: Int): FpsPreset =
            entries.firstOrNull { it.fps == fps } ?: DEFAULT
    }
}

/** JPEG compression quality preset (balances sharpness vs Wi-Fi latency). */
enum class QualityPreset(
    val percent: Int,
    val label: String
) {
    Q50(50, "50%"),
    Q70(70, "70%"),
    Q85(85, "85%");

    companion object {
        val DEFAULT = Q70
        fun fromPercent(percent: Int): QualityPreset =
            entries.firstOrNull { it.percent == percent } ?: DEFAULT
    }
}

/** Active local interface classification for display badges. */
enum class NetworkKind {
    WIFI,
    HOTSPOT,
    ETHERNET,
    LOCAL,
    OFFLINE
}

/** Resolved active LAN IPv4 address metadata. */
data class LocalNetworkInfo(
    val ipAddress: String?,
    val interfaceName: String?,
    val kind: NetworkKind
) {
    val isAvailable: Boolean get() = !ipAddress.isNullOrBlank()
    val displayUrl: String get() = if (isAvailable) "http://$ipAddress" else ""
}

/** Discovery protocol identifying how a nearby TV was found on the local network. */
enum class TvProtocol(val priority: Int) {
    COMPANION_TV(1),   // My Cast Local TV Receiver (supports one-tap Quick Connect invite)
    GOOGLE_CAST(2),    // Google TV / Chromecast / Sony Bravia Cast (_googlecast._tcp.)
    ANDROID_TV(3),     // Android TV Remote (_androidtvremote2._tcp.)
    MIRACAST(4),       // Wi-Fi Direct / Miracast TV discovered via WifiP2pManager
    SSDP_DIAL(5),      // Smart TV advertising DIAL / DLNA MediaRenderer over UPnP SSDP
    LAN_PROBE(6)       // Smart TV found via fast local subnet port scan (e.g., 8008, 52323, 8060, 7236)
}

/** Real nearby TV discovered on the same local Wi-Fi network, mobile hotspot, or Wi-Fi Direct. */
data class DiscoveredTv(
    val id: String,
    val name: String,
    val ipAddress: String,
    val manufacturer: String = "",
    val protocol: TvProtocol,
    val invitePort: Int = 0,
    val deviceAddress: String = "",
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val supportsQuickInvite: Boolean
        get() = protocol == TvProtocol.COMPANION_TV && invitePort in 1..65535

    val isWirelessDisplay: Boolean
        get() = protocol == TvProtocol.MIRACAST ||
            protocol == TvProtocol.GOOGLE_CAST ||
            protocol == TvProtocol.ANDROID_TV
}

/** Direct local mirror request received by a companion TV Receiver (requires user approval). */
data class IncomingMirrorInvite(
    val senderName: String,
    val senderIp: String,
    val httpPort: Int,
    val pin: String
) {
    val baseUrl: String get() = "http://$senderIp:$httpPort"
    val streamUrl: String
        get() = if (pin.isNotBlank()) "$baseUrl/stream.mjpg?pin=$pin" else "$baseUrl/stream.mjpg"
}

/** Sealed lifecycle state of the embedded screen mirroring pipeline. */
sealed interface CastStatus {
    data object Stopped : CastStatus
    data object Starting : CastStatus
    data object WaitingForViewer : CastStatus
    data class Connected(val viewerCount: Int) : CastStatus
    data class Error(val message: String) : CastStatus
}

/** Snapshot of current mirroring settings and live telemetry shared across service and UI. */
data class MirrorState(
    val status: CastStatus = CastStatus.Stopped,
    val port: Int = DEFAULT_PORT,
    val usedFallbackPort: Boolean = false,
    val localIp: String? = null,
    val viewerCount: Int = 0,
    val currentFps: Int = 0,
    val lastFrameBytes: Int = 0,
    val resolution: ResolutionPreset = ResolutionPreset.DEFAULT,
    val fpsCap: FpsPreset = FpsPreset.DEFAULT,
    val jpegQuality: QualityPreset = QualityPreset.DEFAULT,
    val requirePin: Boolean = true,
    val accessPin: String = ""
) {
    val isRunning: Boolean
        get() = status is CastStatus.Starting ||
            status is CastStatus.WaitingForViewer ||
            status is CastStatus.Connected

    val streamUrl: String
        get() = if (!localIp.isNullOrBlank()) "http://$localIp:$port" else ""

    /** QR/share URL embeds the access PIN when enabled so scanning connects instantly. */
    val shareUrl: String
        get() = when {
            streamUrl.isBlank() -> ""
            requirePin && accessPin.isNotBlank() -> "$streamUrl/?pin=$accessPin"
            else -> streamUrl
        }

    companion object {
        const val DEFAULT_PORT = 8080
    }
}

/** Sender device discovered over UDP broadcast on the local Wi-Fi or hotspot. */
data class DiscoveredHost(
    val ipAddress: String,
    val port: Int,
    val deviceName: String,
    val resolutionLabel: String,
    val lastSeenMs: Long,
    val pinRequired: Boolean = false
) {
    val baseUrl: String get() = "http://$ipAddress:$port"
    val streamUrl: String get() = "$baseUrl/stream.mjpg"
    val key: String get() = "$ipAddress:$port"
}
