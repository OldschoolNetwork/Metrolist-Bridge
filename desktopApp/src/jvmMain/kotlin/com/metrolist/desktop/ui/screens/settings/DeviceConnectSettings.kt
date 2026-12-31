/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.desktop.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import com.metrolist.desktop.deviceconnect.DesktopDeviceConnect
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.DeviceConnectSettingsHost
import com.metrolist.shared.deviceconnect.BridgeLinks
import com.metrolist.shared.generated.resources.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch

@Composable
internal fun rememberDeviceConnectSettingsHost(): DeviceConnectSettingsHost {
    val manager = DesktopDeviceConnect.manager
    val scope = rememberCoroutineScope()
    LaunchedEffect(Settings.shared.deviceConnectEnabled) {
        if (Settings.shared.deviceConnectEnabled) manager.refreshPairingState()
    }
    val installer = androidx.compose.runtime.remember(scope) { AndroidInstallerState(scope) }
    return DeviceConnectSettingsHost(
        tvInstaller = if (com.metrolist.shared.utils.OsUtil.isWindows) {
            { AndroidInstallerCard(installer) }
        } else null,
        advancedProfile = { com.metrolist.shared.deviceconnect.BridgeLinkButton() },
        onTransfer = manager.remote::transferTo,
        bridgeProfile = {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(Res.string.bridge_link_tv), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(Res.string.bridge_link_confirm), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { BridgeLinks.showCode() }, modifier = Modifier.align(Alignment.Start)) {
                        Text(stringResource(Res.string.bridge_link_show))
                    }
                }
            }
        },
        state = manager.state,
        playbackState = manager.remote.state,
        onEnabledChange = { enabled ->
            if (enabled) scope.launch { manager.enable(Unit) } else manager.disable()
        },
        onUpdateName = manager::updateDeviceName,
        onRescan = manager::rescan,
        onConnectDirect = manager::connectDirect,
        onPair = manager::pair,
        onCancelPairing = manager::rejectPairing,
        onForget = { id -> scope.launch { manager.forget(id) } },
    )
}
