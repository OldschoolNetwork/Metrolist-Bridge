package com.metrolist.desktop.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.metrolist.desktop.utils.WindowsSubscriptions
import com.metrolist.desktop.utils.WindowsSubscription
import com.metrolist.desktop.utils.WindowsXray
import com.metrolist.shared.generated.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.app.UiState
import com.metrolist.desktop.utils.DesktopBridgeProxy
import com.metrolist.desktop.utils.DesktopBridgeTests
import com.metrolist.desktop.utils.DesktopProxyMode
import com.metrolist.desktop.utils.DesktopProxyProfile
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.ai_test_connection
import com.metrolist.shared.generated.resources.ai_test_connection_running
import com.metrolist.shared.generated.resources.app_language_system
import com.metrolist.shared.generated.resources.bridge_direct
import com.metrolist.shared.generated.resources.bridge_endpoint
import com.metrolist.shared.generated.resources.bridge_failed
import com.metrolist.shared.generated.resources.bridge_proxy
import com.metrolist.shared.generated.resources.bridge_save
import com.metrolist.shared.generated.resources.bridge_subscription_current
import com.metrolist.shared.generated.resources.bridge_subscription_latency
import com.metrolist.shared.generated.resources.bridge_vpn_hint
import com.metrolist.shared.generated.resources.restore_stage_restarting_app
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DesktopBridgeSettings(colorScheme: ColorScheme) {
    val settings = Settings.shared
    val saved = settings.desktopBridgeProxy
    val subscription = saved.startsWith("XRAY|")
    val active = remember(saved) {
        DesktopProxyProfile.parse(if (subscription) saved.removePrefix("XRAY|").substringAfter('|', "") else saved)
    }
    var mode by remember { mutableStateOf(active.mode) }
    var selectingProfile by remember { mutableStateOf(!subscription) }
    val fields = remember {
        settings.desktopBridgeEndpoints.lineSequence().filter { it.isNotBlank() }
            .map(DesktopProxyProfile::parse).associateBy { it.mode }.toMutableMap().apply { put(active.mode, active) }
    }
    var endpoint by remember(mode) {
        mutableStateOf(fields[mode]?.endpoint ?: if (mode == DesktopProxyMode.TOR) "9050" else "")
    }
    val draft = remember(mode, endpoint) { DesktopProxyProfile(mode, endpoint.trim()) }
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var result by remember(draft) {
        mutableStateOf(if (draft.valid) DesktopBridgeTests[draft.serialize()] else null)
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.bridge_autostart), Modifier.weight(1f))
            androidx.compose.material3.Switch(
                checked = settings.desktopBridgeAutoConnect,
                onCheckedChange = { settings.desktopBridgeAutoConnect = it },
            )
        }
        val paused = DesktopBridgeProxy.paused
        if (paused) Text(stringResource(Res.string.bridge_manual_route), Modifier.padding(horizontal = 16.dp))
        if (DesktopBridgeProxy.vpnFailed) Text(stringResource(Res.string.bridge_failed), color = colorScheme.error)
        if (subscription || active.mode !in listOf(DesktopProxyMode.SYSTEM, DesktopProxyMode.DIRECT)) {
            OutlinedButton(onClick = {
                settings.desktopBridgeNextStart = if (paused || DesktopBridgeProxy.vpnFailed) "connect" else "pause"
                UiState.restartRequested = true
            }) {
                Text(stringResource(if (paused || DesktopBridgeProxy.vpnFailed) Res.string.bridge_desktop_connect
                    else Res.string.bridge_desktop_disconnect))
            }
        }
        SubscriptionControls(active)
        Material3SettingsGroup(
            title = stringResource(Res.string.bridge_proxy),
            colorScheme = colorScheme,
            items =
                DesktopProxyMode.entries.map { option ->
                    Material3SettingsItem(
                        title = {
                            Text(
                                when (option) {
                                    DesktopProxyMode.DIRECT -> stringResource(Res.string.bridge_direct)
                                    DesktopProxyMode.SYSTEM -> stringResource(Res.string.app_language_system)
                                    DesktopProxyMode.VPN -> stringResource(Res.string.bridge_vpn)
                                    DesktopProxyMode.TOR -> "Tor"
                                    else -> option.name
                                },
                            )
                        },
                        trailingContent = { RadioButton(selected = option == mode && selectingProfile, onClick = null, enabled = !testing) },
                        enabled = !testing,
                        onClick = { selectingProfile = true; mode = option },
                    )
                },
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (mode.custom || mode == DesktopProxyMode.VPN || mode == DesktopProxyMode.TOR) {
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it; selectingProfile = true },
                    label = { Text(stringResource(if (mode == DesktopProxyMode.VPN) Res.string.bridge_windows_vpn else Res.string.bridge_endpoint)) },
                    placeholder = { Text(when (mode) {
                        DesktopProxyMode.TOR -> "9050"
                        DesktopProxyMode.VPN -> "VPN"
                        else -> "127.0.0.1:10808"
                    }) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !testing,
                    isError = endpoint.isNotBlank() && !draft.valid,
                )
            }
            Text(
                stringResource(when (mode) {
                    DesktopProxyMode.VPN -> Res.string.bridge_windows_vpn_hint
                    DesktopProxyMode.TOR -> Res.string.bridge_local_tor_hint
                    else -> Res.string.bridge_vpn_hint
                }),
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                enabled = draft.valid && !testing && (mode != DesktopProxyMode.VPN || (DesktopBridgeProxy.active == draft && !paused)),
                onClick = {
                    testing = true
                    result = null
                    scope.launch {
                        try {
                            val measured = DesktopBridgeProxy.test(draft) ?: -1L
                            DesktopBridgeTests.record(draft.serialize(), measured)
                            result = measured
                        } finally {
                            testing = false
                        }
                    }
                },
            ) {
                Text(stringResource(if (testing) Res.string.ai_test_connection_running else Res.string.ai_test_connection))
            }
            result?.let { latency ->
                Text(stringResource(Res.string.bridge_last_test), style = MaterialTheme.typography.labelMedium)
                if (latency < 0) {
                    Text(stringResource(Res.string.bridge_failed), color = colorScheme.error)
                } else {
                    Text(stringResource(Res.string.bridge_subscription_latency, latency), color = colorScheme.primary)
                }
            }
            Button(
                enabled = draft.valid && selectingProfile && (draft != active || subscription || paused) && !testing,
                onClick = {
                    fields[mode] = draft
                    settings.desktopBridgeEndpoints = fields.values.joinToString("\n") { it.serialize() }
                    settings.desktopBridgeProxy = draft.serialize()
                    settings.desktopBridgeNextStart = "connect"
                    // A restart also retires pooled HTTP/2 connections made using the previous route.
                    UiState.restartRequested = true
                },
            ) {
                Text(
                    stringResource(
                        Res.string.bridge_subscription_current,
                        stringResource(Res.string.bridge_save),
                        stringResource(Res.string.restore_stage_restarting_app),
                    ),
                )
            }
        }
    }
}

@Composable
private fun SubscriptionControls(previous: DesktopProxyProfile) {
    val scope = rememberCoroutineScope()
    val connected by WindowsXray.connected.collectAsState()
    val chosen = Settings.shared.desktopBridgeProxy.takeIf { it.startsWith("XRAY|") }
        ?.removePrefix("XRAY|")?.substringBefore('|')
    var groups by remember { mutableStateOf(emptyList<WindowsSubscription>()) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val latency = remember { androidx.compose.runtime.mutableStateMapOf<String, Long>() }
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) { WindowsSubscriptions.read() } }
            .onSuccess { loaded ->
                groups = loaded
                expanded = loaded.firstOrNull { group -> group.servers.any { it.key == chosen } }?.id.orEmpty()
                ready = true
            }.onFailure { failed = true }
    }
    fun runAction(block: suspend () -> Unit) {
        if (!ready || busy) return
        busy = true
        failed = false
        scope.launch {
            try { block() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    suspend fun save(next: List<WindowsSubscription>) {
        withContext(Dispatchers.IO) { WindowsSubscriptions.write(next) }
        groups = next
        confirm = ""
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.bridge_subscriptions), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(Res.string.bridge_subscription_help))
        OutlinedTextField(name, { name = it }, singleLine = true, enabled = ready && !busy,
            label = { Text(stringResource(Res.string.bridge_subscription_name)) })
        OutlinedTextField(link, { link = it }, singleLine = true, enabled = ready && !busy,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(Res.string.bridge_subscription_link)) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy && ready && link.isNotBlank(), onClick = {
                runAction {
                    val item = withContext(Dispatchers.IO) { WindowsSubscriptions.import(name, link) }
                    require(groups.none { it.id == item.id })
                    save(groups + item)
                    expanded = item.id
                    link = ""
                    name = ""
                }
            }) { Text(stringResource(Res.string.bridge_subscription_add)) }
            OutlinedButton(enabled = !busy && groups.isNotEmpty(), onClick = {
                runAction {
                    groups.flatMap { it.servers }.distinctBy { it.key }.forEach {
                        val ms = WindowsXray.test(it) ?: -1L
                        latency[it.key] = ms
                        DesktopBridgeTests.record(it.key, ms)
                    }
                }
            }) { Text(stringResource(Res.string.bridge_subscription_test_all)) }
        }
        if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed || (WindowsXray.selected != null && !connected))
            Text(stringResource(Res.string.bridge_failed), color = MaterialTheme.colorScheme.error)
        groups.forEach { group ->
            val current = group.servers.any { it.key == chosen }
            OutlinedButton(onClick = { expanded = if (expanded == group.id) "" else group.id; confirm = "" }) {
                Text((if (current) "✓ " else "") + group.title + " · " + group.servers.size)
            }
            if (expanded == group.id) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (group.source.isNotEmpty()) OutlinedButton(enabled = !busy, onClick = {
                        runAction {
                            val fresh = withContext(Dispatchers.IO) { WindowsSubscriptions.import(group.title, group.source) }
                            require(!current || fresh.servers.any { it.key == chosen })
                            save(groups.map { if (it === group) fresh else it })
                        }
                    }) { Text(stringResource(Res.string.refresh)) }
                    OutlinedButton(enabled = !busy && !current, onClick = {
                        if (confirm == group.id) runAction { save(groups - group) } else confirm = group.id
                    }) { Text(if (confirm == group.id) stringResource(Res.string.bridge_subscription_delete, group.title)
                        else stringResource(Res.string.delete)) }
                }
                group.servers.forEach { server ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val selected = WindowsXray.selected == server.key
                        OutlinedButton(modifier = Modifier.weight(1f), enabled = !busy && (!selected || !connected), onClick = {
                            Settings.shared.desktopBridgeProxy = WindowsXray.preference(server, previous)
                            Settings.shared.desktopBridgeNextStart = "connect"
                            UiState.restartRequested = true
                        }) { Text((if (selected) "✓ " else "") + server.title) }
                        OutlinedButton(enabled = !busy, onClick = {
                            runAction {
                                val ms = WindowsXray.test(server) ?: -1L
                                latency[server.key] = ms
                                DesktopBridgeTests.record(server.key, ms)
                            }
                        }) {
                            val ms = latency[server.key] ?: DesktopBridgeTests[server.key]
                            Text(when {
                                ms == null -> stringResource(Res.string.ai_test_connection)
                                ms < 0 -> stringResource(Res.string.bridge_subscription_failed)
                                else -> stringResource(Res.string.bridge_subscription_latency, ms)
                            })
                        }
                    }
                }
            }
        }
    }
}
