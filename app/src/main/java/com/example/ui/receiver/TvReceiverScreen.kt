package com.example.ui.receiver

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.DiscoveredHost
import com.example.model.IncomingMirrorInvite
import com.example.ui.theme.AmberWaiting
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.TealSignal
import kotlinx.coroutines.delay

/**
 * TV Receiver Mode: advertises this TV on local Wi-Fi/hotspot so phones can Quick Scan it,
 * prompts to accept/decline incoming phone invites, and streams full-screen in pure black.
 */
@Composable
fun TvReceiverScreen(
    discoveredHosts: List<DiscoveredHost>,
    manualInput: String,
    activeStreamUrl: String?,
    incomingInvite: IncomingMirrorInvite?,
    onAcceptInvite: () -> Unit,
    onDeclineInvite: () -> Unit,
    onManualInputChange: (String) -> Unit,
    onSelectHost: (DiscoveredHost, String) -> Unit,
    onConnectManual: () -> Boolean,
    onSubmitPin: (String) -> Unit,
    onDisconnectStream: () -> Unit,
    onExitReceiverMode: () -> Unit
) {
    if (activeStreamUrl != null) {
        BackHandler { onDisconnectStream() }
        FullScreenStreamViewer(
            streamUrl = activeStreamUrl,
            onSubmitPin = onSubmitPin,
            onDisconnect = onDisconnectStream
        )
        return
    }

    BackHandler { onExitReceiverMode() }

    var inputError by remember { mutableStateOf(false) }
    var pendingPinHost by remember { mutableStateOf<DiscoveredHost?>(null) }
    var pinDraft by remember { mutableStateOf("") }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onExitReceiverMode,
                        modifier = Modifier.testTag("receiver_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.receiver_back),
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.receiver_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.receiver_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Nearby Senders (${discoveredHosts.size})",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        if (discoveredHosts.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Cast,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = stringResource(R.string.receiver_no_hosts),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(discoveredHosts, key = { it.key }) { host ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .clickable {
                                                if (host.pinRequired) {
                                                    pinDraft = ""
                                                    pendingPinHost = host
                                                } else {
                                                    onSelectHost(host, "")
                                                }
                                            }
                                            .testTag("discovered_host_${host.port}"),
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.background,
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Smartphone,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                                Column {
                                                    Text(
                                                        text = host.deviceName,
                                                        style = MaterialTheme.typography.titleMedium,
                                                        color = MaterialTheme.colorScheme.onSurface
                                                    )
                                                    Text(
                                                        text = "${host.baseUrl} · ${host.resolutionLabel}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (host.pinRequired) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Lock,
                                                        contentDescription = stringResource(R.string.receiver_pin_required_badge),
                                                        tint = AmberWaiting,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                Icon(
                                                    imageVector = Icons.Rounded.PlayArrow,
                                                    contentDescription = stringResource(R.string.receiver_connect),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.receiver_manual_hint),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        OutlinedTextField(
                            value = manualInput,
                            onValueChange = {
                                inputError = false
                                onManualInputChange(it)
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.receiver_ip_placeholder),
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            },
                            singleLine = true,
                            isError = inputError,
                            supportingText = if (inputError) {
                                { Text(stringResource(R.string.receiver_invalid_url)) }
                            } else null,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = { inputError = !onConnectManual() }
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("receiver_ip_input")
                        )
                        Button(
                            onClick = { inputError = !onConnectManual() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("receiver_connect_button"),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.receiver_connect),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }
    }

    if (incomingInvite != null) {
        AlertDialog(
            onDismissRequest = onDeclineInvite,
            title = { Text(stringResource(R.string.tv_invite_prompt_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.tv_invite_prompt_body, incomingInvite.senderName),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = incomingInvite.baseUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = onAcceptInvite,
                    modifier = Modifier.testTag("accept_invite_button")
                ) {
                    Text(stringResource(R.string.accept))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDeclineInvite,
                    modifier = Modifier.testTag("decline_invite_button")
                ) {
                    Text(stringResource(R.string.decline))
                }
            }
        )
    }

    val hostForPin = pendingPinHost
    if (hostForPin != null) {
        AlertDialog(
            onDismissRequest = { pendingPinHost = null },
            title = { Text(stringResource(R.string.receiver_pin_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.receiver_pin_dialog_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pinDraft,
                        onValueChange = { pinDraft = it.filter(Char::isDigit).take(6) },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.receiver_pin_placeholder)) },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done
                        ),
                        textStyle = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("receiver_pin_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pin = pinDraft
                        pendingPinHost = null
                        onSelectHost(hostForPin, pin)
                    },
                    enabled = pinDraft.length >= 4,
                    modifier = Modifier.testTag("receiver_pin_confirm_button")
                ) {
                    Text(stringResource(R.string.receiver_connect))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPinHost = null }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }
}

@Composable
private fun FullScreenStreamViewer(
    streamUrl: String,
    onSubmitPin: (String) -> Unit,
    onDisconnect: () -> Unit
) {
    val view = LocalView.current
    DisposableEffect(view) {
        val oldKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = oldKeepScreenOn }
    }

    var currentFrame by remember { mutableStateOf<Bitmap?>(null) }
    var isConnected by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Connecting…") }
    var showOverlay by remember { mutableStateOf(true) }
    var needsPin by remember { mutableStateOf(false) }
    var pinEntry by remember { mutableStateOf("") }

    LaunchedEffect(streamUrl) {
        needsPin = false
        MjpegStreamClient.streamFrames(
            streamUrl = streamUrl,
            onFrame = { bmp ->
                currentFrame = bmp
            },
            onStateChanged = { connected, text, authRequired ->
                isConnected = connected
                statusText = text
                needsPin = authRequired
                if (!connected) showOverlay = true
            }
        )
    }

    LaunchedEffect(isConnected, showOverlay) {
        if (isConnected && showOverlay) {
            delay(3_000L)
            showOverlay = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable { showOverlay = !showOverlay }
            .testTag("receiver_stream_stage"),
        contentAlignment = Alignment.Center
    ) {
        val frame = currentFrame
        if (frame != null && !frame.isRecycled && !needsPin) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = "Mirrored phone screen",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else if (needsPin) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = TealSignal,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = stringResource(R.string.receiver_pin_dialog_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pinEntry,
                        onValueChange = { pinEntry = it.filter(Char::isDigit).take(6) },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.receiver_pin_placeholder)) },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done
                        ),
                        textStyle = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TextButton(
                            onClick = onDisconnect,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.receiver_back))
                        }
                        Button(
                            onClick = {
                                val submitted = pinEntry
                                pinEntry = ""
                                onSubmitPin(submitted)
                            },
                            enabled = pinEntry.length >= 4,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.receiver_connect))
                        }
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CircularProgressIndicator(color = TealSignal)
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White
                )
            }
        }

        AnimatedVisibility(
            visible = showOverlay && !needsPin,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(20.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xCC111822),
                border = BorderStroke(1.dp, Color(0x44FFFFFF))
            ) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isConnected) TealSignal else AmberWaiting)
                    )
                    Text(
                        text = if (isConnected) "Live" else statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    IconButton(
                        onClick = onDisconnect,
                        modifier = Modifier.testTag("receiver_disconnect_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.receiver_disconnect),
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}
