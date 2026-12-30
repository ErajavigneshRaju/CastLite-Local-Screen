package com.example

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.network.MjpegServer
import com.example.network.TvDiscoveryScanner
import com.example.service.ScreenCastService
import com.example.ui.HomeScreen
import com.example.ui.MirrorViewModel
import com.example.ui.receiver.TvReceiverScreen
import com.example.ui.theme.CastLocalTheme
import kotlinx.coroutines.launch

/**
 * Single-activity entry point for My Cast Local.
 * Launches directly into Quick-Scan nearby TV discovery on phones and into
 * discoverable TV Receiver Mode on Sony/Android TVs.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MirrorViewModel by viewModels()
    private val snackbarHostState = SnackbarHostState()

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val state = viewModel.mirrorState.value
            val pin = state.accessPin.ifBlank { MjpegServer.generatePin() }
            ScreenCastService.start(
                context = this,
                resultCode = result.resultCode,
                resultData = data,
                resolution = state.resolution,
                fpsCap = state.fpsCap,
                quality = state.jpegQuality,
                requirePin = state.requirePin,
                accessPin = pin
            )
        } else {
            showMessage(getString(R.string.permission_denied_capture))
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            showMessage(getString(R.string.permission_denied_notif))
        }
        launchScreenCaptureConsent()
    }

    private val wifiDirectPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.refreshNearbyPermission()
        viewModel.startTvScan()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null && isRunningOnTelevision()) {
            viewModel.openTvReceiverMode()
        }

        setContent {
            CastLocalTheme {
                val mirrorState by viewModel.mirrorState.collectAsStateWithLifecycle()
                val networkInfo by viewModel.networkInfo.collectAsStateWithLifecycle()
                val qrBitmap by viewModel.qrBitmap.collectAsStateWithLifecycle()
                val showQrDialog by viewModel.showQrDialog.collectAsStateWithLifecycle()
                val nearbyTvs by viewModel.nearbyTvs.collectAsStateWithLifecycle()
                val isScanningTvs by viewModel.isScanningTvs.collectAsStateWithLifecycle()
                val selectedTv by viewModel.selectedTv.collectAsStateWithLifecycle()
                val showBrowserPanel by viewModel.showBrowserPanel.collectAsStateWithLifecycle()
                val inviteFeedbackTvName by viewModel.pendingInviteFeedback.collectAsStateWithLifecycle()
                val hasNearbyWifiPerm by viewModel.hasNearbyWifiPermission.collectAsStateWithLifecycle()

                val isTvMode by viewModel.isTvReceiverMode.collectAsStateWithLifecycle()
                val discoveredHosts by viewModel.discoveredHosts.collectAsStateWithLifecycle()
                val activeReceiverUrl by viewModel.activeReceiverUrl.collectAsStateWithLifecycle()
                val manualInput by viewModel.manualReceiverInput.collectAsStateWithLifecycle()
                val incomingInvite by viewModel.incomingInvite.collectAsStateWithLifecycle()

                val scope = rememberCoroutineScope()
                val hostState = remember { snackbarHostState }

                LaunchedEffect(Unit) {
                    viewModel.refreshNetwork()
                    viewModel.refreshNearbyPermission()
                    if (!isTvMode && !mirrorState.isRunning) {
                        viewModel.startTvScan()
                    }
                }

                LaunchedEffect(inviteFeedbackTvName) {
                    val tvName = inviteFeedbackTvName ?: return@LaunchedEffect
                    hostState.showSnackbar(getString(R.string.tv_invite_sent, tvName))
                    viewModel.consumeInviteFeedback()
                }

                if (isTvMode) {
                    TvReceiverScreen(
                        discoveredHosts = discoveredHosts,
                        manualInput = manualInput,
                        activeStreamUrl = activeReceiverUrl,
                        incomingInvite = incomingInvite,
                        onAcceptInvite = viewModel::acceptIncomingInvite,
                        onDeclineInvite = viewModel::declineIncomingInvite,
                        onManualInputChange = viewModel::updateManualReceiverInput,
                        onSelectHost = viewModel::connectToHost,
                        onConnectManual = viewModel::connectToManualAddress,
                        onSubmitPin = viewModel::retryReceiverWithPin,
                        onDisconnectStream = viewModel::disconnectReceiverViewer,
                        onExitReceiverMode = viewModel::closeTvReceiverMode
                    )
                } else {
                    HomeScreen(
                        mirrorState = mirrorState,
                        networkInfo = networkInfo,
                        nearbyTvs = nearbyTvs,
                        isScanningTvs = isScanningTvs,
                        selectedTv = selectedTv,
                        showBrowserPanel = showBrowserPanel,
                        hasNearbyWifiPermission = hasNearbyWifiPerm,
                        qrBitmap = qrBitmap,
                        showQrDialog = showQrDialog,
                        snackbarHostState = hostState,
                        onRequestNearbyPermission = ::requestNearbyWifiPermission,
                        onOpenSystemCast = ::openSystemCastSettings,
                        onScanTvs = viewModel::startTvScan,
                        onSelectTv = viewModel::selectTv,
                        onClearSelectedTv = viewModel::clearSelectedTv,
                        onShowBrowserFallback = { viewModel.setShowBrowserPanel(true) },
                        onStartClick = ::requestStartMirroring,
                        onStopClick = viewModel::stopMirroring,
                        onCopyUrl = { url ->
                            copyToClipboard(url)
                            scope.launch {
                                hostState.showSnackbar(getString(R.string.copied_url))
                            }
                        },
                        onToggleQrDialog = viewModel::setShowQrDialog,
                        onRefreshNetwork = viewModel::refreshNetwork,
                        onSelectResolution = viewModel::setResolution,
                        onSelectFps = viewModel::setFps,
                        onSelectQuality = viewModel::setQuality,
                        onToggleRequirePin = viewModel::setRequirePin,
                        onRegeneratePin = viewModel::regeneratePin,
                        onOpenTvReceiver = viewModel::openTvReceiverMode
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshNetwork()
    }

    private fun requestStartMirroring() {
        viewModel.stopTvScan()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        launchScreenCaptureConsent()
    }

    private fun launchScreenCaptureConsent() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun copyToClipboard(url: String) {
        if (url.isBlank()) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("My Cast Local URL", url))
    }

    private fun showMessage(text: String) {
        lifecycleScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(text)
        }
    }

    private fun requestNearbyWifiPermission() {
        val perm = TvDiscoveryScanner.requiredWifiDirectPermission()
        if (perm == null) {
            viewModel.refreshNearbyPermission()
            viewModel.startTvScan()
            return
        }
        wifiDirectPermissionLauncher.launch(perm)
    }

    private fun openSystemCastSettings() {
        val intent = Intent(Settings.ACTION_CAST_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            showMessage(getString(R.string.system_cast_unavailable))
        }
    }

    private fun isRunningOnTelevision(): Boolean {
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        return uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }
}
