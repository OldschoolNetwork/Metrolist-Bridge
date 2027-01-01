/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.metrolist.shared.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import com.metrolist.shared.ui.LocalIsTv
import com.metrolist.shared.ui.tv.tvFocusHighlight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.shared.deviceconnect.DcSyncState
import com.metrolist.shared.deviceconnect.DeviceConnectDirectConnection
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.deviceconnect.DeviceConnectPlaybackStatus
import com.metrolist.shared.deviceconnect.deviceConnectDeviceMetadata
import com.metrolist.shared.deviceconnect.deviceConnectPeerStatus
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource

data class DeviceConnectSettingsHost(
    val state: StateFlow<DeviceConnectManager.State>,
    val playbackState: StateFlow<DcSyncState>,
    val permissionRequired: Boolean = false,
    val onEnabledChange: (Boolean) -> Unit,
    val onRequestPermission: () -> Unit = {},
    val onUpdateName: (String) -> Unit,
    val onRescan: () -> Unit,
    val onConnectDirect: (String) -> Unit,
    val onPair: (String) -> Unit,
    val onCancelPairing: (String) -> Unit,
    val onForget: (String) -> Unit,
    val onTransfer: ((String) -> Unit)? = null,
    val advancedProfile: (@Composable () -> Unit)? = null,
    val tvInstaller: (@Composable () -> Unit)? = null,
    val bridgeProfile: (@Composable () -> Unit)? = null,
    val receivePhoneProfile: (@Composable () -> Unit)? = null,
)

@Composable
@NonRestartableComposable
internal fun SettingsUiRegistryBuilder.deviceConnectPage(host: DeviceConnectSettingsHost) {
    // State changes must rebuild the registry that owns these rows.
    val state by host.state.collectAsState()
    val playbackState by host.playbackState.collectAsState()
    val enabled = Settings.shared.deviceConnectEnabled
    val tv = LocalIsTv.current
    val pairedIds = state.pairedDevices.mapTo(mutableSetOf()) { it.deviceId }
    val visiblePeerIds = state.peers.mapTo(mutableSetOf()) { it.id }
    val offlinePairedDevices = state.pairedDevices.filterNot { it.deviceId in visiblePeerIds }

    page(
        id = SettingsPageId.DEVICE_CONNECT,
        title = stringResource(Res.string.device_connect_title),
        subtitle = settingsPageSubtitle(stringResource(Res.string.settings_device_connect_overview), integrationStatus(enabled)),
        icon = MetrolistIcons.Outlined.Devices,
        tone = SettingsTone.BLUE,
    ) {
        val link = host.bridgeProfile.takeIf { enabled && !host.permissionRequired }
        val receive = host.receivePhoneProfile
        if (receive != null) {
            group("bridgeProfile", "") {
                custom("bridgeLink", stringResource(Res.string.device_connect_title)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        link?.invoke()
                        if (link != null) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(stringResource(Res.string.move_move_note), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        receive()
                    }
                }
            }
        } else if (link != null) {
            group("bridgeProfile", "") {
                custom("bridgeLink", stringResource(Res.string.device_connect_title)) { link() }
            }
        }
        if (enabled) group("deviceConnectSettings", stringResource(Res.string.bridge_link_saved)) {
            if (host.permissionRequired) {
                action(
                    id = "deviceConnectPermission",
                    title = stringResource(Res.string.device_connect_grant_permission),
                    description = stringResource(Res.string.device_connect_permission_needed),
                    onClick = host.onRequestPermission,
                )
            }
            if (state.serverFailed) {
                action(
                    id = "deviceConnectRetry",
                    title = stringResource(Res.string.retry),
                    description = stringResource(Res.string.device_connect_server_failed),
                ) { host.onEnabledChange(true) }
            }
            if (playbackState.error != null || (playbackState.sessionId != null && !playbackState.playbackAvailable)) {
                custom("deviceConnectPlaybackStatus", stringResource(Res.string.device_connect_title)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) { DeviceConnectPlaybackStatus(playbackState) }
                }
            }
            if (state.peers.isEmpty() && offlinePairedDevices.isEmpty() && !state.serverFailed && !state.discoveryFailed) {
                action(
                    id = "deviceConnectNoDevices",
                    title = stringResource(Res.string.device_connect_no_devices),
                    enabled = false,
                ) {}
            }
            state.peers.sortedByDescending { it.id in pairedIds }.forEach { peer ->
                val paired = peer.id in pairedIds
                val pairingRequest = state.pairingRequests.firstOrNull { it.deviceId == peer.id }
                val status =
                    deviceConnectPeerStatus(
                        peer,
                        paired,
                        pairingRequest,
                        showConnected = true,
                        showAvailable =
                            peer.state != DeviceConnectManager.PeerState.DISCONNECTED,
                    )
                val name = peer.name.removePrefix("♫ ").ifBlank { peer.id }
                if (paired || peer.id in Settings.shared.blockedSenders()) {
                switch("blockedCastSender:${peer.id}", stringResource(Res.string.bridge_block_sender, name),
                    checked = peer.id in Settings.shared.blockedSenders()) { Settings.shared.blockSender(peer.id, it) }
            }
            val online = peer.state == DeviceConnectManager.PeerState.CONNECTED
                val playingHere = (playbackState.audioSinkId ?: playbackState.targetId) == peer.id && playbackState.sessionId != null
                if (paired && online && host.onTransfer != null) {
                    custom("deviceConnectPeer:" + peer.id, name) {
                        DeviceRow(name, deviceConnectDeviceMetadata(peer.deviceType), status, playingHere,
                            transfer = { host.onTransfer.invoke(if (playingHere) state.localDeviceId else peer.id) },
                            forget = { host.onForget(peer.id) })
                    }
                } else {
                action(
                    id = "deviceConnectPeer:${peer.id}",
                    title = name,
                    description =
                        stringResource(
                            Res.string.device_connect_peer_details,
                            deviceConnectDeviceMetadata(peer.deviceType),
                            status,
                        ),
                    valueLabel = stringResource(if (paired) Res.string.device_connect_forget else Res.string.device_connect_pair),
                    enabled =
                        paired || (
                            pairingRequest == null && peer.state != DeviceConnectManager.PeerState.CONNECTING &&
                                peer.state != DeviceConnectManager.PeerState.HANDSHAKING &&
                                peer.state != DeviceConnectManager.PeerState.CONNECTED &&
                                peer.state != DeviceConnectManager.PeerState.DISCONNECTED &&
                                peer.state != DeviceConnectManager.PeerState.ACCOUNT_MISMATCH
                        ),
                    confirmationMessage = if (paired) stringResource(Res.string.device_connect_forget_message) else null,
                ) {
                    if (paired) host.onForget(peer.id) else host.onPair(peer.id)
                }
                }
                if (pairingRequest != null) {
                    action(
                        id = "deviceConnectCancel:${peer.id}",
                        title = stringResource(Res.string.cancel),
                        description = peer.name.ifBlank { peer.id },
                    ) { host.onCancelPairing(pairingRequest.requestId) }
                }
            }
            offlinePairedDevices.forEach { device ->
            switch("blockedCastSenderOffline:" + device.deviceId,
                stringResource(Res.string.bridge_block_sender, device.deviceName.ifBlank { device.deviceId }),
                checked = device.deviceId in Settings.shared.blockedSenders()) { Settings.shared.blockSender(device.deviceId, it) }
                action(
                    id = "deviceConnectOffline:${device.deviceId}",
                    title = device.deviceName.ifBlank { device.deviceId },
                    description =
                        stringResource(
                            Res.string.device_connect_peer_details,
                            deviceConnectDeviceMetadata(device.deviceType, device.model),
                            stringResource(Res.string.device_connect_offline),
                        ),
                    valueLabel = stringResource(Res.string.device_connect_forget),
                    confirmationMessage = stringResource(Res.string.device_connect_forget_message),
                ) { host.onForget(device.deviceId) }
            }
            action(
                id = "deviceConnectRescan",
                title = stringResource(Res.string.device_connect_rescan),
                description = if (state.discoveryFailed) stringResource(Res.string.device_connect_discovery_failed) else null,
                enabled = state.serverRunning,
                onClick = host.onRescan,
            )
        }
        group("deviceConnectMaster", stringResource(Res.string.bridge_link_options)) {
            if (enabled) {
                switch("blockIncomingPlayback", stringResource(Res.string.bridge_link_block),
                    stringResource(Res.string.bridge_link_block_note), checked = Settings.shared.blockIncomingPlayback) {
                    Settings.shared.blockIncomingPlayback = it
                }
                switch("syncCastLyrics", stringResource(Res.string.bridge_link_sync_lyrics),
                    checked = Settings.shared.syncCastLyrics) { Settings.shared.syncCastLyrics = it }
                switch("syncCastTranslation", stringResource(Res.string.bridge_link_sync_translation),
                    checked = Settings.shared.syncCastTranslation) { Settings.shared.syncCastTranslation = it }
            text(
                id = "deviceConnectName",
                title = stringResource(Res.string.device_connect_name_label),
                description = Settings.shared.deviceConnectDeviceName.ifBlank { state.localDeviceName },
                value = Settings.shared.deviceConnectDeviceName,
                placeholder = stringResource(Res.string.device_connect_name_hint),
            ) { host.onUpdateName(it.trim()) }
            }
            switch("deviceConnectEnabled", stringResource(Res.string.device_connect_title),
                checked = enabled, onCheckedChange = host.onEnabledChange)
        }
        if (enabled && !tv) group("deviceConnectAdvanced", stringResource(Res.string.bridge_link_more)) {
            host.advancedProfile?.let { content ->
                custom("bridgeFile", stringResource(Res.string.bridge_pair_open)) { content() }
            }
            custom("deviceConnectDirect", stringResource(Res.string.device_connect_direct_title), enabled = state.serverRunning) {
                if (enabled) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        if (state.serverRunning) {
                            DeviceConnectDirectConnection(state, host.onConnectDirect)
                        } else {
                            Text(stringResource(Res.string.device_connect_direct_title))
                        }
                    }
                }
            }
        }
        host.tvInstaller?.let { installer ->
            group("tvInstall", "") {
                custom("bridgeTvSetup", stringResource(Res.string.device_connect_title)) { installer() }
            }
        }
    }
}

@Composable
private fun DeviceRow(name: String, type: String, status: String, active: Boolean, transfer: () -> Unit, forget: () -> Unit) {
    var manage by remember(name) { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = transfer, modifier = Modifier.weight(1f).tvFocusHighlight(shape), shape = shape,
                color = if (active) color.primaryContainer else androidx.compose.ui.graphics.Color.Transparent) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(MetrolistIcons.Outlined.Cast, stringResource(if (active) Res.string.disconnect_cast else Res.string.cast), tint = color.primary)
                    Column {
                        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(type + "  ·  " + if (active) stringResource(Res.string.disconnect_cast) else status,
                            style = MaterialTheme.typography.bodyMedium, color = color.onSurfaceVariant)
                    }
                }
            }
            IconButton(onClick = { manage = !manage }, modifier = Modifier.tvFocusHighlight(RoundedCornerShape(50))) {
                Icon(MetrolistIcons.Default.MoreVert, stringResource(Res.string.more_options))
            }
        }
        if (manage) {
            Text(stringResource(Res.string.device_connect_forget_message), Modifier.padding(horizontal = 12.dp))
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = { manage = false }) { Text(stringResource(Res.string.cancel)) }
                TextButton(onClick = { manage = false; forget() }) {
                    Text(stringResource(Res.string.device_connect_forget), color = color.error)
                }
            }
        }
    }
}
