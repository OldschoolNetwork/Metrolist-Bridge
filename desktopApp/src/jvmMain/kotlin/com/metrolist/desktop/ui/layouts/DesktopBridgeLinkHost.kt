package com.metrolist.desktop.ui.layouts

import androidx.compose.runtime.Composable
import com.metrolist.desktop.backup.DesktopBackupRestoreManager
import com.metrolist.desktop.deviceconnect.DesktopDeviceConnect
import com.metrolist.shared.deviceconnect.BridgeLinkHost
import com.metrolist.shared.deviceconnect.BridgeProfile
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun profilePath(save: Boolean): File? {
    val dialog = FileDialog(null as Frame?, "Metrolist Bridge", if (save) FileDialog.SAVE else FileDialog.LOAD)
    try {
        dialog.file = if (save) "Metrolist-Bridge.mbg" else "*.mbg"
        dialog.isVisible = true
        return dialog.file?.let { File(dialog.directory, it) }
    } finally { dialog.dispose() }
}

@Composable
internal fun DesktopBridgeLinkHost() {
    BridgeLinkHost(
        manager = DesktopDeviceConnect.manager,
        directory = File(System.getProperty("user.home"), ".metrolist/bridge-transfer"),
        backup = { DesktopBackupRestoreManager.backup(it).getOrThrow() },
        restoreLinked = { file, _ -> withContext(Dispatchers.IO) {
            DesktopBackupRestoreManager.stageRestoreAndRestart(file) { file.delete() }.getOrThrow()
        } },
        restore = { file -> withContext(Dispatchers.IO) {
            DesktopBackupRestoreManager.stageRestoreAndRestart(file) { file.delete() }.getOrThrow()
        } },
        saveFile = { bytes ->
            profilePath(true)?.let { file -> withContext(Dispatchers.IO) { file.writeBytes(bytes); true } } ?: false
        },
        openFile = {
            profilePath(false)?.let { file -> withContext(Dispatchers.IO) { BridgeProfile.load(file.inputStream()) } }
        },
    )
}
