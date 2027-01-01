package com.metrolist.android.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.metrolist.android.backup.*
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.deviceconnect.TransferQr
import com.metrolist.shared.deviceconnect.localDeviceDisplayName
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
internal fun PhoneTransferButton(setup: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    FilledTonalButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Icon(MetrolistIcons.Outlined.Devices, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (setup) Res.string.bridge_receive_phone else Res.string.move_title),
            textAlign = TextAlign.Center)
    }
    if (open) MoveDialog(setup) { open = false }
}

@Composable
private fun MoveDialog(setup: Boolean, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val database = koinInject<MusicDatabase>()
    val scope = rememberCoroutineScope()
    var send by remember { mutableStateOf<Boolean?>(if (setup) false else null) }
    var usb by remember { mutableStateOf<Boolean?>(null) }
    var mask by remember { mutableIntStateOf(3) }
    var status by remember { mutableStateOf<MoveStatus?>(null) }
    var denied by remember { mutableStateOf(false) }
    val session = remember { PhoneMove(app, database) { status = it } }
    DisposableEffect(session) { onDispose { session.close() } }

    fun begin(code: String? = null) {
        status = MoveStatus.Working(0, -1)
        scope.launch {
            try {
                session.start(if (send == true) PhoneParts(mask) else null, usb == true, code)
            } catch (e: CancellationException) {
                if (isActive) status = MoveStatus.Failed
            } catch (e: Exception) {
                android.util.Log.w("PhoneMove", "Transfer failed (" + e.javaClass.simpleName + ")")
                status = MoveStatus.Failed
            }
        }
    }
    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.getStringExtra("code")?.let { code -> begin(code) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        denied = !it
        if (it) usb = false
    }
    val state = status
    val applying = state == MoveStatus.Applying
    fun back() {
        when {
            applying -> Unit
            state != null -> close()
            usb != null -> usb = null
            send != null && !setup -> send = null
            else -> close()
        }
    }
    Dialog(::back, DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false,
        securePolicy = SecureFlagPolicy.SecureOn, dismissOnBackPress = !applying,
    )) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.Center) {
            Surface(Modifier.widthIn(max = 440.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                val scroll = rememberScrollState()
                LaunchedEffect(send, usb, state?.javaClass) { scroll.scrollTo(0) }
                Column(
                    Modifier.verticalScroll(scroll).padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val title = when (state) {
                        is MoveStatus.Confirm -> Res.string.move_confirm
                        is MoveStatus.Finished -> Res.string.move_done
                        is MoveStatus.Working -> if (state.total < 0) Res.string.move_wait else Res.string.move_working
                        is MoveStatus.Ready -> if (usb == true) Res.string.move_usb else Res.string.move_wifi
                        MoveStatus.Applying -> Res.string.move_applying
                        MoveStatus.Failed -> Res.string.move_title
                        null -> when {
                            send == null -> Res.string.move_title
                            usb == null -> if (send == false) Res.string.bridge_receive_phone else Res.string.move_way
                            send == true -> Res.string.move_pick
                            usb == true -> Res.string.move_usb
                            else -> Res.string.move_wifi
                        }
                    }
                    Text(localDeviceDisplayName(), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                    Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    when (state) {
                        null -> when {
                            send == null -> {
                                Note(Res.string.move_intro)
                                Action(Res.string.move_send) { send = true }
                                Action(Res.string.move_receive, secondary = true) { send = false }
                            }
                            usb == null -> {
                                if (denied) Note(Res.string.device_connect_permission_needed)
                                Action(Res.string.move_wifi) {
                                    val required = AndroidDeviceConnect.requiredLocalNetworkPermission()
                                    if (required != null && !AndroidDeviceConnect.canUseLocalNetwork(app)) permission.launch(required)
                                    else usb = false
                                }
                                Action(Res.string.move_usb, secondary = true) { usb = true }
                                if (send == false) LegacyTransferButton()
                            }
                            send == true -> {
                                PartRows(mask) { mask = mask xor it }
                                if (usb == true) Note(Res.string.move_hint)
                                Action(if (usb == true) Res.string.move_start else Res.string.move_show, enabled = mask != 0) { begin() }
                            }
                            usb == true -> {
                                Note(Res.string.move_cable)
                                Action(Res.string.move_start) { begin() }
                            }
                            else -> {
                                Note(Res.string.move_camera)
                                Action(Res.string.bridge_scan) {
                                    scanner.launch(Intent(app, BridgeScannerActivity::class.java).putExtra("move", true))
                                }
                            }
                        }
                        is MoveStatus.Ready -> {
                            if (usb == true) {
                                Text(state.value, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                                Note(Res.string.move_cable)
                            } else {
                                BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    TransferQr(state.value, minOf(252.dp, maxWidth))
                                }
                                Note(Res.string.move_scan)
                            }
                        }
                        is MoveStatus.Confirm -> {
                            Text(state.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                            PartRows(state.parts.mask, state.count)
                            Note(if (state.parts.profile) Res.string.move_replace else Res.string.move_add)
                            Action(if (state.parts.profile) Res.string.bridge_pair_restart else Res.string.move_accept) {
                                state.reply.complete(true)
                            }
                        }
                        is MoveStatus.Working -> {
                            if (state.total > 0) {
                                LinearProgressIndicator(progress = { state.done.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
                                Text(state.done.toString() + " / " + state.total)
                            } else LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        MoveStatus.Applying -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        MoveStatus.Failed -> Note(Res.string.move_error)
                        is MoveStatus.Finished -> if (state.count > 0 || (send == true && mask == 16)) {
                            if (state.count == 0) Note(Res.string.move_empty)
                            else Text(stringResource(Res.string.move_songs) + " · " + state.count)
                        }
                    }
                    if (!applying) TextButton(::back, Modifier.fillMaxWidth()) {
                        Text(stringResource(when {
                            state is MoveStatus.Finished || state == MoveStatus.Failed -> Res.string.close
                            state == null && (usb != null || (send != null && !setup)) -> Res.string.back
                            else -> Res.string.cancel
                        }))
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(label: StringResource) {
    Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

@Composable
private fun Action(label: StringResource, secondary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)
    val text = stringResource(label)
    if (secondary) FilledTonalButton(click, modifier, enabled = enabled) { Text(text, textAlign = TextAlign.Center) }
    else Button(click, modifier, enabled = enabled) { Text(text, textAlign = TextAlign.Center) }
}

@Composable
private fun PartRows(mask: Int, count: Int = 0, toggle: ((Int) -> Unit)? = null) {
    val labels = listOf(Res.string.move_library, Res.string.move_prefs, Res.string.move_account,
        Res.string.move_subs, Res.string.move_songs)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            labels.forEachIndexed { index, label ->
                val bit = 1 shl index
                val checked = mask and bit != 0
                if (toggle != null || checked) {
                    val action = if (toggle == null) Modifier else Modifier.toggleable(checked, role = Role.Checkbox) { toggle(bit) }
                    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        if (toggle != null) Checkbox(checked, onCheckedChange = null)
                        else if (bit == 16) Text(count.toString(), color = MaterialTheme.colorScheme.primary)
                        else Icon(MetrolistIcons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
