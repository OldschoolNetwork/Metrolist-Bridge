package music.bridge

import android.content.Intent
import music.bridge.tunnel.SubscriptionsActivity
import music.bridge.tunnel.TunnelEngine
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.metrolist.android.ui.screens.settings.*
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource
import okio.ByteString.Companion.encodeUtf8

@Composable
internal fun BridgeNotesButton() {
    val context = LocalContext.current
    var notes by remember { mutableStateOf(false) }
    if (notes) ReleaseNotesSheet(remember(context) { bridgeRelease(context) }) { notes = false }
    FilledTonalButton(onClick = { notes = true }, modifier = Modifier.fillMaxWidth()) {
        Icon(MetrolistIcons.Outlined.History, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(Res.string.updates_changelog))
    }
}

@Composable
internal fun BridgeImportGroup() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    SettingsSubScreenGroup(items = listOf(SettingsSubScreenItem(
        title = stringResource(Res.string.bridge_import),
        description = "Yandex Music · Spotify · Apple Music",
        icon = MetrolistIcons.Outlined.CloudUpload,
        wrapTitle = true,
        onClick = {
            with(colors) {
                BridgeUi.surfaceContainerHigh = surfaceContainerHigh.toArgb()
                BridgeUi.onSurface = onSurface.toArgb()
                BridgeUi.primaryContainer = primaryContainer.toArgb()
                BridgeUi.onPrimaryContainer = onPrimaryContainer.toArgb()
                BridgeUi.surfaceContainerHighest = surfaceContainerHighest.toArgb()
                BridgeUi.onSurfaceVariant = onSurfaceVariant.toArgb()
            }
            BridgeUi.showImport(context)
        }
    )))
}

@Composable
private fun RouteSelector(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, name ->
            SegmentedButton(
                selected = selected == index,
                shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                onClick = { if (index != selected) onSelect(index) },
                icon = {},
            ) { Text(name, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
internal fun ProxyEditor(onSaved: () -> Unit, close: () -> Unit) {
    val types = listOf("SOCKS5", "HTTP")
    var type by remember { mutableIntStateOf(types.indexOf(Route.proxyType).coerceAtLeast(0)) }
    var address by remember { mutableStateOf(Route.proxyHost + ":" + Route.proxyPort) }
    var user by remember { mutableStateOf(Route.proxyUser) }
    var pass by remember { mutableStateOf(Route.proxyPass) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(Res.string.bridge_external_client)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.bridge_external_hint), style = MaterialTheme.typography.bodySmall)
                RouteSelector(types, type) { type = it }
                OutlinedTextField(address, { address = it; error = null }, singleLine = true,
                    isError = error != null, label = { Text(stringResource(Res.string.bridge_endpoint)) },
                    placeholder = { Text("127.0.0.1:10808") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("v2rayNG" to 10808, "NekoBox" to 2080).forEach { (label, port) ->
                        SuggestionChip(onClick = {
                            type = 0
                            address = "127.0.0.1:" + port
                            user = ""
                            pass = ""
                            error = null
                        }, label = { Text(label) })
                    }
                }
                OutlinedTextField(user, { user = it }, singleLine = true,
                    label = { Text(stringResource(Res.string.bridge_login)) })
                OutlinedTextField(pass, { pass = it }, singleLine = true,
                    label = { Text(stringResource(Res.string.bridge_password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = {
            Button(onClick = {
                error = Route.parseAndSaveProxy(types[type], address, user, pass)
                if (error == null) {
                    onSaved()
                    close()
                }
            }) { Text(stringResource(Res.string.bridge_save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.cancel)) } }
    )
}

private data class ConnectionInfo(
    val connected: Boolean = Route.reachable,
    val state: String = Route.statusText(if (Route.routeMode == Route.MODE_TOR) Route.boot() else 0, connected),
    val catalog: String = Route.catalog,
    val failure: String? = BridgeUi.lastFailure(),
)

@Composable
internal fun BridgeNetworkSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val tunnel by TunnelEngine.status.collectAsState()
    val embedded = tunnel == "proxy" || tunnel == "vpn" || tunnel == "starting"
    val modes = listOf(Route.MODE_TOR, Route.MODE_PROXY, Route.MODE_DIRECT)
    var mode by remember { mutableIntStateOf(Route.routeMode) }
    var auto by remember { mutableStateOf(Route.autoConnect()) }
    var audio by remember { mutableStateOf(Route.directAudio) }
    var edit by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(ConnectionInfo()) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(mode, revision, tunnel) {
        while (isActive) {
            mode = Route.routeMode
            info = ConnectionInfo()
            delay(1000)
        }
    }
    if (edit) ProxyEditor(onSaved = { revision++ }) { edit = false }
    SettingsSubScreen(title = stringResource(Res.string.bridge_network), onNavigateBack = onBack) {
        val direct = mode == Route.MODE_DIRECT
        val proxy = mode == Route.MODE_PROXY
        val scheme = MaterialTheme.colorScheme
        Surface(shape = MaterialTheme.shapes.extraLarge, color = scheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Surface(shape = MaterialTheme.shapes.large,
                        color = if (info.connected) scheme.primaryContainer else scheme.tertiaryContainer) {
                        Icon(MetrolistIcons.Outlined.Tune, null, Modifier.padding(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(info.state, style = MaterialTheme.typography.titleMedium)
                        Text(if (proxy) Route.proxySummary() else stringResource(Res.string.bridge_vpn_hint),
                            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                if (!embedded) RouteSelector(listOf("Tor", stringResource(Res.string.bridge_proxy), stringResource(Res.string.bridge_direct)),
                    modes.indexOf(mode)) {
                    mode = modes[it]
                    Route.setMode(mode)
                    info = ConnectionInfo()
                }
            }
        }
        SettingsSubScreenGroup(items = listOf(SettingsSubScreenItem(
            title = stringResource(Res.string.bridge_subscriptions),
            description = stringResource(when (tunnel) {
                "proxy" -> Res.string.bridge_tunnel_proxy
                "vpn" -> Res.string.bridge_tunnel_vpn
                "starting" -> Res.string.bridge_tunnel_starting
                "error" -> Res.string.bridge_tunnel_error
                else -> Res.string.bridge_subscriptions_hint
            }),
            icon = MetrolistIcons.Outlined.Tune,
            onClick = { context.startActivity(Intent(context, SubscriptionsActivity::class.java)) },
            wrapTitle = true,
        )))
        SettingsSubScreenGroup(items = buildList {
            if (!embedded) add(SettingsSubScreenItem(
                title = stringResource(Res.string.bridge_external_client), description = "v2rayNG · NekoBox · SOCKS5 / HTTP",
                icon = MetrolistIcons.Outlined.Tune, onClick = { edit = true }))
            add(SettingsSubScreenItem(
                title = stringResource(if (direct || proxy) Res.string.bridge_recheck else Res.string.bridge_circuit),
                icon = MetrolistIcons.Outlined.Refresh, onClick = { Route.reconnect(); revision++ }))
            if (!direct && !embedded) add(SettingsSubScreenItem(title = stringResource(Res.string.bridge_autostart),
                checked = auto, onClick = { auto = !auto; Route.setAutoConnect(auto) }, wrapTitle = true))
            if (!direct && !embedded) add(SettingsSubScreenItem(title = stringResource(Res.string.bridge_direct_audio),
                description = stringResource(Res.string.bridge_audio_info), checked = audio,
                onClick = { audio = !audio; Route.setDirectAudio(audio) }, wrapTitle = true))
        })
        SettingsSubScreenGroup(items = listOf(SettingsSubScreenItem(
            title = stringResource(Res.string.bridge_diagnose), icon = MetrolistIcons.Filled.Speed,
            trailingContent = { Text(if (expanded) "−" else "+", style = MaterialTheme.typography.titleLarge) },
            onClick = { expanded = !expanded }
        )))
        AnimatedVisibility(visible = expanded) {
            key(mode, revision) { Diagnostics(info, direct || info.connected) }
        }
    }
}

@Composable
private fun Diagnostics(info: ConnectionInfo, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val failed = stringResource(Res.string.bridge_failed)
    val context = LocalContext.current
    val cache = remember(context) {
        context.getSharedPreferences("bridge_speed", android.content.Context.MODE_PRIVATE)
    }
    val status by TunnelEngine.status.collectAsState()
    val routeKey = remember(status, Route.routeMode, Route.proxyHost, Route.proxyPort) {
        val route = TunnelEngine.request?.outbound ?: when (Route.routeMode) {
            Route.MODE_PROXY -> "proxy/${Route.proxyHost}/${Route.proxyPort}"
            else -> Route.routeMode.toString()
        }
        "$status/$route".encodeUtf8().sha256().hex()
    }
    var speed by remember(routeKey) { mutableStateOf(cache.getFloat(routeKey, 0f)) }
    var measured by remember(routeKey) { mutableStateOf(cache.getLong("at/$routeKey", 0L)) }
    var error by remember(routeKey) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (info.catalog.isNotBlank()) Text(info.catalog, style = MaterialTheme.typography.bodyMedium)
            info.failure?.let {
                Text(stringResource(Res.string.bridge_last_error) + " · " + it,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (speed > 0f && measured > 0L) {
                val date = java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.SHORT,
                ).format(java.util.Date(measured))
                Text("%.2f Mbps · %s".format(speed, date), style = MaterialTheme.typography.bodyMedium)
            } else if (!error) {
                Text(stringResource(Res.string.bridge_test_info), style = MaterialTheme.typography.bodyMedium)
            }
            if (error) Text(failed, color = MaterialTheme.colorScheme.error)
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FilledTonalButton(enabled = enabled && !busy && status != "starting", onClick = {
                busy = true
                scope.launch {
                    try {
                        val session = TunnelEngine.request
                        val result = withContext(Dispatchers.IO) { BridgeUi.speedKbps() / 1000.0 }.toFloat()
                        if (TunnelEngine.request !== session) return@launch
                        check(result.isFinite() && result > 0f)
                        error = false
                        speed = result
                        measured = System.currentTimeMillis()
                        val editor = cache.edit()
                        val timestamps = cache.all.filterKeys { it.startsWith("at/") && it != "at/$routeKey" }
                        timestamps.entries.sortedByDescending { it.value as? Long ?: 0L }.drop(31).forEach {
                            editor.remove(it.key).remove(it.key.removePrefix("at/"))
                        }
                        editor.putFloat(routeKey, speed).putLong("at/$routeKey", measured).apply()
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { error = true }
                    finally { busy = false }
                }
            }) { Text(stringResource(Res.string.bridge_speed)) }
        }
    }
}
