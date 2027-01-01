package com.metrolist.shared.deviceconnect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.tv.tvFocusHighlight
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource

private enum class LinkPhase { SCAN, LINKING, PAIRED, COPY, CONFIRM, DONE, EXPIRED, ERROR, FAILED }

@Composable
fun QuickLinkReceiver(
    manager: DeviceConnectManager,
    directory: File,
    restore: suspend (File, String) -> Unit,
    onboarding: Boolean,
    finish: () -> Unit,
    phone: Boolean = false,
) {
    val state by manager.state.collectAsState()
    var attempt by remember { mutableIntStateOf(0) }
    val secret = remember(attempt) { BridgeProfile.newCode() }
    val file = remember(secret) { File(directory, "bridge-qr-" + java.util.UUID.randomUUID() + ".zip") }
    var phase by remember(secret) { mutableStateOf(LinkPhase.SCAN) }
    var sender by remember(secret) { mutableStateOf("") }
    val available = state.enabled && state.localDeviceId.isNotBlank() && state.serverRunning && state.localAddress.isNotBlank()
    val scope = rememberCoroutineScope()
    DisposableEffect(secret) { onDispose { manager.endInvitation(secret); file.delete() } }
    LaunchedEffect(secret, available) {
        if (!available || phase != LinkPhase.SCAN) return@LaunchedEffect
        manager.beginInvitation(secret)
        try {
            val linked = withTimeoutOrNull(180000L) { manager.qrStep.first { it?.second == "link" } }
            if (linked == null) { phase = LinkPhase.EXPIRED; return@LaunchedEffect }
            sender = linked.first
            phase = LinkPhase.PAIRED
            withContext(Dispatchers.IO) {
                check(directory.isDirectory || directory.mkdirs())
                BridgeProfile.receive(state.localAddress, secret, file,
                    onReady = { check(manager.sendQrStep(linked.first, "ready")) },
                    cancelled = { manager.qrStep.value == (linked.first to "skip") },
                    onReceiving = { withContext(Dispatchers.Main) { phase = LinkPhase.COPY } })
            }
            phase = if (file.isFile) LinkPhase.CONFIRM else LinkPhase.DONE
        } catch (e: CancellationException) {
            if (phase == LinkPhase.PAIRED || phase == LinkPhase.COPY) phase = LinkPhase.FAILED
            throw e
        } catch (_: Exception) {
            phase = if (phase == LinkPhase.COPY) LinkPhase.FAILED else LinkPhase.ERROR
        } finally { manager.endInvitation(secret) }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(phase) {
        if (phone) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    val colors = MaterialTheme.colorScheme
    val scan = phase == LinkPhase.SCAN
    val retry = phase == LinkPhase.EXPIRED || phase == LinkPhase.ERROR || phase == LinkPhase.FAILED
    val confirm = phase == LinkPhase.CONFIRM
    val waiting = phase == LinkPhase.PAIRED || phase == LinkPhase.COPY
    val title = when (phase) {
        LinkPhase.SCAN -> if (phone) Res.string.bridge_receive_phone else Res.string.bridge_link_tv
        LinkPhase.COPY -> Res.string.bridge_link_copying
        LinkPhase.CONFIRM -> Res.string.bridge_link_restore
        LinkPhase.ERROR, LinkPhase.FAILED, LinkPhase.EXPIRED -> Res.string.bridge_link_refresh
        else -> Res.string.bridge_link_ok
    }
    val description = when (phase) {
        LinkPhase.SCAN -> when {
            !available && (phone || state.serverFailed) -> Res.string.bridge_link_problem
            !available -> if (state.enabled) Res.string.bridge_link_busy else Res.string.bridge_link_off
            phone -> Res.string.bridge_phone_scan_steps
            else -> Res.string.bridge_link_camera
        }
        LinkPhase.CONFIRM -> Res.string.bridge_pair_replace
        LinkPhase.EXPIRED -> Res.string.bridge_link_expired
        LinkPhase.FAILED -> Res.string.bridge_link_copy_fail
        LinkPhase.ERROR -> Res.string.bridge_link_problem
        LinkPhase.PAIRED -> Res.string.bridge_link_choose_phone
        LinkPhase.COPY -> Res.string.bridge_link_copying
        else -> Res.string.bridge_link_ok_body
    }
    val primaryLabel = stringResource(when {
        retry -> Res.string.bridge_link_refresh
        confirm -> Res.string.bridge_pair_restart
        onboarding && scan -> Res.string.bridge_link_manual
        scan || phase == LinkPhase.PAIRED -> Res.string.cancel
        else -> Res.string.bridge_link_finish
    })
    fun proceed() {
        when {
            retry -> attempt++
            confirm -> {
                phase = LinkPhase.COPY
                scope.launch {
                    try { restore(file, sender) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { phase = LinkPhase.FAILED }
                }
            }
            else -> finish()
        }
    }

    @Composable
    fun code(side: androidx.compose.ui.unit.Dp) {
        Box(Modifier.size(side).background(Color.White, RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
            LinkQr(state.localDeviceId, secret, state.localAddress + ":" + state.serverPort, state.localDeviceName, side - 22.dp)
        }
    }

    if (phone) {
        val scroll = rememberScrollState()
        LaunchedEffect(phase) { scroll.scrollTo(0) }
        Surface(color = colors.surface, shape = MaterialTheme.shapes.extraLarge) {
            Column(
                modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(scroll).padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(state.localDeviceName.ifBlank { "Metrolist Bridge" }, color = colors.primary,
                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                if (scan && available) {
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        code(minOf(maxWidth, 260.dp))
                    }
                }
                if (phase != LinkPhase.COPY) {
                    Text(stringResource(description), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                }
                if (waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (phase != LinkPhase.COPY) {
                    if (scan || phase == LinkPhase.PAIRED) {
                        TextButton(onClick = ::proceed) { Text(primaryLabel) }
                    } else {
                        Button(onClick = ::proceed, modifier = Modifier.fillMaxWidth()) { Text(primaryLabel) }
                        if (retry || confirm) TextButton(onClick = finish) { Text(stringResource(Res.string.cancel)) }
                    }
                }
            }
        }
        return
    }
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            if (scan && available) {
                BoxWithConstraints(Modifier.fillMaxHeight().fillMaxWidth(.36f), contentAlignment = Alignment.Center) {
                    val side = minOf(maxWidth, maxHeight, 260.dp)
                    code(side)
                }
            }
            val align = if (scan && available) Alignment.Start else Alignment.CenterHorizontally
            val textAlign = if (align == Alignment.Start) TextAlign.Start else TextAlign.Center
            Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = align, verticalArrangement = Arrangement.spacedBy(15.dp)) {
                Text(state.localDeviceName.ifBlank { "Metrolist" }, color = colors.primary, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(title), fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, textAlign = textAlign)
                if (phase != LinkPhase.COPY) Text(stringResource(description), color = colors.onSurfaceVariant, fontSize = 18.sp, lineHeight = 25.sp, textAlign = textAlign)
                if (scan && available) Text(stringResource(Res.string.bridge_link_confirm), fontSize = 15.sp, lineHeight = 21.sp, textAlign = textAlign)
                if (waiting || (scan && !available && state.enabled)) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = ::proceed, enabled = phase != LinkPhase.COPY,
                        modifier = Modifier.focusRequester(focus).tvFocusHighlight(RoundedCornerShape(50)).heightIn(min = 48.dp)) {
                        Text(primaryLabel)
                    }
                    if (retry || confirm) OutlinedButton(onClick = finish) { Text(stringResource(Res.string.cancel)) }
                }
            }
        }
    }
}

@Composable
internal fun PhoneQuickLink(
    manager: DeviceConnectManager,
    directory: File,
    backup: suspend (File) -> Unit,
    close: () -> Unit,
) {
    val id = BridgeLinks.target
    val key = BridgeLinks.scannedKey
    val state by manager.state.collectAsState()
    val peer = state.peers.firstOrNull { it.id == id }
    val name = (peer?.name ?: BridgeLinks.label).removePrefix("♫ ").ifBlank { "Metrolist Bridge" }
    val scope = rememberCoroutineScope()
    var phase by remember(id, key) { mutableStateOf(LinkPhase.SCAN) }
    DisposableEffect(key, id) { onDispose { manager.endInvitation(key) } }
    LaunchedEffect(id, key) { if (state.enabled && peer == null) manager.rescan() }
    val busy = phase == LinkPhase.LINKING || phase == LinkPhase.COPY
    fun decline() {
        if (phase == LinkPhase.PAIRED) {
            phase = LinkPhase.LINKING
            scope.launch {
                try { withTimeoutOrNull(1500L) { manager.sendQrStep(id, "skip") } }
                catch (e: CancellationException) { throw e } catch (_: Exception) { }
                close()
            }
        } else if (!busy) close()
    }
    fun link() {
        phase = LinkPhase.LINKING
        scope.launch {
            try {
                manager.beginInvitation(key, id)
                if (peer?.state != DeviceConnectManager.PeerState.CONNECTED) {
                    manager.connectInvitation(id, BridgeLinks.address, name)
                }
                val ok = withTimeoutOrNull(16000L) {
                    while (!manager.sendQrStep(id, "link")) delay(150)
                    manager.qrStep.first { it == (id to "ready") }
                }
                phase = if (ok != null) LinkPhase.PAIRED else LinkPhase.ERROR
            } catch (e: CancellationException) { throw e } catch (_: Exception) { phase = LinkPhase.ERROR }
        }
    }
    fun copy() {
        phase = LinkPhase.COPY
        scope.launch {
            try {
                check(manager.sendQrStep(id, "copy"))
                val host = checkNotNull(peer).host
                withContext(Dispatchers.IO) {
                    check(directory.isDirectory || directory.mkdirs())
                    val file = File.createTempFile("transfer-", ".zip", directory)
                    try {
                        backup(file)
                        val sealed = BridgeProfile.seal(file, key)
                        try { BridgeProfile.send(host, sealed) } finally { sealed.fill(0) }
                    } finally { file.delete() }
                }
                phase = LinkPhase.DONE
            } catch (e: CancellationException) { throw e } catch (_: Exception) { phase = LinkPhase.FAILED }
        }
    }
    AlertDialog(onDismissRequest = ::decline,
        title = { Text(when (phase) {
            LinkPhase.SCAN -> stringResource(Res.string.bridge_link_direct, name)
            LinkPhase.LINKING -> stringResource(Res.string.bridge_link_busy)
            LinkPhase.PAIRED -> stringResource(Res.string.bridge_link_choose, name)
            LinkPhase.COPY -> stringResource(Res.string.bridge_link_copying)
            LinkPhase.ERROR -> stringResource(Res.string.bridge_link_tv)
            else -> stringResource(Res.string.bridge_link_ok)
        }) },
        text = {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Text(stringResource(when {
                !state.enabled -> Res.string.bridge_link_off
                phase == LinkPhase.ERROR -> Res.string.bridge_link_problem
                phase == LinkPhase.FAILED -> Res.string.bridge_link_copy_fail
                phase == LinkPhase.PAIRED -> Res.string.bridge_link_sensitive
                phase == LinkPhase.DONE -> Res.string.bridge_pair_done
                else -> Res.string.bridge_link_trust
            }))
        },
        confirmButton = {
            if (!busy) Button(onClick = {
                when (phase) {
                    LinkPhase.SCAN, LinkPhase.ERROR -> link()
                    LinkPhase.PAIRED -> copy()
                    else -> close()
                }
            }, enabled = state.enabled) {
                Text(stringResource(when (phase) {
                    LinkPhase.SCAN -> Res.string.bridge_link_approve
                    LinkPhase.ERROR -> Res.string.retry
                    LinkPhase.PAIRED -> Res.string.bridge_link_copy
                    else -> Res.string.bridge_link_finish
                }))
            }
        },
        dismissButton = {
            if (!busy && phase !in listOf(LinkPhase.DONE, LinkPhase.FAILED))
                TextButton(onClick = ::decline) { Text(stringResource(if (phase == LinkPhase.PAIRED) Res.string.bridge_link_skip else Res.string.cancel)) }
        })
}
