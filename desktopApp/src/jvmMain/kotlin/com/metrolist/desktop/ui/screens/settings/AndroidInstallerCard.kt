package com.metrolist.desktop.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.deviceconnect.AndroidTarget
import com.metrolist.desktop.deviceconnect.DebugAddress
import com.metrolist.desktop.deviceconnect.DesktopAdb
import com.metrolist.desktop.deviceconnect.InstallFailure
import com.metrolist.desktop.deviceconnect.InstallStep
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import java.awt.Desktop
import java.net.URI
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

// Owned by the settings screen, not a recycled list item.
internal class AndroidInstallerState(private val scope: CoroutineScope) {
    var executable by mutableStateOf(DesktopAdb.find(Settings.shared.desktopAdbExecutable))
        private set
    var expanded by mutableStateOf(false)
    var targets by mutableStateOf(emptyList<AndroidTarget>())
        private set
    var selected by mutableStateOf<AndroidTarget?>(null)
        private set
    var status by mutableStateOf<InstallStep?>(null)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var job by mutableStateOf<Job?>(null)
        private set

    fun chooseExecutable() {
        SwingUtilities.invokeLater {
            val picker = JFileChooser().apply {
                fileFilter = FileNameExtensionFilter("Android Debug Bridge (adb.exe)", "exe")
                fileSelectionMode = JFileChooser.FILES_ONLY
                isAcceptAllFileFilterUsed = false
            }
            if (picker.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                val file = picker.selectedFile
                if (file.isFile && file.name.equals("adb.exe", true)) {
                    scope.launch {
                        Settings.shared.desktopAdbExecutable = file.absolutePath
                        executable = file
                        selected = null
                        scan()
                    }
                }
            }
        }
    }

    private fun run(block: suspend (DesktopAdb) -> Unit) {
        if (job != null) return
        val adb = DesktopAdb(executable ?: return)
        status = InstallStep.CONNECTING
        progress = null
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                block(adb)
            } catch (e: CancellationException) {
                status = null
                throw e
            } catch (e: InstallFailure) {
                status = e.step
            } catch (_: Exception) {
                status = when (status) {
                    InstallStep.DOWNLOAD -> InstallStep.DOWNLOAD_FAILED
                    InstallStep.VERIFY -> InstallStep.INVALID_APK
                    InstallStep.INSTALLING -> InstallStep.INSTALL_FAILED
                    else -> InstallStep.CONNECTION_FAILED
                }
            } finally {
                progress = null
                job = null
            }
        }
        job?.start()
    }

    fun scan(address: DebugAddress? = null, pairingPort: Int? = null, code: String = "") = run { adb ->
        targets = emptyList()
        selected = null
        targets = if (address == null) adb.devices() else adb.connect(address, pairingPort, code)
        selected = targets.singleOrNull { it.ready && (address == null || it.serial == address.toString()) }
        status = if (targets.isEmpty()) InstallStep.OFFLINE else null
    }

    fun select(device: AndroidTarget?) {
        if (job != null || selected == device) return
        selected = device
        status = null
    }

    fun install() {
        val target = selected ?: return
        run { adb ->
            adb.install(target) { step, fraction ->
                status = step
                progress = fraction
            }
        }
    }
}

@Composable
private fun installMessage(step: InstallStep) = stringResource(
    when (step) {
        InstallStep.CONNECTING -> Res.string.bridge_adb_working
        InstallStep.DOWNLOAD -> Res.string.bridge_adb_download
        InstallStep.VERIFY -> Res.string.bridge_adb_verify
        InstallStep.INSTALLING -> Res.string.bridge_adb_installing
        InstallStep.DONE -> Res.string.bridge_adb_done
        InstallStep.UNAUTHORIZED -> Res.string.bridge_adb_unauthorized
        InstallStep.OFFLINE -> Res.string.bridge_adb_offline
        InstallStep.CONNECTION_FAILED -> Res.string.bridge_adb_failed
        InstallStep.DOWNLOAD_FAILED -> Res.string.bridge_adb_network
        InstallStep.INVALID_APK -> Res.string.bridge_adb_invalid
        InstallStep.STORAGE_FULL -> Res.string.bridge_adb_space
        InstallStep.VERSION_CONFLICT -> Res.string.bridge_adb_conflict
        InstallStep.INSTALL_FAILED -> Res.string.bridge_adb_error
    },
)

@Composable
internal fun AndroidInstallerCard(state: AndroidInstallerState) {
    val busy = state.job != null
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.bridge_adb_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(Res.string.bridge_adb_intro), style = MaterialTheme.typography.bodyMedium)
            if (!state.expanded) {
                Button(onClick = {
                    state.expanded = true
                    state.scan()
                }) { Text(stringResource(Res.string.bridge_adb_find)) }
                return@Column
            }
            if (state.executable == null) {
                Text(stringResource(Res.string.bridge_adb_missing))
                OutlinedButton(onClick = {
                    runCatching { Desktop.getDesktop().browse(URI("https://developer.android.com/tools/releases/platform-tools")) }
                }) { Text("Android SDK Platform-Tools") }
            } else {
                var wifi by remember { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(!wifi, { wifi = false; state.select(null) }, { Text("USB") }, enabled = !busy)
                    FilterChip(wifi, { wifi = true; state.select(null) }, { Text("Wi-Fi") }, enabled = !busy)
                }
                if (wifi) {
                    var address by remember { mutableStateOf("") }
                    var port by remember { mutableStateOf("") }
                    var code by remember { mutableStateOf("") }
                    val endpoint = DebugAddress.parse(address)
                    val pairing = port.isNotEmpty() || code.isNotEmpty()
                    val pairingPort = DebugAddress.parsePort(port)
                    Text(stringResource(Res.string.bridge_adb_wifi), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = address, onValueChange = { address = it.trim().take(21); state.select(null) },
                        label = { Text(stringResource(Res.string.device_connect_direct_address)) },
                        placeholder = { Text("192.168.1.50:5555") },
                        enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = port, onValueChange = { port = it.filter { ch -> ch in '0'..'9' }.take(5) },
                            label = { Text(stringResource(Res.string.bridge_tv_pair_port)) },
                            enabled = !busy, singleLine = true, modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = code, onValueChange = { code = it.filter { ch -> ch in '0'..'9' }.take(6) },
                            label = { Text(stringResource(Res.string.bridge_adb_code)) },
                            visualTransformation = PasswordVisualTransformation(),
                            enabled = !busy, singleLine = true, modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedButton(
                        enabled = !busy && endpoint != null && (!pairing || (pairingPort != null && code.length == 6)),
                        onClick = {
                            state.scan(endpoint, pairingPort, code)
                            code = ""
                            port = ""
                        },
                    ) { Text(stringResource(if (pairing) Res.string.bridge_adb_pair else Res.string.connect)) }
                } else {
                    Text(stringResource(Res.string.bridge_adb_usb), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(enabled = !busy, onClick = { state.scan() }) { Text(stringResource(Res.string.refresh)) }
                state.targets.forEach { device ->
                    val chosen = device == state.selected
                    Surface(
                        onClick = { state.select(device) },
                        enabled = device.ready && !busy,
                        color = if (chosen) colors.secondaryContainer else colors.surface,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = chosen, onClick = null, enabled = device.ready)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(device.model.ifEmpty { device.serial }, style = MaterialTheme.typography.titleMedium)
                                if (device.model.isNotEmpty()) Text(device.serial, style = MaterialTheme.typography.bodySmall)
                                if (!device.ready) Text(installMessage(
                                    if (device.status == "unauthorized") InstallStep.UNAUTHORIZED else InstallStep.OFFLINE,
                                ))
                            }
                        }
                    }
                }
                if (state.selected != null) {
                    Button(enabled = !busy, onClick = state::install) {
                        Text(stringResource(Res.string.bridge_adb_install))
                    }
                }
                if (busy) {
                    val fraction = state.progress
                    if (fraction == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    if (state.status == InstallStep.DOWNLOAD) {
                        TextButton(onClick = { state.job?.cancel() }) { Text(stringResource(Res.string.cancel)) }
                    }
                }
                state.status?.let { step ->
                    Text(installMessage(step), color = if (busy || step == InstallStep.DONE) colors.primary else colors.error)
                }
                Text(stringResource(Res.string.bridge_adb_permissions), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(enabled = !busy, onClick = state::chooseExecutable) { Text(stringResource(Res.string.bridge_adb_tool)) }
        }
    }
}
