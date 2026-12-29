package com.metrolist.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.metrolist.android.backup.BackupRestoreManager
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.settings.Settings
import com.metrolist.android.ui.screens.WaveFeedback
import com.metrolist.android.ui.screens.WaveLanguages
import com.metrolist.shared.deviceconnect.BridgeLinkHost
import com.metrolist.shared.deviceconnect.BridgeProfile
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun AndroidBridgeLinkHost(onboardingNext: (() -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val database = koinInject<MusicDatabase>()
    val backup = remember(database) { BackupRestoreManager(context, database) }
    val pending = remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        pending.value?.complete(it)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pending.value?.complete(it) }
    suspend fun pick(save: Boolean): Uri? {
        val result = CompletableDeferred<Uri?>()
        pending.value = result
        return try {
            if (save) create.launch("Metrolist-Bridge.mbg") else open.launch(arrayOf("*/*"))
            result.await()
        } finally { pending.value = null }
    }
    val tv = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.getStringExtra("code")?.let(Uri::parse)
        if (uri?.scheme == "metrolist-bridge" && uri.host == "pair") {
            uri.getQueryParameter("id")?.let { id ->
                com.metrolist.shared.deviceconnect.BridgeLinks.scan(id, uri.getQueryParameter("key").orEmpty(),
                    uri.getQueryParameter("address").orEmpty(), uri.getQueryParameter("name").orEmpty())
            }
        }
    }
    if (!tv && com.metrolist.shared.deviceconnect.BridgeLinks.launchScanner) {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            com.metrolist.shared.deviceconnect.BridgeLinks.launchScanner = false
            scanner.launch(android.content.Intent(context, BridgeScannerActivity::class.java))
        }
    }
    CompositionLocalProvider(com.metrolist.shared.ui.LocalIsTv provides tv) {
    BridgeLinkHost(
        manager = AndroidDeviceConnect.manager,
            onboardingNext = onboardingNext,
            restoreLinked = { file, sender -> backup.restore(file, profile = true, qrSender = sender).getOrThrow() },
        scanQr = if (tv) null else ({ scanner.launch(android.content.Intent(context, BridgeScannerActivity::class.java)) }),
        directory = File(context.noBackupFilesDir, "bridge-transfer"),
        backup = {
            if (Settings.shared.bridgeWaveExclusions.isEmpty()) {
                Settings.shared.bridgeWaveExclusions = kotlinx.serialization.json.Json.encodeToString(WaveFeedback.rows(context))
            }
            if (Settings.shared.bridgeWaveLanguageFilter.isEmpty()) WaveLanguages.load(context).save(context)
            backup.backup(it, profile = true).getOrThrow()
        },
        restore = { backup.restore(it, profile = true).getOrThrow() },
        saveFile = { bytes ->
            pick(true)?.let { uri -> withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                true
            } } ?: false
        },
        openFile = {
            pick(false)?.let { uri -> withContext(Dispatchers.IO) {
                BridgeProfile.load(checkNotNull(context.contentResolver.openInputStream(uri)))
            } }
        },
    )
}
}
