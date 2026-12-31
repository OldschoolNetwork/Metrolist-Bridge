package music.bridge.tunnel

import android.content.Context
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import com.metrolist.android.locale.AppLocale
import com.metrolist.android.ui.theme.MetrolistTheme
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.icons.MetrolistIcons
import music.bridge.ProxyEditor
import org.jetbrains.compose.resources.stringResource

class SubscriptionsActivity : ComponentActivity() {
    private val model by viewModels<SubscriptionsModel>()
    private val permission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val requested = model.pendingVpn
            model.pendingVpn = null
            if (result.resultCode != RESULT_OK) {
                model.message = Res.string.bridge_tunnel_vpn_denied
            } else if (model.state.vpn && model.state.selected == requested) {
                model.connect()
            }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.enableEdgeToEdge(window)
        setContent {
            MetrolistTheme { SubscriptionsScreen(model, onBack = { finish() }, connect = ::connect) }
        }
    }

    private fun connect() {
        try {
            val intent = if (model.state.vpn) VpnService.prepare(this) else null
            if (intent == null) {
                model.connect()
            } else {
                model.pendingVpn = model.state.selected
                permission.launch(intent)
            }
        } catch (_: RuntimeException) {
            model.pendingVpn = null
            model.message = Res.string.bridge_tunnel_vpn_denied
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubscriptionsScreen(
    model: SubscriptionsModel,
    onBack: () -> Unit,
    connect: () -> Unit,
) {
    val status by TunnelEngine.status.collectAsState()
    val active = status == "proxy" || status == "vpn" || status == "starting"
    val state = model.state
    val snackbar = remember { SnackbarHostState() }
    var deleting by remember { mutableStateOf<Subscription?>(null) }
    var folded by remember { mutableStateOf(emptySet<String>()) }
    var external by remember { mutableStateOf(false) }
    if (external && !active) {
        ProxyEditor(onSaved = onBack) { external = false }
    }
    model.message?.let {
        val text = stringResource(it)
        LaunchedEffect(text) {
            snackbar.showSnackbar(text)
            model.message = null
        }
    }
    if (model.adding) {
        val tv = androidx.compose.ui.platform.LocalContext.current.packageManager.hasSystemFeature(
            android.content.pm.PackageManager.FEATURE_LEANBACK)
        AddSubscription(model, tv)
        if (tv) return
    }
    deleting?.let { group ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(Res.string.bridge_subscription_delete, group.name)) },
            confirmButton = {
                TextButton(onClick = {
                    model.remove(group)
                    deleting = null
                }) { Text(stringResource(Res.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(Res.string.bridge_subscriptions), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(MetrolistIcons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.back))
                    }
                },
                actions = {
                    if (state.groups.isNotEmpty()) {
                        IconButton(onClick = { model.adding = true }, enabled = !model.busy) {
                            Icon(MetrolistIcons.Filled.Add, stringResource(Res.string.bridge_subscription_add))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    ConnectionCard(model, status, active, connect)
                    if (!active) {
                        FilledTonalButton(
                            onClick = { external = true },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !model.saving,
                        ) {
                            Text(stringResource(Res.string.bridge_external_client) + " · v2rayNG / NekoBox")
                        }
                    }
                    if (model.saving && !model.adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (state.groups.isNotEmpty()) {
                    item { TestActions(model) }
                } else if (!model.loaded) {
                    item {
                        if (model.message != null) {
                            Text(stringResource(Res.string.bridge_subscription_storage), color = MaterialTheme.colorScheme.error)
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                state.groups.forEach { group ->
                    val expanded = group.id !in folded
                    item(key = group.id) {
                        GroupHeader(
                            model = model,
                            group = group,
                            canEdit = !active || group != state.group,
                            expanded = expanded,
                            toggle = { folded = if (expanded) folded + group.id else folded - group.id },
                            remove = { deleting = group },
                        )
                    }
                    if (expanded) {
                        items(group.servers, key = { group.selection(it) }) { server ->
                            val id = group.selection(server)
                            ServerRow(
                                server = server,
                                selected = id == state.selected,
                                canSelect = status != "starting" && !model.busy,
                                canTest = !model.busy,
                                latency = model.latency[server.key],
                                testing = server.key in model.testing,
                                onSelect = { model.select(id) },
                                test = { model.test(listOf(server)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    model: SubscriptionsModel,
    status: String,
    active: Boolean,
    connect: () -> Unit,
) {
    val state = model.state
    val scheme = MaterialTheme.colorScheme
    val server = state.server
    val group = state.group
    val label =
        when (status) {
            "proxy" -> Res.string.bridge_tunnel_proxy
            "vpn" -> Res.string.bridge_tunnel_vpn
            "starting" -> Res.string.bridge_tunnel_starting
            "error" -> Res.string.bridge_tunnel_error
            else -> Res.string.bridge_tunnel_off
        }
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (active) scheme.primaryContainer else scheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (status == "starting") {
                    CircularProgressIndicator(Modifier.size(24.dp))
                } else {
                    Icon(MetrolistIcons.Outlined.Language, null)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(label),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (status == "error") scheme.error else if (active) scheme.onPrimaryContainer else scheme.onSurface,
                    )
                    if (server != null && group != null) {
                        Text(
                            if (group.name == server.title) server.title else stringResource(
                                Res.string.bridge_subscription_current,
                                group.name,
                                server.title,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(Res.string.bridge_proxy, Res.string.bridge_vpn).forEachIndexed { index, title ->
                    val vpn = index == 1
                    SegmentedButton(
                        selected = state.vpn == vpn,
                        enabled = !active && !model.busy,
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                        onClick = { if (state.vpn != vpn) model.mode(vpn) },
                    ) { Text(stringResource(title)) }
                }
            }
            Text(
                stringResource(
                    when {
                        active -> Res.string.bridge_tunnel_switch
                        state.vpn -> Res.string.bridge_tunnel_vpn_info
                        else -> Res.string.bridge_tunnel_proxy_info
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (!state.vpn && model.loaded) {
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = model.proxyAutoStart,
                        enabled = !model.saving,
                        role = Role.Switch,
                        onValueChange = model::toggleProxyAutoStart,
                    ).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(Res.string.bridge_autostart), modifier = Modifier.weight(1f))
                    Switch(checked = model.proxyAutoStart, onCheckedChange = null, enabled = !model.saving)
                }
            }
            when {
                active ->
                    Button(onClick = model::stop, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.bridge_tunnel_disconnect))
                    }
                server != null ->
                    Button(onClick = connect, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.connect))
                    }
                model.loaded -> {
                    Text(stringResource(Res.string.bridge_subscription_help), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { model.adding = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.bridge_subscription_add))
                    }
                }
            }
        }
    }
}

@Composable
private fun TestActions(model: SubscriptionsModel) {
    val groups = model.state.groups
    val testing = model.testing.isNotEmpty()
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (testing) {
                stringResource(Res.string.bridge_subscription_testing, model.completed, model.testing.size)
            } else {
                stringResource(Res.string.bridge_subscription_count, groups.sumOf { it.servers.size })
            },
            modifier = Modifier.weight(1f).padding(start = 8.dp),
            style = MaterialTheme.typography.titleSmall,
        )
        if (testing) {
            TextButton(onClick = model::cancelTests) { Text(stringResource(Res.string.cancel)) }
        } else {
            FilledTonalButton(onClick = { model.test(groups.flatMap { it.servers }) }, enabled = !model.busy) {
                Text(stringResource(Res.string.bridge_subscription_test_all))
            }
        }
    }
    if (testing) LinearProgressIndicator(progress = { model.completed.toFloat() / model.testing.size.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun GroupHeader(
    model: SubscriptionsModel,
    group: Subscription,
    canEdit: Boolean,
    expanded: Boolean,
    toggle: () -> Unit,
    remove: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).clickable(onClick = toggle).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(if (expanded) MetrolistIcons.Outlined.KeyboardArrowUp else MetrolistIcons.Outlined.KeyboardArrowDown, null)
            Column(Modifier.weight(1f)) {
                Text(group.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (group.url.isNotEmpty()) {
                    Text(
                        stringResource(Res.string.bridge_subscription_count, group.servers.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (group.url.isNotEmpty()) {
            IconButton(onClick = { model.refresh(group) }, enabled = canEdit && !model.busy) {
                Icon(MetrolistIcons.Outlined.Refresh, stringResource(Res.string.refresh))
            }
        }
        Box {
            IconButton(onClick = { menu = true }, enabled = !model.busy) {
                Icon(MetrolistIcons.Outlined.MoreVert, stringResource(Res.string.bridge_subscription_actions))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.bridge_subscription_test_group)) },
                    leadingIcon = { Icon(MetrolistIcons.Filled.Speed, null) },
                    onClick = {
                        menu = false
                        model.test(group.servers)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.delete)) },
                    leadingIcon = { Icon(MetrolistIcons.Outlined.Delete, null) },
                    enabled = canEdit,
                    onClick = {
                        menu = false
                        remove()
                    },
                )
            }
        }
    }
}

@Composable
private fun ServerRow(
    server: TunnelServer,
    selected: Boolean,
    canSelect: Boolean,
    canTest: Boolean,
    latency: Long?,
    testing: Boolean,
    onSelect: () -> Unit,
    test: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainer,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectable(selected, enabled = canSelect, role = Role.RadioButton, onClick = onSelect)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Column(Modifier.weight(1f)) {
                Text(server.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                Text(server.protocol, style = MaterialTheme.typography.labelSmall)
            }
            if (latency != null) {
                Text(
                    if (latency < 0) stringResource(Res.string.bridge_subscription_failed) else stringResource(
                        Res.string.bridge_subscription_latency,
                        latency,
                    ),
                    color = if (latency < 0) scheme.error else scheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            IconButton(onClick = test, enabled = canTest) {
                if (testing && latency == null) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(MetrolistIcons.Filled.Speed, stringResource(Res.string.bridge_subscription_test_server, server.title))
                }
            }
        }
    }
}

@Composable
private fun AddSubscription(model: SubscriptionsModel, tv: Boolean) {
    // Keep the input out of saved instance state and screenshots.
    var name by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    val second = remember { FocusRequester() }
    val add = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    val last = if (link.isBlank()) cancel else add
    fun Modifier.navigate(up: FocusRequester?, down: FocusRequester?) = onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        val target = when (key.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_UP -> up
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> down
            else -> null
        }
        if (target == null || model.saving) false else {
            if (key.action == android.view.KeyEvent.ACTION_DOWN) target.requestFocus()
            true
        }
    }
    val close = {
        if (!model.saving) {
            model.adding = false
            model.importError = null
        }
    }
    val fields: @Composable () -> Unit = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!tv) Text(stringResource(Res.string.bridge_subscription_help))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(100) },
                    enabled = !model.saving,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(first).navigate(null, second),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { second.requestFocus() }),
                    label = { Text(stringResource(Res.string.bridge_subscription_name)) },
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = {
                        if (it.length > MAX_LINK) {
                            link = ""
                            model.importError = Res.string.bridge_subscription_size
                        } else {
                            link = it
                            model.importError = null
                        }
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(second).navigate(first, last),
                    enabled = !model.saving,
                    singleLine = true,
                    label = { Text(stringResource(Res.string.bridge_subscription_link)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { last.requestFocus() }),
                    visualTransformation = PasswordVisualTransformation(),
                    isError = model.importError != null,
                )
                model.importError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (model.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
    }
    val submit: @Composable () -> Unit = {
            Button(modifier = Modifier.focusRequester(add).navigate(second, null), onClick = { model.add(name, link) }, enabled = !model.saving && link.isNotBlank()) {
                Text(stringResource(Res.string.add))
            }
    }
    val dismiss: @Composable () -> Unit = {
            TextButton(modifier = Modifier.focusRequester(cancel).navigate(second, null), onClick = close, enabled = !model.saving) { Text(stringResource(Res.string.cancel)) }
    }
    if (tv) {
        androidx.activity.compose.BackHandler { close() }
        val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
        androidx.compose.runtime.DisposableEffect(activity) {
            val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
            val window = activity?.window
            val secure = ((window?.attributes?.flags ?: 0) and flag) != 0
            window?.addFlags(flag)
            onDispose { if (!secure) window?.clearFlags(flag) }
        }
        LaunchedEffect(Unit) { second.requestFocus() }
        Surface(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize().padding(40.dp), horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(stringResource(Res.string.bridge_subscription_add), style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(Res.string.bridge_subscription_help))
                }
                Column(Modifier.weight(1.3f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.weight(1f, fill = false)) { fields() }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { dismiss(); submit() }
                }
            }
        }
    } else {
        AlertDialog(onDismissRequest = close,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(Res.string.bridge_subscription_add)) },
            text = fields, confirmButton = submit, dismissButton = dismiss)
    }
}
