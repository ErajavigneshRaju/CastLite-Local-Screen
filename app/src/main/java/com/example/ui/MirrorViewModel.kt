package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.model.DiscoveredHost
import com.example.model.DiscoveredTv
import com.example.model.FpsPreset
import com.example.model.IncomingMirrorInvite
import com.example.model.LocalNetworkInfo
import com.example.model.MirrorState
import com.example.model.NetworkKind
import com.example.model.QualityPreset
import com.example.model.ResolutionPreset
import com.example.network.DiscoveryBeacon
import com.example.network.MjpegServer
import com.example.network.NetworkUtils
import com.example.network.TvDiscoveryScanner
import com.example.network.TvInviteChannel
import com.example.service.CastStateHolder
import com.example.service.ScreenCastService
import com.example.util.QrCodeGenerator
import com.example.util.StreamPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates My Cast Local's scan-first flow:
 *  1. Quick-scans nearby smart TVs via Companion UDP, NSD (Google Cast / Android TV), and SSDP/UPnP
 *  2. Tracks selected TV and automatically sends a direct invite to companion TV Receivers on start
 *  3. Manages PIN security, offline QR generation, stream tuning, and TV Receiver Mode advertising
 */
class MirrorViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = StreamPreferences(application)

    val mirrorState: StateFlow<MirrorState> = CastStateHolder.state

    private val _networkInfo = MutableStateFlow(
        LocalNetworkInfo(ipAddress = null, interfaceName = null, kind = NetworkKind.OFFLINE)
    )
    val networkInfo: StateFlow<LocalNetworkInfo> = _networkInfo.asStateFlow()

    private val _qrBitmap = MutableStateFlow<Bitmap?>(null)
    val qrBitmap: StateFlow<Bitmap?> = _qrBitmap.asStateFlow()

    private val _showQrDialog = MutableStateFlow(false)
    val showQrDialog: StateFlow<Boolean> = _showQrDialog.asStateFlow()

    // Nearby TV quick-scan state
    private val _nearbyTvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val nearbyTvs: StateFlow<List<DiscoveredTv>> = _nearbyTvs.asStateFlow()

    private val _isScanningTvs = MutableStateFlow(false)
    val isScanningTvs: StateFlow<Boolean> = _isScanningTvs.asStateFlow()

    private val _selectedTv = MutableStateFlow<DiscoveredTv?>(null)
    val selectedTv: StateFlow<DiscoveredTv?> = _selectedTv.asStateFlow()

    private val _showBrowserPanel = MutableStateFlow(false)
    val showBrowserPanel: StateFlow<Boolean> = _showBrowserPanel.asStateFlow()

    private val _pendingInviteFeedback = MutableStateFlow<String?>(null)
    val pendingInviteFeedback: StateFlow<String?> = _pendingInviteFeedback.asStateFlow()

    private val _hasNearbyWifiPermission = MutableStateFlow(false)
    val hasNearbyWifiPermission: StateFlow<Boolean> = _hasNearbyWifiPermission.asStateFlow()

    // TV Receiver Mode state
    private val _isTvReceiverMode = MutableStateFlow(false)
    val isTvReceiverMode: StateFlow<Boolean> = _isTvReceiverMode.asStateFlow()

    private val _discoveredHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = _discoveredHosts.asStateFlow()

    private val _activeReceiverUrl = MutableStateFlow<String?>(null)
    val activeReceiverUrl: StateFlow<String?> = _activeReceiverUrl.asStateFlow()

    private val _manualReceiverInput = MutableStateFlow(prefs.loadLastReceiverUrl())
    val manualReceiverInput: StateFlow<String> = _manualReceiverInput.asStateFlow()

    private val _incomingInvite = MutableStateFlow<IncomingMirrorInvite?>(null)
    val incomingInvite: StateFlow<IncomingMirrorInvite?> = _incomingInvite.asStateFlow()

    private var lastQrUrl: String = ""
    private var inviteSentForSession = false
    private val hostMap = LinkedHashMap<String, DiscoveredHost>()
    private var discoveryListener: DiscoveryBeacon.Listener? = null
    private var tvBroadcaster: TvInviteChannel.TvBroadcaster? = null
    private var inviteServer: TvInviteChannel.InviteServer? = null
    private var pruningJob: Job? = null

    private val tvScanner = TvDiscoveryScanner(application) { tvs ->
        _nearbyTvs.value = tvs
        val currentSel = _selectedTv.value
        if (currentSel != null) {
            tvs.firstOrNull {
                it.id == currentSel.id ||
                    (it.ipAddress.isNotBlank() && it.ipAddress == currentSel.ipAddress)
            }?.let { refreshed ->
                _selectedTv.value = refreshed
            }
        }
    }

    init {
        val savedRes = prefs.loadResolution()
        val savedFps = prefs.loadFps()
        val savedQuality = prefs.loadQuality()
        val savedRequirePin = prefs.loadRequirePin()
        if (!CastStateHolder.state.value.isRunning) {
            val initialPin = CastStateHolder.state.value.accessPin.ifBlank { MjpegServer.generatePin() }
            CastStateHolder.setSettings(
                resolution = savedRes,
                fpsCap = savedFps,
                jpegQuality = savedQuality,
                requirePin = savedRequirePin,
                accessPin = initialPin
            )
        }
        refreshNetwork()

        viewModelScope.launch {
            while (isActive) {
                delay(3_000L)
                refreshNetwork()
            }
        }

        // Regenerate QR code locally and dispatch Quick-Connect invite once server binds.
        viewModelScope.launch {
            mirrorState.collect { state ->
                val url = buildShareUrl(state, _networkInfo.value)
                if (url != lastQrUrl) {
                    lastQrUrl = url
                    val bmp = if (url.isNotBlank()) {
                        withContext(Dispatchers.Default) {
                            QrCodeGenerator.generate(url, sizePx = 560)
                        }
                    } else null
                    _qrBitmap.value = bmp
                }

                if (!state.isRunning) {
                    inviteSentForSession = false
                } else if (!inviteSentForSession &&
                    state.status is com.example.model.CastStatus.WaitingForViewer
                ) {
                    val tv = _selectedTv.value
                    if (tv != null && tv.supportsQuickInvite) {
                        inviteSentForSession = true
                        sendInviteToSelectedTv(tv, state)
                    }
                }
            }
        }
    }

    private fun sendInviteToSelectedTv(tv: DiscoveredTv, state: MirrorState) {
        viewModelScope.launch(Dispatchers.IO) {
            val pinToSend = if (state.requirePin) state.accessPin else ""
            val ok = TvInviteChannel.sendInvite(
                targetIp = tv.ipAddress,
                targetPort = tv.invitePort,
                httpPort = state.port,
                pin = pinToSend
            )
            if (ok) {
                _pendingInviteFeedback.value = tv.name
            }
        }
    }

    fun consumeInviteFeedback() {
        _pendingInviteFeedback.value = null
    }

    fun refreshNearbyPermission() {
        _hasNearbyWifiPermission.value = tvScanner.hasNearbyWifiPermission()
    }

    fun startTvScan() {
        refreshNearbyPermission()
        if (_isScanningTvs.value) {
            tvScanner.stop()
            _isScanningTvs.value = false
        }
        _isScanningTvs.value = true
        tvScanner.startScan(timeoutMs = 12_000L) {
            _isScanningTvs.value = false
        }
    }

    fun stopTvScan() {
        tvScanner.stop()
        _isScanningTvs.value = false
    }

    fun selectTv(tv: DiscoveredTv) {
        _selectedTv.value = tv
        _showBrowserPanel.value = false
    }

    fun clearSelectedTv() {
        _selectedTv.value = null
    }

    fun setShowBrowserPanel(show: Boolean) {
        _showBrowserPanel.value = show
    }

    private fun buildShareUrl(state: MirrorState, network: LocalNetworkInfo): String {
        val base = state.streamUrl.ifBlank {
            if (network.isAvailable) "http://${network.ipAddress}:${state.port}" else ""
        }
        if (base.isBlank()) return ""
        return if (state.requirePin && state.accessPin.isNotBlank()) {
            "$base/?pin=${state.accessPin}"
        } else {
            base
        }
    }

    fun refreshNetwork() {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                NetworkUtils.getActiveLocalNetwork()
            }
            _networkInfo.value = info
            CastStateHolder.updateNetwork(info.ipAddress)
            val shareUrl = buildShareUrl(mirrorState.value, info)
            if (shareUrl != lastQrUrl) {
                lastQrUrl = shareUrl
                _qrBitmap.value = if (shareUrl.isNotBlank()) {
                    withContext(Dispatchers.Default) { QrCodeGenerator.generate(shareUrl, 560) }
                } else null
            }
        }
    }

    fun setResolution(preset: ResolutionPreset) {
        prefs.saveResolution(preset)
        CastStateHolder.setSettings(resolution = preset)
        ScreenCastService.updateSettings(getApplication(), resolution = preset)
    }

    fun setFps(preset: FpsPreset) {
        prefs.saveFps(preset)
        CastStateHolder.setSettings(fpsCap = preset)
        ScreenCastService.updateSettings(getApplication(), fpsCap = preset)
    }

    fun setQuality(preset: QualityPreset) {
        prefs.saveQuality(preset)
        CastStateHolder.setSettings(jpegQuality = preset)
        ScreenCastService.updateSettings(getApplication(), quality = preset)
    }

    fun setRequirePin(requirePin: Boolean) {
        prefs.saveRequirePin(requirePin)
        val pin = mirrorState.value.accessPin.ifBlank { MjpegServer.generatePin() }
        CastStateHolder.setSettings(requirePin = requirePin, accessPin = pin)
        ScreenCastService.updateSettings(
            getApplication(),
            requirePin = requirePin,
            accessPin = if (requirePin) pin else null
        )
    }

    fun regeneratePin() {
        val newPin = MjpegServer.generatePin()
        CastStateHolder.setSettings(accessPin = newPin)
        ScreenCastService.updateSettings(
            getApplication(),
            requirePin = mirrorState.value.requirePin,
            accessPin = newPin
        )
    }

    fun stopMirroring() {
        ScreenCastService.stop(getApplication())
    }

    fun setShowQrDialog(show: Boolean) {
        _showQrDialog.value = show
    }

    fun openTvReceiverMode() {
        if (_isTvReceiverMode.value) return
        stopTvScan()
        _isTvReceiverMode.value = true
        startReceiverServices()
    }

    fun closeTvReceiverMode() {
        _activeReceiverUrl.value = null
        _incomingInvite.value = null
        _isTvReceiverMode.value = false
        stopReceiverServices()
    }

    fun acceptIncomingInvite() {
        val invite = _incomingInvite.value ?: return
        _incomingInvite.value = null
        prefs.saveLastReceiverUrl(invite.baseUrl)
        _manualReceiverInput.value = invite.baseUrl
        _activeReceiverUrl.value = invite.streamUrl
    }

    fun declineIncomingInvite() {
        _incomingInvite.value = null
    }

    fun updateManualReceiverInput(value: String) {
        _manualReceiverInput.value = value
    }

    fun connectToHost(host: DiscoveredHost, pin: String = "") {
        prefs.saveLastReceiverUrl(host.baseUrl)
        _manualReceiverInput.value = host.baseUrl
        _activeReceiverUrl.value = if (pin.isNotBlank()) {
            NetworkUtils.appendPinToUrl(host.streamUrl, pin)
        } else {
            host.streamUrl
        }
    }

    fun connectToManualAddress(): Boolean {
        val raw = _manualReceiverInput.value
        val normalized = NetworkUtils.normalizeStreamUrl(raw) ?: return false
        prefs.saveLastReceiverUrl(raw.trim())
        _activeReceiverUrl.value = normalized
        return true
    }

    fun retryReceiverWithPin(pin: String) {
        val current = _activeReceiverUrl.value ?: return
        _activeReceiverUrl.value = NetworkUtils.appendPinToUrl(current, pin)
    }

    fun disconnectReceiverViewer() {
        _activeReceiverUrl.value = null
    }

    private fun startReceiverServices() {
        stopReceiverServices()

        // 1. Advertise this TV on UDP 45455 so nearby phones see it immediately in Quick Scan.
        tvBroadcaster = TvInviteChannel.TvBroadcaster().also { it.start() }

        // 2. Listen for direct phone Quick-Connect mirror invites on TCP 45456.
        inviteServer = TvInviteChannel.InviteServer { invite ->
            _incomingInvite.value = invite
        }.also { it.start() }

        // 3. Also listen for already-mirroring phones on UDP 45454.
        val listener = DiscoveryBeacon.Listener { host ->
            synchronized(hostMap) {
                hostMap[host.key] = host
                _discoveredHosts.value = hostMap.values.sortedByDescending { it.lastSeenMs }
            }
        }
        listener.start()
        discoveryListener = listener

        pruningJob = viewModelScope.launch {
            while (isActive) {
                delay(2_500L)
                val cutoff = System.currentTimeMillis() - 8_000L
                synchronized(hostMap) {
                    val removed = hostMap.entries.removeAll { it.value.lastSeenMs < cutoff }
                    if (removed) {
                        _discoveredHosts.value = hostMap.values.sortedByDescending { it.lastSeenMs }
                    }
                }
            }
        }
    }

    private fun stopReceiverServices() {
        pruningJob?.cancel()
        pruningJob = null
        discoveryListener?.stop()
        discoveryListener = null
        tvBroadcaster?.stop()
        tvBroadcaster = null
        inviteServer?.stop()
        inviteServer = null
        synchronized(hostMap) {
            hostMap.clear()
        }
        _discoveredHosts.value = emptyList()
    }

    override fun onCleared() {
        stopTvScan()
        stopReceiverServices()
        super.onCleared()
    }
}
