/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Device Connect controls and paired devices.
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.Player
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.playback.StageCast
import com.metrolist.android.playback.TvDisplayRoute
import com.metrolist.shared.generated.resources.bridge_wireless
import com.metrolist.shared.generated.resources.bridge_mirror
import com.metrolist.shared.generated.resources.bridge_display_error
import com.metrolist.shared.ui.player.StageStatus
import com.metrolist.android.ui.component.AdaptiveModalBottomSheet
import com.metrolist.shared.cast.CastConnectionStatus
import com.metrolist.shared.cast.CastError
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.cast.castVolumePercent
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.available_devices
import com.metrolist.shared.generated.resources.bridge_stage
import com.metrolist.shared.generated.resources.bridge_stage_help
import com.metrolist.shared.generated.resources.bridge_stage_stop
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.cast_connection_failed
import com.metrolist.shared.generated.resources.cast_no_media
import com.metrolist.shared.generated.resources.cast_playback_failed
import com.metrolist.shared.generated.resources.cast_unsupported_stream
import com.metrolist.shared.generated.resources.cd_playback_position
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.disconnect_cast
import com.metrolist.shared.generated.resources.google_cast
import com.metrolist.shared.generated.resources.listen_together_connected
import com.metrolist.shared.generated.resources.next
import com.metrolist.shared.generated.resources.pause
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.previous
import com.metrolist.shared.generated.resources.repeat_mode_all
import com.metrolist.shared.generated.resources.repeat_mode_off
import com.metrolist.shared.generated.resources.repeat_mode_one
import com.metrolist.shared.generated.resources.retry
import com.metrolist.shared.generated.resources.scrobble_connecting
import com.metrolist.shared.generated.resources.shuffle
import com.metrolist.shared.generated.resources.volume
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.ConnectedDevicesContent
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.settings.DeviceConnectSettingsHost
import com.metrolist.shared.deviceconnect.BridgeLinkButton
import com.metrolist.shared.deviceconnect.BridgeLinks
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.tv.tvFocusHighlight
import com.metrolist.shared.utils.formatDuration
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import com.metrolist.shared.ui.components.rememberModalSheetState as rememberBottomSheetState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerDeviceConnectSheet(
    onDismissRequest: () -> Unit,
    onNavigateToIntegrations: () -> Unit,
) {
    val playerConnection = LocalPlayerConnection.current
    var mirror by remember { mutableStateOf(false) }
    val presentation = playerConnection?.presentationService
    if (mirror && TvDisplayRoute.name.value != null) {
        androidx.compose.runtime.LaunchedEffect(Unit) { mirror = false; onDismissRequest() }
    } else if (mirror && presentation != null) {
        val activity = androidx.activity.compose.LocalActivity.current
        androidx.compose.runtime.DisposableEffect(activity) {
            val previous = activity?.requestedOrientation
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { if (activity != null && previous != null) activity.requestedOrientation = previous }
        }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { mirror = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
com.metrolist.android.playback.StageScreen(presentation)
                MirrorWakePolicy()
            }
        }
        return
    }
    val castState = playerConnection?.castState?.collectAsState()?.value ?: CastState()
    val castDevices =
        playerConnection
            ?.castDevices
            ?.collectAsState()
            ?.value
            .orEmpty()
    LifecycleStartEffect(playerConnection, Settings.shared.castEnabled) {
        if (Settings.shared.castEnabled) playerConnection?.startCastDiscovery()
        onStopOrDispose { playerConnection?.stopCastDiscovery() }
    }
    val context = LocalContext.current
    val manager = AndroidDeviceConnect.manager
    val state by manager.state.collectAsState()
    val playbackState by manager.remote.state.collectAsState()
    val scope = rememberCoroutineScope()
    val requiredPermission = AndroidDeviceConnect.requiredLocalNetworkPermission()
    var permissionGranted by remember { mutableStateOf(AndroidDeviceConnect.canUseLocalNetwork(context)) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) scope.launch { manager.enable(context.applicationContext) }
        }

    LaunchedEffect(Unit) {
        manager.refreshPairingState()
        if (Settings.shared.deviceConnectEnabled && permissionGranted && !manager.state.value.enabled) {
            manager.restoreIfEnabled(context.applicationContext)
        }
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState =
            rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
    ) {
        LaunchedEffect(state.enabled) {
            if (state.enabled) {
                manager.rescan()
                while (true) {
                    kotlinx.coroutines.delay(8000L)
                    if (manager.state.value.peers.isEmpty()) manager.rescan()
                }
            }
        }
        val stage by StageCast.state.collectAsState()
        val tvActive = stage.status != CastConnectionStatus.DISCONNECTED
        val active = if (tvActive) stage else castState
        var showDevices by remember(active.device?.id) { mutableStateOf(false) }
        if (active.status != CastConnectionStatus.DISCONNECTED && !showDevices) {
            CastRemote(
                state = active,
                stage = tvActive,
                connection = playerConnection,
                onClose = onDismissRequest,
                onStop = { if (tvActive) StageCast.stop() else playerConnection?.disconnectCast() },
                onDevices = { showDevices = true },
            )
            return@AdaptiveModalBottomSheet
        }
        ConnectedDevicesContent(
            controls = {
                val sessionId = playbackState.sessionId
                val local = state.localDeviceId
                val sender = if (playbackState.audioSinkId == local) playbackState.targetId else playbackState.controllerIds.firstOrNull()
                if (sessionId != null && sender != null && sender != local &&
                    (playbackState.audioSinkId ?: playbackState.targetId) == local) {
                    val label = state.peers.firstOrNull { it.id == sender }?.name?.removePrefix("♫ ") ?: sender
                    Column(Modifier.fillMaxWidth()) {
                        FilledTonalButton(onClick = { manager.remote.endIncoming(sessionId, sender); onDismissRequest() }) {
                            Text(stringResource(Res.string.bridge_end_sender, label))
                        }
                        TextButton(onClick = {
                            Settings.shared.blockSender(sender, true)
                            manager.remote.endIncoming(sessionId, sender)
                            onDismissRequest()
                        }) { Text(stringResource(Res.string.bridge_block_sender, label)) }
                    }
                }
                val target = state.peers.firstOrNull { it.id == (playbackState.audioSinkId ?: playbackState.targetId) }
                if (target != null && playerConnection != null) {
                    val systemVolume = com.metrolist.android.playback.TvVolume
                        val tvVolume by systemVolume.level.collectAsState()
                        Text(target.name.removePrefix("♫ "), color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    val volume by playerConnection.volume.collectAsState()
                    var slider by remember(target.id) { mutableStateOf<Float?>(null) }
                    val label = stringResource(Res.string.volume)
                    Slider(
                        value = slider ?: tvVolume ?: volume.coerceIn(0f, 1f),
                        onValueChange = { slider = it },
                        onValueChangeFinished = { slider?.let { value -> systemVolume.change?.invoke(value) ?: playerConnection.setVolume(value) }; slider = null },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                    )
                }
                if (Settings.shared.castEnabled && castState.status == CastConnectionStatus.DISCONNECTED) {
                    CastModePicker(
                        failure = stage.error,
                        retry = stage.device?.let { target ->
                            { playerConnection?.castTo(target) ?: Unit }
                        },
                    )
                }
                if (!context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) &&
                    castState.status == CastConnectionStatus.DISCONNECTED && playbackState.sessionId == null
                ) {
                    val displayManager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                    var displays by remember { mutableStateOf(displayManager?.let(TvDisplayRoute::available).orEmpty()) }
                    androidx.compose.runtime.DisposableEffect(displayManager) {
                        val observer = object : android.hardware.display.DisplayManager.DisplayListener {
                            override fun onDisplayAdded(id: Int) = refresh()
                            override fun onDisplayChanged(id: Int) = refresh()
                            override fun onDisplayRemoved(id: Int) = refresh()
                            fun refresh() { displays = displayManager?.let(TvDisplayRoute::available).orEmpty() }
                        }
                        displayManager?.registerDisplayListener(observer, null)
                        onDispose { displayManager?.unregisterDisplayListener(observer) }
                    }
                    val error = stringResource(Res.string.bridge_display_error)
                    val connected = TvDisplayRoute.name.value
                    if (connected != null) {
                        FilledTonalButton(onClick = TvDisplayRoute::stop, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.disconnect_cast) + " · " + connected) }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                runCatching {
                                    TvDisplayRoute.requestWireless()
                                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
                                }.onFailure { android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_LONG).show() }
                            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.bridge_wireless)) }
                            FilledTonalButton(onClick = { mirror = true }, enabled = presentation != null,
                                modifier = Modifier.fillMaxWidth()) { Text(stringResource(Res.string.bridge_mirror)) }
                        }
                        displays.forEach { display ->
                            TextButton(onClick = {
                                if (presentation != null && TvDisplayRoute.open(presentation, display)) onDismissRequest()
                                else android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_LONG).show()
                            }) { Text(display.name) }
                        }
                    }
                }
            },
            modifier = Modifier.weight(1f),
            devices = castDevices,
            castState = castState,
            onDeviceClick = {
                showDevices = false
                playerConnection?.castTo(it)
            },
            onDisconnectCast = { playerConnection?.disconnectCast() },
            deviceState = state,
            syncState = playbackState,
            onEnableDeviceConnect = {
                if (permissionGranted || requiredPermission == null) {
                    scope.launch { manager.enable(context.applicationContext) }
                } else {
                    launcher.launch(requiredPermission)
                }
            },
            onTransferTo = manager.remote::transferTo,
            onClose = onDismissRequest,
            permissionRequired = !permissionGranted && requiredPermission != null,
            onOpenIntegrations = onNavigateToIntegrations,
        )
    }
}

@Composable
private fun CastModePicker(failure: CastError?, retry: (() -> Unit)?) {
    var tv by Settings.shared::bridgeCastVideo
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (stage in listOf(true, false)) {
                FilterChip(
                    selected = tv == stage,
                    onClick = { tv = stage },
                    leadingIcon = {
                        Icon(
                            if (tv == stage) MetrolistIcons.Filled.Check else MetrolistIcons.Outlined.Cast,
                            null,
                            Modifier.size(18.dp),
                        )
                    },
                    label = { Text(stringResource(if (stage) Res.string.bridge_stage else Res.string.google_cast)) },
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.large,
                )
            }
        }
        if (failure == null) {
            Text(
                stringResource(Res.string.bridge_stage_help),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val message = when (failure) {
                    CastError.NO_MEDIA -> Res.string.cast_no_media
                    CastError.PLAYBACK_FAILED -> Res.string.cast_playback_failed
                    CastError.UNSUPPORTED_STREAM -> Res.string.cast_unsupported_stream
                    else -> Res.string.cast_connection_failed
                }
                Text(stringResource(message), Modifier.weight(1f), color = colors.error)
                if (retry != null) {
                    FilledTonalButton(onClick = {
                        if (!tv) StageCast.stop()
                        retry()
                    }) { Text(stringResource(if (tv) Res.string.retry else Res.string.google_cast)) }
                }
                IconButton(onClick = { StageCast.stop() }) {
                    Icon(MetrolistIcons.Outlined.Close, stringResource(Res.string.close))
                }
            }
        }
    }
}

@Composable
private fun CastRemote(
    state: CastState,
    stage: Boolean,
    connection: PlayerConnection?,
    onClose: () -> Unit,
    onStop: () -> Unit,
    onDevices: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val connecting = state.status == CastConnectionStatus.CONNECTING
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(MetrolistIcons.Filled.Cast, null, Modifier.size(30.dp), tint = colors.primary)
            Column(Modifier.weight(1f)) {
                Text(
                    state.device?.name.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(when {
                        connecting -> Res.string.scrobble_connecting
                        stage -> Res.string.bridge_stage
                        else -> Res.string.listen_together_connected
                    }),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                )
            }
            FilledTonalIconButton(onClick = onClose) {
                Icon(MetrolistIcons.Outlined.Close, stringResource(Res.string.close))
            }
        }
        if (connecting || state.isBuffering) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.isConnected && connection != null) {
            val song by connection.currentSong.collectAsState()
            val playing by connection.isPlaying.collectAsState()
            val repeat by connection.repeatMode.collectAsState()
            val shuffled by connection.shuffleModeEnabled.collectAsState()
            Surface(color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(song?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        song?.artists?.joinToString { it.name }.orEmpty(),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    RemotePosition(connection, song?.id)
                    Row(
                        Modifier.fillMaxWidth().padding(top = 10.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { connection.toggleShuffle() }, modifier = Modifier.semantics { selected = shuffled }) {
                            Icon(
                                MetrolistIcons.Outlined.Shuffle,
                                stringResource(Res.string.shuffle),
                                tint = if (shuffled) colors.primary else colors.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { connection.skipToPrevious() }) {
                            Icon(MetrolistIcons.Filled.SkipNext, stringResource(Res.string.previous), Modifier.rotate(180f))
                        }
                        FilledIconButton(onClick = { connection.togglePlayPause() }, modifier = Modifier.size(60.dp)) {
                            Icon(
                                if (playing) MetrolistIcons.Filled.Pause else MetrolistIcons.Filled.PlayArrow,
                                stringResource(if (playing) Res.string.pause else Res.string.play),
                                Modifier.size(32.dp),
                            )
                        }
                        IconButton(onClick = { connection.skipToNext() }) {
                            Icon(MetrolistIcons.Filled.SkipNext, stringResource(Res.string.next))
                        }
                        IconButton(onClick = { connection.cycleRepeatMode() }) {
                            Icon(
                                if (repeat == Player.REPEAT_MODE_ONE) MetrolistIcons.Outlined.RepeatOne else MetrolistIcons.Outlined.Repeat,
                                stringResource(when (repeat) {
                                    Player.REPEAT_MODE_ONE -> Res.string.repeat_mode_one
                                    Player.REPEAT_MODE_ALL -> Res.string.repeat_mode_all
                                    else -> Res.string.repeat_mode_off
                                }),
                                tint = if (repeat == Player.REPEAT_MODE_OFF) colors.onSurfaceVariant else colors.primary,
                            )
                        }
                    }
                }
            }
            var drag by remember(state.device?.id) { mutableStateOf<Float?>(null) }
            val current = drag ?: state.volume.coerceIn(0f, 1f)
            val volumeLabel = stringResource(Res.string.volume)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(MetrolistIcons.AutoMirrored.Filled.VolumeUp, null)
                Slider(
                    value = current,
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        drag?.let { if (stage) StageCast.volume(it) else connection.setVolume(it) }
                        drag = null
                    },
                    modifier = Modifier.weight(1f).semantics { contentDescription = volumeLabel },
                )
                Text(castVolumePercent(current).toString() + "%", style = MaterialTheme.typography.labelLarge)
            }
        }
        FilledTonalButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(when {
                connecting -> Res.string.cancel
                stage -> Res.string.bridge_stage_stop
                else -> Res.string.disconnect_cast
            }))
        }
        if (!stage && state.isConnected) {
            TextButton(onClick = onDevices, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.available_devices))
            }
        }
    }
}

@Composable
private fun RemotePosition(connection: PlayerConnection, songId: String?) {
    val duration by connection.duration.collectAsState()
    if (duration <= 0L) return
    val position by StageStatus.display(connection.currentPosition).collectAsState()
    var preview by remember(songId) { mutableStateOf<Float?>(null) }
    val fraction = preview ?: (position.toFloat() / duration).coerceIn(0f, 1f)
    val label = stringResource(Res.string.cd_playback_position)
    Slider(
        value = fraction,
        onValueChange = { preview = it },
        onValueChangeFinished = {
            preview?.let { connection.seekTo((duration * it.toDouble()).toLong()) }
            preview = null
        },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatDuration((duration * fraction.toDouble()).toLong()), style = MaterialTheme.typography.labelSmall)
        Text(formatDuration(duration), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun rememberDeviceConnectSettingsHost(): DeviceConnectSettingsHost {
    val context = LocalContext.current
    val manager = AndroidDeviceConnect.manager
    val scope = rememberCoroutineScope()
    val requiredPermission = AndroidDeviceConnect.requiredLocalNetworkPermission()
    var permissionGranted by remember { mutableStateOf(AndroidDeviceConnect.canUseLocalNetwork(context)) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted && !manager.state.value.enabled) scope.launch { manager.enable(context.applicationContext) }
        }
    LaunchedEffect(Settings.shared.deviceConnectEnabled) {
        if (Settings.shared.deviceConnectEnabled) manager.refreshPairingState()
    }
    return DeviceConnectSettingsHost(
        tvInstaller = if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
            null else ({ com.metrolist.android.ui.TvInstallerCard() }),
        onTransfer = manager.remote::transferTo,
        bridgeProfile = { LinkHero() },
        receivePhoneProfile = if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
            null else ({ com.metrolist.android.ui.PhoneTransferButton(setup = false) }),
        advancedProfile = { BridgeLinkButton() },
        state = manager.state,
        playbackState = manager.remote.state,
        permissionRequired = !permissionGranted && requiredPermission != null,
        onEnabledChange = { enabled ->
            if (!enabled) {
                manager.disable()
            } else if (AndroidDeviceConnect.canUseLocalNetwork(context) || requiredPermission == null) {
                scope.launch { manager.enable(context.applicationContext) }
            } else {
                launcher.launch(requiredPermission)
            }
        },
        onRequestPermission = { requiredPermission?.let(launcher::launch) },
        onUpdateName = manager::updateDeviceName,
        onRescan = manager::rescan,
        onConnectDirect = manager::connectDirect,
        onPair = manager::pair,
        onCancelPairing = manager::rejectPairing,
        onForget = { id -> scope.launch { manager.forget(id) } },
    )
}


@Composable
private fun MirrorWakePolicy() {
    val view = androidx.compose.ui.platform.LocalView.current
    val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return
    val initial = remember(window) { window.attributes.screenBrightness }
    var lastInput by remember(window) { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    androidx.compose.runtime.DisposableEffect(window) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        val touch = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, _ ->
            lastInput = android.os.SystemClock.elapsedRealtime()
        }
        view.viewTreeObserver.addOnGlobalFocusChangeListener(touch)
        onDispose {
            view.keepScreenOn = previous
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalFocusChangeListener(touch)
            window.attributes = window.attributes.apply { screenBrightness = initial }
        }
    }
    androidx.compose.runtime.LaunchedEffect(window, lastInput) {
        window.attributes = window.attributes.apply { screenBrightness = initial }
        kotlinx.coroutines.delay(45_000)
        window.attributes = window.attributes.apply { screenBrightness = .015f }
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().pointerInput(window) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent()
                lastInput = android.os.SystemClock.elapsedRealtime()
            }
        }
    })
}

@Composable
private fun LinkHero() {
    val tv = com.metrolist.shared.ui.LocalIsTv.current
    val colors = MaterialTheme.colorScheme
    if (!tv) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.move_link), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(Res.string.move_link_note), style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant)
            androidx.compose.material3.Button(
                onClick = { BridgeLinks.launchScanner = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Icon(MetrolistIcons.Outlined.Cast, null, Modifier.size(20.dp))
                Text(stringResource(Res.string.bridge_scan), Modifier.padding(start = 8.dp))
            }
        }
        return
    }
    val pill = androidx.compose.foundation.shape.RoundedCornerShape(50)
    androidx.compose.material3.Surface(
        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun action() {
                androidx.compose.material3.Button(onClick = {
                    BridgeLinks.showCode()
                }, modifier = Modifier.tvFocusHighlight(pill)) {
                    Icon(MetrolistIcons.Outlined.Devices, null, Modifier.size(20.dp))
                    Text(stringResource(Res.string.bridge_link_show), Modifier.padding(start = 8.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.bridge_link_tv),
                    style = MaterialTheme.typography.titleLarge)
                Text(stringResource(Res.string.bridge_link_confirm),
                    style = MaterialTheme.typography.bodyMedium)
            }
            action()
        }
    }
}
