package com.example.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.CastStatus
import com.example.model.DiscoveredTv
import com.example.model.FpsPreset
import com.example.model.LocalNetworkInfo
import com.example.model.MirrorState
import com.example.model.NetworkKind
import com.example.model.QualityPreset
import com.example.model.ResolutionPreset
import com.example.model.TvProtocol
import com.example.ui.components.NetworkBadge
import com.example.ui.components.QrCodeDialog
import com.example.ui.components.SegmentedOptionRow
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryStat
import com.example.ui.theme.CoralContainer
import com.example.ui.theme.CoralStop
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.TealSignal
import com.example.ui.theme.TealSignalDark
import kotlin.math.roundToInt

/**
 * Scan-first HomeScreen for My Cast Local:
 *  Step 1: Automatically scans and lists nearby TVs on the local Wi-Fi / hotspot
 *  Step 2: User selects a TV and taps Mirror to <TV Name> (or opens TV Browser / QR fallback)
 *  Step 3: Live mirroring panel with telemetry, Access PIN, Copy URL, QR Code, and Stop button
 */
@Composable
fun HomeScreen(
    mirrorState: MirrorState,
    networkInfo: LocalNetworkInfo,
    nearbyTvs: List<DiscoveredTv>,
    isScanningTvs: Boolean,
    selectedTv: DiscoveredTv?,
    showBrowserPanel: Boolean,
    hasNearbyWifiPermission: Boolean,
    qrBitmap: Bitmap?,
    showQrDialog: Boolean,
    snackbarHostState: SnackbarHostState,
    onRequestNearbyPermission: () -> Unit,
    onOpenSystemCast: () -> Unit,
    onScanTvs: () -> Unit,
    onSelectTv: (DiscoveredTv) -> Unit,
    onClearSelectedTv: () -> Unit,
    onShowBrowserFallback: () -> Unit,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onToggleQrDialog: (Boolean) -> Unit,
    onRefreshNetwork: () -> Unit,
    onSelectResolution: (ResolutionPreset) -> Unit,
    onSelectFps: (FpsPreset) -> Unit,
    onSelectQuality: (QualityPreset) -> Unit,
    onToggleRequirePin: (Boolean) -> Unit,
    onRegeneratePin: () -> Unit,
    onOpenTvReceiver: () -> Unit
) {
    val activeGlowColor = when (mirrorState.status) {
        is CastStatus.Connected -> TealSignal.copy(alpha = 0.16f)
        CastStatus.WaitingForViewer, CastStatus.Starting -> Color(0xFFFBBF24).copy(alpha = 0.10f)
        else -> TealSignal.copy(alpha = 0.08f)
    }

    val displayUrl = when {
        mirrorState.streamUrl.isNotBlank() -> mirrorState.streamUrl
        networkInfo.isAvailable -> "http://${networkInfo.ipAddress}:${mirrorState.port}"
        else -> ""
    }

    val shareUrl = when {
        displayUrl.isBlank() -> ""
        mirrorState.requirePin && mirrorState.accessPin.isNotBlank() -> "$displayUrl/?pin=${mirrorState.accessPin}"
        else -> displayUrl
    }

    val showMirrorHero = mirrorState.isRunning || selectedTv != null || showBrowserPanel

    Scaffold(
        containerColor = ObsidianCanvas,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(color = ObsidianCanvas)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(activeGlowColor, Color.Transparent),
                            center = Offset(size.width * 0.85f, size.height * 0.08f),
                            radius = size.maxDimension * 0.65f
                        ),
                        radius = size.maxDimension * 0.65f,
                        center = Offset(size.width * 0.85f, size.height * 0.08f)
                    )
                }
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                val isWide = maxWidth >= 700.dp

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = if (isWide) 980.dp else 560.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    HeaderBar(
                        isMirroring = mirrorState.isRunning,
                        networkInfo = networkInfo,
                        onOpenTvReceiver = onOpenTvReceiver
                    )

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(
                                modifier = Modifier.weight(1.1f),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                NearbyTvScanCard(
                                    nearbyTvs = nearbyTvs,
                                    isScanning = isScanningTvs,
                                    selectedTv = selectedTv,
                                    isOffline = !networkInfo.isAvailable,
                                    hasNearbyWifiPermission = hasNearbyWifiPermission,
                                    onRequestNearbyPermission = onRequestNearbyPermission,
                                    onOpenSystemCast = onOpenSystemCast,
                                    onScanClick = {
                                        onRefreshNetwork()
                                        onScanTvs()
                                    },
                                    onSelectTv = onSelectTv,
                                    onUseBrowserFallback = onShowBrowserFallback
                                )
                                if (showMirrorHero) {
                                    HeroBroadcastCard(
                                        mirrorState = mirrorState,
                                        networkInfo = networkInfo,
                                        selectedTv = selectedTv,
                                        displayUrl = displayUrl,
                                        shareUrl = shareUrl,
                                        qrBitmap = qrBitmap,
                                        onStartClick = onStartClick,
                                        onStopClick = onStopClick,
                                        onOpenSystemCast = onOpenSystemCast,
                                        onClearSelectedTv = {
                                            onClearSelectedTv()
                                            onScanTvs()
                                        },
                                        onCopyUrl = onCopyUrl,
                                        onOpenQr = { onToggleQrDialog(true) },
                                        onRefreshNetwork = onRefreshNetwork
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(0.9f),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                SecurityPinCard(
                                    requirePin = mirrorState.requirePin,
                                    accessPin = mirrorState.accessPin,
                                    onToggleRequirePin = onToggleRequirePin,
                                    onRegeneratePin = onRegeneratePin
                                )
                                StreamQualityCard(
                                    resolution = mirrorState.resolution,
                                    fpsCap = mirrorState.fpsCap,
                                    jpegQuality = mirrorState.jpegQuality,
                                    onSelectResolution = onSelectResolution,
                                    onSelectFps = onSelectFps,
                                    onSelectQuality = onSelectQuality
                                )
                                TvReceiverPromoCard(onClick = onOpenTvReceiver)
                            }
                        }
                    } else {
                        if (showMirrorHero) {
                            HeroBroadcastCard(
                                mirrorState = mirrorState,
                                networkInfo = networkInfo,
                                selectedTv = selectedTv,
                                displayUrl = displayUrl,
                                shareUrl = shareUrl,
                                qrBitmap = qrBitmap,
                                onStartClick = onStartClick,
                                onStopClick = onStopClick,
                                onOpenSystemCast = onOpenSystemCast,
                                onClearSelectedTv = {
                                    onClearSelectedTv()
                                    onScanTvs()
                                },
                                onCopyUrl = onCopyUrl,
                                onOpenQr = { onToggleQrDialog(true) },
                                onRefreshNetwork = onRefreshNetwork
                            )
                        }
                        if (!mirrorState.isRunning) {
                            NearbyTvScanCard(
                                nearbyTvs = nearbyTvs,
                                isScanning = isScanningTvs,
                                selectedTv = selectedTv,
                                isOffline = !networkInfo.isAvailable,
                                hasNearbyWifiPermission = hasNearbyWifiPermission,
                                onRequestNearbyPermission = onRequestNearbyPermission,
                                onOpenSystemCast = onOpenSystemCast,
                                onScanClick = {
                                    onRefreshNetwork()
                                    onScanTvs()
                                },
                                onSelectTv = onSelectTv,
                                onUseBrowserFallback = onShowBrowserFallback
                            )
                        }
                        SecurityPinCard(
                            requirePin = mirrorState.requirePin,
                            accessPin = mirrorState.accessPin,
                            onToggleRequirePin = onToggleRequirePin,
                            onRegeneratePin = onRegeneratePin
                        )
                        StreamQualityCard(
                            resolution = mirrorState.resolution,
                            fpsCap = mirrorState.fpsCap,
                            jpegQuality = mirrorState.jpegQuality,
                            onSelectResolution = onSelectResolution,
                            onSelectFps = onSelectFps,
                            onSelectQuality = onSelectQuality
                        )
                        TvReceiverPromoCard(onClick = onOpenTvReceiver)
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }

    if (showQrDialog && displayUrl.isNotBlank()) {
        QrCodeDialog(
            url = displayUrl,
            qrBitmap = qrBitmap,
            onDismiss = { onToggleQrDialog(false) }
        )
    }
}

@Composable
private fun HeaderBar(
    isMirroring: Boolean,
    networkInfo: LocalNetworkInfo,
    onOpenTvReceiver: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isMirroring) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = stringResource(R.string.no_internet_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        val (netLabel, netIcon) = when (networkInfo.kind) {
            NetworkKind.WIFI -> stringResource(R.string.network_wifi) to Icons.Rounded.Wifi
            NetworkKind.HOTSPOT -> stringResource(R.string.network_hotspot) to Icons.Rounded.WifiTethering
            NetworkKind.ETHERNET -> stringResource(R.string.network_ethernet) to Icons.Rounded.Lan
            NetworkKind.LOCAL -> stringResource(R.string.network_local) to Icons.Rounded.Lan
            NetworkKind.OFFLINE -> stringResource(R.string.network_offline) to Icons.Rounded.WifiOff
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            NetworkBadge(
                label = netLabel,
                isOnline = networkInfo.isAvailable,
                icon = netIcon
            )
            IconButton(
                onClick = onOpenTvReceiver,
                modifier = Modifier.testTag("tv_mode_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = stringResource(R.string.tv_receiver_mode),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun NearbyTvScanCard(
    nearbyTvs: List<DiscoveredTv>,
    isScanning: Boolean,
    selectedTv: DiscoveredTv?,
    isOffline: Boolean,
    hasNearbyWifiPermission: Boolean,
    onRequestNearbyPermission: () -> Unit,
    onOpenSystemCast: () -> Unit,
    onScanClick: () -> Unit,
    onSelectTv: (DiscoveredTv) -> Unit,
    onUseBrowserFallback: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("nearby_tv_scan_card"),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = TealSignal
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = null,
                            tint = TealSignal,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = if (nearbyTvs.isEmpty()) stringResource(R.string.nearby_tvs_title)
                            else "${stringResource(R.string.nearby_tvs_title)} (${nearbyTvs.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (isScanning) {
                            Text(
                                text = stringResource(R.string.scanning_tvs),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = onScanClick,
                    enabled = !isScanning,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("scan_tvs_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isScanning) stringResource(R.string.scanning_short)
                        else stringResource(R.string.scan_again),
                        maxLines = 1
                    )
                }
            }

            if (!hasNearbyWifiPermission) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.wifi_direct_perm_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(
                            onClick = onRequestNearbyPermission,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("allow_nearby_scan_button")
                        ) {
                            Text(stringResource(R.string.enable_wifi_direct_scan))
                        }
                    }
                }
            }

            if (isOffline && nearbyTvs.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = stringResource(R.string.network_offline_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    )
                }
            } else if (nearbyTvs.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.size(38.dp)
                    )
                    Text(
                        text = if (isScanning) stringResource(R.string.scanning_tvs)
                        else stringResource(R.string.no_tvs_found),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(R.string.no_tvs_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    nearbyTvs.forEach { tv ->
                        val isSelected = selectedTv?.id == tv.id ||
                            (tv.ipAddress.isNotBlank() && selectedTv?.ipAddress == tv.ipAddress)
                        TvListItemRow(
                            tv = tv,
                            isSelected = isSelected,
                            onClick = { onSelectTv(tv) }
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenSystemCast,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("open_system_cast_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cast,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.open_system_cast),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                TextButton(
                    onClick = onUseBrowserFallback,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("browser_fallback_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.use_browser_fallback))
                }
            }
        }
    }
}

@Composable
private fun TvListItemRow(
    tv: DiscoveredTv,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.background,
        label = "tvRowBg"
    )
    val border by animateColorAsState(
        targetValue = if (isSelected) TealSignal.copy(alpha = 0.7f)
        else MaterialTheme.colorScheme.outline,
        label = "tvRowBorder"
    )

    val protocolLabel = when (tv.protocol) {
        TvProtocol.COMPANION_TV -> stringResource(R.string.tv_protocol_companion)
        TvProtocol.GOOGLE_CAST -> stringResource(R.string.tv_protocol_cast)
        TvProtocol.ANDROID_TV -> stringResource(R.string.tv_protocol_android_tv)
        TvProtocol.MIRACAST -> stringResource(R.string.tv_protocol_miracast)
        TvProtocol.SSDP_DIAL -> stringResource(R.string.tv_protocol_ssdp)
        TvProtocol.LAN_PROBE -> stringResource(R.string.tv_protocol_lan_probe)
    }
    val secondaryMeta = tv.ipAddress.ifBlank { tv.manufacturer.ifBlank { "Wi-Fi Direct" } }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 66.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .testTag("tv_item_${tv.id}"),
        shape = RoundedCornerShape(16.dp),
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) TealSignal.copy(alpha = 0.2f)
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = if (isSelected) TealSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tv.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "$protocolLabel · $secondaryMeta",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) TealSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.selected_tv_label),
                    tint = TealSignal,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun HeroBroadcastCard(
    mirrorState: MirrorState,
    networkInfo: LocalNetworkInfo,
    selectedTv: DiscoveredTv?,
    displayUrl: String,
    shareUrl: String,
    qrBitmap: Bitmap?,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onOpenSystemCast: () -> Unit,
    onClearSelectedTv: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onOpenQr: () -> Unit,
    onRefreshNetwork: () -> Unit
) {
    val isRunning = mirrorState.isRunning
    val borderColor by animateColorAsState(
        targetValue = when (mirrorState.status) {
            is CastStatus.Connected -> TealSignal.copy(alpha = 0.55f)
            CastStatus.WaitingForViewer, CastStatus.Starting -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
            is CastStatus.Error -> MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            CastStatus.Stopped -> TealSignal.copy(alpha = 0.35f)
        },
        label = "heroBorder"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(status = mirrorState.status)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectedTv != null && !isRunning) {
                        TextButton(
                            onClick = onClearSelectedTv,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.change_tv))
                        }
                    }
                    IconButton(
                        onClick = onRefreshNetwork,
                        modifier = Modifier.testTag("refresh_ip_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.refresh_ip),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (selectedTv != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = TealSignal,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = selectedTv.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (selectedTv.isWirelessDisplay) {
                                stringResource(R.string.miracast_hint)
                            } else {
                                stringResource(R.string.tv_selected_connect_hint)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (selectedTv.isWirelessDisplay && !isRunning) {
                    OutlinedButton(
                        onClick = onOpenSystemCast,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("hero_system_cast_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, TealSignal.copy(alpha = 0.5f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cast,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.open_system_cast))
                    }
                }
            }

            val buttonBg by animateColorAsState(
                targetValue = if (isRunning) CoralContainer else TealSignal,
                label = "toggleBg"
            )
            val buttonFg by animateColorAsState(
                targetValue = if (isRunning) CoralStop else TealSignalDark,
                label = "toggleFg"
            )

            Button(
                onClick = if (isRunning) onStopClick else onStartClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .testTag("start_stop_button"),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = buttonBg,
                    contentColor = buttonFg
                ),
                border = if (isRunning) BorderStroke(1.dp, CoralStop.copy(alpha = 0.5f)) else null
            ) {
                Icon(
                    imageVector = if (isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = when {
                        mirrorState.status is CastStatus.Starting -> stringResource(R.string.starting_mirroring)
                        isRunning -> stringResource(R.string.stop_mirroring)
                        selectedTv != null -> stringResource(R.string.mirror_to_tv, selectedTv.name)
                        else -> stringResource(R.string.start_mirroring)
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (mirrorState.status is CastStatus.Error) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = mirrorState.status.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.open_on_tv),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (displayUrl.isNotBlank()) displayUrl
                                else stringResource(R.string.network_offline),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (displayUrl.isNotBlank()) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("connection_url_text")
                            )
                        }

                        if (qrBitmap != null && displayUrl.isNotBlank()) {
                            Spacer(modifier = Modifier.width(12.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clickable { onOpenQr() }
                                    .testTag("qr_thumbnail_button")
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.show_qr),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(4.dp)
                                )
                            }
                        }
                    }

                    if (mirrorState.usedFallbackPort && mirrorState.isRunning) {
                        Text(
                            text = stringResource(R.string.port_fallback_note, mirrorState.port),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onCopyUrl(shareUrl.ifBlank { displayUrl }) },
                            enabled = displayUrl.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("copy_url_button"),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.copy_url),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = onOpenQr,
                            enabled = displayUrl.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("toggle_qr_button"),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "QR Code",
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = isRunning,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryStat(
                        label = stringResource(R.string.stat_fps),
                        value = if (mirrorState.currentFps > 0) "${mirrorState.currentFps}" else "—",
                        modifier = Modifier.weight(1f)
                    )
                    val frameKb = (mirrorState.lastFrameBytes / 1024f).roundToInt()
                    TelemetryStat(
                        label = stringResource(R.string.stat_frame_size),
                        value = if (frameKb > 0) "${frameKb}KB" else "—",
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryStat(
                        label = stringResource(R.string.stat_viewers),
                        value = "${mirrorState.viewerCount}",
                        modifier = Modifier.weight(1f)
                    )
                    TelemetryStat(
                        label = stringResource(R.string.stat_port),
                        value = "${mirrorState.port}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SecurityPinCard(
    requirePin: Boolean,
    accessPin: String,
    onToggleRequirePin: (Boolean) -> Unit,
    onRegeneratePin: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (requirePin) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (requirePin) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (requirePin) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = null,
                            tint = if (requirePin) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.access_pin_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.access_pin_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = requirePin,
                    onCheckedChange = onToggleRequirePin,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = TealSignalDark,
                        checkedTrackColor = TealSignal
                    ),
                    modifier = Modifier.testTag("require_pin_switch")
                )
            }

            AnimatedVisibility(visible = requirePin && accessPin.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.access_pin_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = accessPin,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    letterSpacing = 6.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("access_pin_text")
                            )
                        }
                        IconButton(
                            onClick = onRegeneratePin,
                            modifier = Modifier.testTag("regenerate_pin_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.regenerate_pin),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamQualityCard(
    resolution: ResolutionPreset,
    fpsCap: FpsPreset,
    jpegQuality: QualityPreset,
    onSelectResolution: (ResolutionPreset) -> Unit,
    onSelectFps: (FpsPreset) -> Unit,
    onSelectQuality: (QualityPreset) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.stream_settings),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            SegmentedOptionRow(
                label = stringResource(R.string.resolution_label),
                options = ResolutionPreset.entries,
                selected = resolution,
                optionLabel = { it.label },
                optionTag = { "res_chip_${it.id}" },
                onSelect = onSelectResolution
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            SegmentedOptionRow(
                label = stringResource(R.string.fps_label),
                options = FpsPreset.entries,
                selected = fpsCap,
                optionLabel = { it.label },
                optionTag = { "fps_chip_${it.fps}" },
                onSelect = onSelectFps
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

            SegmentedOptionRow(
                label = stringResource(R.string.quality_label),
                options = QualityPreset.entries,
                selected = jpegQuality,
                optionLabel = { it.label },
                optionTag = { "quality_chip_${it.percent}" },
                onSelect = onSelectQuality
            )
        }
    }
}

@Composable
private fun TvReceiverPromoCard(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable { onClick() }
            .testTag("tv_receiver_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.tv_receiver_mode),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.tv_mode_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
