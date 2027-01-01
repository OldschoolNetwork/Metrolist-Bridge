package com.metrolist.android.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.metrolist.android.BuildConfig
import com.metrolist.shared.deviceconnect.BridgeLinkButton
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.update.BRIDGE_REPOSITORY
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.*
import okhttp3.tls.HeldCertificate
import org.jetbrains.compose.resources.stringResource
import java.io.File
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit

// Per-install identity. Only fixed commands for this signed application are allowed.
private class TvInstallerConnection : AbsAdbConnectionManager() {
    private val identity = HeldCertificate.Builder().rsa2048().commonName("Metrolist Bridge").build()
    override fun getPrivateKey() = identity.keyPair.private
    override fun getCertificate() = identity.certificate
    override fun getDeviceName() = "Metrolist Bridge"
    init { setTimeout(60, TimeUnit.SECONDS) }

    @Suppress("DEPRECATION")
    fun install(context: Context, address: String, port: Int, pairing: Int?, code: String) {
        require(address.split('.').let { parts -> parts.size == 4 && parts.all { it.length in 1..3 && it.all(Char::isDigit) && it.toInt() in 0..255 } })
        require(InetAddress.getByName(address).isSiteLocalAddress && port in 1..65535)
        setApi(if (pairing == null) 28 else 31)
        if (pairing != null) {
            require(pairing in 1..65535 && code.matches(Regex("[0-9]{6}")))
            check(pair(address, pairing, code))
        }
        check(connect(address, port))
        val abi = openStream("shell:getprop ro.product.cpu.abi").use {
            it.openInputStream().bufferedReader().readLine()?.trim()
        }
        val asset = when (abi) {
            "armeabi-v7a" -> "Metrolist-Bridge-TV-arm32.apk"
            "arm64-v8a", "x86", "x86_64" -> "Metrolist.apk"
            else -> error("ABI")
        }
        val file = File.createTempFile("tv-", ".apk", context.cacheDir)
        try {
            val url = URL("https://github.com/$BRIDGE_REPOSITORY/releases/download/v${BuildConfig.VERSION_NAME}/$asset")
            val request = url.openConnection().apply { connectTimeout = 15000; readTimeout = 45000 }
            request.getInputStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buf)
                        if (count < 0) break
                        total += count
                        require(total <= 250L * 1024 * 1024)
                        out.write(buf, 0, count)
                    }
                }
            }
            val pm = context.packageManager
            val local = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            val apk = checkNotNull(pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES))
            require(apk.packageName == local.packageName && apk.versionCode == local.versionCode)
            require(!local.signatures.isNullOrEmpty() && local.signatures.contentEquals(apk.signatures))
            openStream("exec:cmd package install -r -S ${file.length()}").use { stream ->
                val out = stream.openOutputStream()
                file.inputStream().use { it.copyTo(out, 4096) }
                out.flush()
                check(stream.openInputStream().bufferedReader().readLine()?.startsWith("Success") == true)
            }
        } finally { file.delete() }
    }
}

@Composable
internal fun TvInstallerCard() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }
    var pairing by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf<Boolean?>(null) }
    Surface(Modifier.fillMaxWidth(), color = androidx.compose.ui.graphics.Color.Transparent) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Android TV  ·  Google TV", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Text(stringResource(Res.string.bridge_tv_install), style = MaterialTheme.typography.titleLarge)
            if (!expanded) {
                FilledTonalButton({ expanded = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(Res.string.connect)) }
                return@Column
            }
            Text(stringResource(Res.string.bridge_tv_guide), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(host, { host = it.trim().take(15) }, enabled = !busy, label = { Text("IP") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, enabled = !busy,
                label = { Text(stringResource(Res.string.bridge_tv_port)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(pairing, { pairing = it.filter(Char::isDigit).take(5) }, enabled = !busy,
                label = { Text(stringResource(Res.string.bridge_tv_pair_port)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (pairing.isNotEmpty()) OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) },
                visualTransformation = PasswordVisualTransformation(), enabled = !busy,
                label = { Text(stringResource(Res.string.bridge_pair_enter)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            success?.let {
                Text(stringResource(if (it) Res.string.bridge_tv_installed else Res.string.bridge_tv_install_error))
                if (it) BridgeLinkButton()
            }
            Button(onClick = {
                busy = true
                success = null
                val pin = code
                code = ""
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            TvInstallerConnection().use { it.install(context, host, port.toInt(), pairing.toIntOrNull(), pin) }
                        }
                        success = true
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { success = false }
                    finally { busy = false }
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !busy && host.isNotBlank() && port.isNotBlank() && (pairing.isEmpty() || code.length == 6)) {
                Text(stringResource(Res.string.bridge_tv_install))
            }
            TextButton({ expanded = false }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text(stringResource(Res.string.close)) }
        }
    }
}
