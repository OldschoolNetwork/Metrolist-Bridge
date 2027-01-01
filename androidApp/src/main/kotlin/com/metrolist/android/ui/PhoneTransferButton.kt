package com.metrolist.android.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.metrolist.android.backup.BackupRestoreManager
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.deviceconnect.QuickLinkReceiver
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import java.io.File
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
internal fun PhoneTransferButton() {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        open = granted
    }
    FilledTonalButton(
        onClick = {
            val required = AndroidDeviceConnect.requiredLocalNetworkPermission()
            if (required != null && !AndroidDeviceConnect.canUseLocalNetwork(context)) {
                permission.launch(required)
            } else {
                open = true
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Icon(MetrolistIcons.Outlined.Devices, contentDescription = null)
        Text(stringResource(Res.string.bridge_receive_phone), Modifier.padding(start = 10.dp))
    }
    if (denied) {
        AlertDialog(
            onDismissRequest = { denied = false },
            text = { Text(stringResource(Res.string.device_connect_permission_needed)) },
            confirmButton = {
                TextButton(onClick = {
                    denied = false
                    val intent = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                    if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
                }) { Text(stringResource(Res.string.shortcut_open_settings)) }
            },
            dismissButton = { TextButton(onClick = { denied = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
    if (!open) return

    val app = context.applicationContext
    val database = koinInject<MusicDatabase>()
    val backup = remember(database) { BackupRestoreManager(app, database) }
    val manager = AndroidDeviceConnect.manager
    var starting by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    val enabled = Settings.shared.deviceConnectEnabled
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        try {
            manager.restoreIfEnabled(app, AndroidDeviceConnect.canUseLocalNetwork(app))
            failed = !manager.state.value.serverRunning
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            starting = false
        }
    }
    Dialog(
        onDismissRequest = { if (!applying) open = false },
        properties = DialogProperties(
            dismissOnBackPress = !applying,
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.SecureOn,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.Center) {
            if (!enabled || failed || starting) {
                Surface(shape = MaterialTheme.shapes.extraLarge) {
                    Column(
                        Modifier.widthIn(max = 420.dp).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when {
                            !enabled -> {
                                Text(stringResource(Res.string.bridge_link_off))
                                Button(onClick = { Settings.shared.deviceConnectEnabled = true }) {
                                    Text(stringResource(Res.string.device_connect_enable))
                                }
                            }
                            failed -> Text(stringResource(Res.string.bridge_link_problem))
                            else -> CircularProgressIndicator()
                        }
                        TextButton(onClick = { open = false }) { Text(stringResource(Res.string.cancel)) }
                    }
                }
            } else {
                QuickLinkReceiver(
                    manager = manager,
                    directory = File(app.noBackupFilesDir, "bridge-transfer"),
                    restore = { file, sender ->
                        applying = true
                        try {
                            backup.restore(file, profile = true, qrSender = sender).getOrThrow()
                        } finally {
                            applying = false
                        }
                    },
                    onboarding = false,
                    phone = true,
                    finish = { open = false },
                )
            }
        }
    }
}
