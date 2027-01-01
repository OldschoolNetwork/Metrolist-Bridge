package com.metrolist.shared.deviceconnect

import androidx.compose.foundation.Canvas
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.BarcodeFormat
import com.metrolist.shared.generated.resources.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource
import java.io.File

object BridgeLinks {
    internal var open by mutableStateOf(false)
    internal var target by mutableStateOf("")
    internal var scannedKey by mutableStateOf("")
    internal var address by mutableStateOf("")
    internal var label by mutableStateOf("")
    var launchScanner by mutableStateOf(false)
    internal var receiving by mutableStateOf(false)
    fun showCode() { receiving = true; open = true }
    fun scan(id: String, key: String = "", address: String = "", label: String = "") {
        if (!isValidDeviceId(id)) return
        this.address = address.take(80)
        this.label = label.filterNot { it.isISOControl() }.take(64)
        scannedKey = key.takeIf { it.matches(Regex("[A-Z2-9]{16}")) }.orEmpty()
        target = id
        open = true
    }
}

private fun number(id: String) = (id.hashCode().toUInt() % 1000000u).toString().padStart(6, '0')

@Composable
fun BridgeLinkButton() {
    FilledTonalButton(onClick = { BridgeLinks.open = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 48.dp)) {
        Text(stringResource(Res.string.bridge_pair_open))
    }
}

@Composable
fun BridgeLinkCode(id: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinkQr(id)
        Text(number(id), style = MaterialTheme.typography.headlineMedium)
    }
}

@Composable
internal fun LinkQr(id: String, secret: String = "", address: String = "", name: String = "",
    side: androidx.compose.ui.unit.Dp = 156.dp) {
    val payload = remember(id, secret, address, name) {
        fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
        val uri = "metrolist-bridge://pair?id=" + encode(id) +
            (if (secret.isEmpty()) "" else "&key=$secret") +
            (if (address.isEmpty()) "" else "&address=" + encode(address) + "&name=" + encode(name.take(28)))
        uri
    }
    TransferQr(payload, side)
}

@Composable
fun TransferQr(uri: String, side: androidx.compose.ui.unit.Dp) {
    val matrix = remember(uri) {
        QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 1, 1)
    }
    Canvas(Modifier.size(side).background(Color.White)) {
        val unit = kotlin.math.floor(size.width / matrix.width).coerceAtLeast(1f)
        val pad = kotlin.math.floor((size.width - unit * matrix.width) / 2)
        for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
            if (matrix[x,y]) drawRect(Color.Black, Offset(pad + unit*x, pad + unit*y), Size(unit,unit))
        }
    }
}

@Composable
fun BridgeLinkHost(
    manager: DeviceConnectManager,
    directory: File,
    backup: suspend (File) -> Unit,
    restore: suspend (File) -> Unit,
    saveFile: suspend (ByteArray) -> Boolean,
    openFile: suspend () -> ByteArray?,
    scanQr: (() -> Unit)? = null,
    onboardingNext: (() -> Unit)? = null,
    restoreLinked: (suspend (File, String) -> Unit)? = null,
) {
    val state by manager.state.collectAsState()
    val tv = com.metrolist.shared.ui.LocalIsTv.current
    fun close() {
        BridgeLinks.receiving = false
        BridgeLinks.scannedKey = ""
        BridgeLinks.address = ""
        BridgeLinks.label = ""
        BridgeLinks.target = ""
        BridgeLinks.open = false
    }
    if (onboardingNext != null && restoreLinked != null) {
        QuickLinkReceiver(manager, directory, restoreLinked, true, onboardingNext)
        return
    }
    if (!BridgeLinks.open) return
    if ((tv || BridgeLinks.receiving) && restoreLinked != null) {
        androidx.compose.ui.window.Popup(
            alignment = Alignment.Center, onDismissRequest = ::close,
            properties = androidx.compose.ui.window.PopupProperties(focusable = true),
        ) { QuickLinkReceiver(manager, directory, restoreLinked, false, ::close) }
        return
    }
    if (!tv && BridgeLinks.scannedKey.isNotEmpty() && BridgeLinks.target.isNotEmpty()) {
        PhoneQuickLink(manager, directory, backup, ::close)
        return
    }
    val scope = rememberCoroutineScope()
    var selected by remember(BridgeLinks.target) { mutableStateOf(BridgeLinks.target) }
    var input by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var showingKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var received by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf<org.jetbrains.compose.resources.StringResource?>(null) }
    val peer = state.peers.firstOrNull { it.id == selected }
    val temp = remember { File(directory, "bridge-" + java.util.UUID.randomUUID() + ".zip") }
    DisposableEffect(Unit) { onDispose { temp.delete() } }
    fun task(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { check(directory.isDirectory || directory.mkdirs()) }
                work()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = Res.string.bridge_pair_failed }
            finally {
                busy = false
                showingKey = ""
                if (received == null) temp.delete()
            }
        }
    }
    suspend fun encrypted(secret: String) = withContext(Dispatchers.IO) {
        try {
            backup(temp)
            BridgeProfile.seal(temp, secret)
        } finally { temp.delete() }
    }
    val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val wide = tv || window.width > window.height && with(androidx.compose.ui.platform.LocalDensity.current) {
        window.width.toDp() >= 600.dp
    }
    val pinned = wide && state.enabled && state.localDeviceId.isNotEmpty() &&
        !busy && received == null && peer == null
    val content: @Composable () -> Unit = {
            val scroll = rememberScrollState()
            val focus = androidx.compose.ui.platform.LocalFocusManager.current
            val actions = remember { FocusRequester() }
            val tvKeys = if (!tv) Modifier else Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                    Key.DirectionDown -> focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)
                    Key.DirectionUp -> focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Previous)
                    else -> false
                }
            }
            LaunchedEffect(received, peer?.id, busy) {
                scroll.scrollTo(0)
                if (tv && !busy) {
                    withFrameNanos { }
                    runCatching { actions.requestFocus() }
                }
            }
            Column(Modifier.fillMaxWidth().then(tvKeys).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.primary) }
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (showingKey.isNotBlank()) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LinkQr(state.localDeviceId, showingKey) }
                        Text(stringResource(Res.string.bridge_pair_key))
                        Text(showingKey.chunked(4).joinToString(" "), style = MaterialTheme.typography.titleLarge)
                    }
                } else if (received != null) {
                    Text(stringResource(Res.string.bridge_pair_replace))
                    Button({ task { restore(temp) } }, modifier = Modifier.focusRequester(actions)) { Text(stringResource(Res.string.bridge_pair_restart)) }
                } else if (peer != null) {
                    Text(peer.name.removePrefix("♫ "), style = MaterialTheme.typography.titleMedium)
                    if (peer.state != DeviceConnectManager.PeerState.CONNECTED) {
                        Button({ close(); manager.pair(peer.id) }, modifier = Modifier.focusRequester(actions)) { Text(stringResource(Res.string.bridge_pair_connect)) }
                    }
                    Text(stringResource(Res.string.bridge_pair_account))
                    if (scanQr != null) OutlinedButton(scanQr) { Text(stringResource(Res.string.bridge_scan)) }
                    OutlinedTextField(key, { key = it.take(36) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(Res.string.bridge_pair_key)) })
                    Button({
                        val secret = BridgeProfile.normalize(key)
                        key = ""
                        task {
                            val encrypted = encrypted(secret)
                            withContext(Dispatchers.IO) { BridgeProfile.send(peer.host, encrypted) }
                            message = Res.string.bridge_pair_done
                        }
                    }, enabled = BridgeProfile.normalize(key).length in setOf(16, 24)) { Text(stringResource(Res.string.bridge_pair_send)) }
                    TextButton({ selected = ""; key = "" }) { Text(stringResource(Res.string.bridge_pair_select)) }
                } else {
                    if (scanQr != null) Button(scanQr, Modifier.fillMaxWidth()) { Text(stringResource(Res.string.bridge_scan)) }
                    if (selected.isNotEmpty()) Text(stringResource(Res.string.bridge_pair_missing))
                    if (state.enabled && state.localDeviceId.isNotEmpty()) {
                        if (!pinned) {
                            Text(state.localDeviceName + " · " + number(state.localDeviceId), Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LinkQr(state.localDeviceId) }
                        }
                        Text(stringResource(Res.string.bridge_pair_pair_help), style = MaterialTheme.typography.bodySmall)
                        Button({ task {
                            val code = BridgeProfile.newCode()
                            showingKey = code
                            withContext(Dispatchers.IO) { BridgeProfile.receive(state.localAddress, code, temp) }
                            received = temp
                        } }, modifier = Modifier.focusRequester(actions), enabled = state.localAddress.isNotBlank()) { Text(stringResource(Res.string.bridge_pair_receive)) }
                        OutlinedTextField(input, { input = it.filter(Char::isDigit).take(6) },
                            modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.bridge_pair_enter)) }, singleLine = true)
                        TextButton({
                            val match = state.peers.singleOrNull { number(it.id) == input }
                            if (match == null) { manager.rescan(); message = Res.string.bridge_pair_missing }
                            else { message = null; selected = match.id }
                        }, enabled = input.length == 6) { Text(stringResource(Res.string.bridge_pair_select)) }
                        Text(stringResource(Res.string.bridge_pair_found), style = MaterialTheme.typography.titleSmall)
                        for (other in state.peers.take(16)) {
                            TextButton({ selected = other.id }) { Text(other.name + " · " + number(other.id)) }
                        }
                    } else Text(stringResource(Res.string.bridge_pair_disabled))
                    HorizontalDivider()
                    Text(stringResource(Res.string.bridge_pair_protect), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(Res.string.bridge_pair_drive))
                    Text(stringResource(Res.string.bridge_pair_account), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(password, { password = it.take(128) },
                        modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.bridge_pair_password)) },
                        singleLine = true, visualTransformation = PasswordVisualTransformation())
                    Button({ task {
                        val bytes = encrypted(password)
                        if (saveFile(bytes)) message = Res.string.bridge_pair_saved
                    } }, modifier = Modifier.fillMaxWidth(), enabled = password.length >= 12) { Text(stringResource(Res.string.bridge_pair_save)) }
                    OutlinedButton({ task {
                        val bytes = openFile()
                        if (bytes != null) {
                            withContext(Dispatchers.IO) { BridgeProfile.unseal(bytes, password, temp) }
                            received = temp
                        }
                    } }, modifier = Modifier.fillMaxWidth(), enabled = password.length >= 12) { Text(stringResource(Res.string.bridge_pair_load)) }
                }
            }
    }
    val cancel: @Composable () -> Unit = { TextButton({ close() }) { Text(stringResource(Res.string.cancel)) } }
    if (wide) {
        val layout: @Composable () -> Unit = {
            Surface(if (tv) Modifier.fillMaxSize() else Modifier.widthIn(max = 880.dp).fillMaxWidth(.92f).fillMaxHeight(.88f),
                shape = if (tv) androidx.compose.ui.graphics.RectangleShape else MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(if (tv) 40.dp else 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
                    if (pinned) {
                        Column(Modifier.width(198.dp).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            LinkQr(state.localDeviceId)
                            Text(number(state.localDeviceId), style = MaterialTheme.typography.headlineMedium)
                            Text(state.localDeviceName, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Column(Modifier.weight(1f).widthIn(max = 580.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        Text(stringResource(Res.string.bridge_pair_hub), style = MaterialTheme.typography.titleLarge)
                        Box(Modifier.weight(1f, fill = false).fillMaxWidth()) { content() }
                        Box(Modifier.align(Alignment.CenterHorizontally)) { cancel() }
                    }
                }
            }
        }
        if (tv) {
            androidx.compose.ui.window.Popup(
                alignment = Alignment.Center, onDismissRequest = { if (received == null) close() },
                properties = androidx.compose.ui.window.PopupProperties(focusable = true),
                content = layout,
            )
        } else {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { if (received == null) close() },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
                content = layout,
            )
        }
    } else {
        AlertDialog(
            onDismissRequest = { if (received == null) close() },
            title = { Text(stringResource(Res.string.bridge_pair_hub)) },
            text = content, confirmButton = cancel,
        )
    }
}
