package com.metrolist.desktop.deviceconnect

import com.android.apksig.ApkVerifier
import com.metrolist.desktop.update.GitHubDesktopRelease
import com.metrolist.desktop.update.copyVerifiedUpdate
import com.metrolist.desktop.update.parseGitHubSHA256
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.update.BRIDGE_REPOSITORY
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal data class AndroidTarget(
    val serial: String,
    val model: String,
    val status: String,
    val transport: String?,
) {
    val ready get() = status == "device"
    val selector get() = if (transport != null) listOf("-t", transport) else listOf("-s", serial)
}

internal data class DebugAddress(val host: String, val port: Int) {
    override fun toString() = "$host:$port"

    companion object {
        fun parse(input: String): DebugAddress? {
            val address = input.trim()
            val host = address.substringBefore(':')
            val octets = host.split('.')
            if (octets.size != 4 || octets.any { part ->
                    part.length !in 1..3 || part.any { it !in '0'..'9' } ||
                        part.toInt() > 255 || part.toInt().toString() != part
                }) return null
            val port = parsePort(address.substringAfter(':', "5555")) ?: return null
            return DebugAddress(host, port)
        }

        fun parsePort(value: String): Int? =
            value.takeIf { it.length in 1..5 && it.all { ch -> ch in '0'..'9' } }
                ?.toIntOrNull()?.takeIf { it in 1..65535 }
    }
}

internal enum class InstallStep {
    CONNECTING, DOWNLOAD, VERIFY, INSTALLING, DONE, UNAUTHORIZED, OFFLINE, CONNECTION_FAILED,
    DOWNLOAD_FAILED, INVALID_APK, STORAGE_FULL, VERSION_CONFLICT, INSTALL_FAILED,
}

internal class InstallFailure(val step: InstallStep) : IOException(step.name)

internal fun parseAdbDevices(output: String): List<AndroidTarget> =
    output.lineSequence().mapNotNull { line ->
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size < 2 || fields[1] !in setOf("device", "unauthorized", "offline", "recovery", "bootloader")) return@mapNotNull null
        val serial = fields.first()
        if (serial.startsWith("-") || serial.length > 256) return@mapNotNull null
        val model = fields.firstOrNull { it.startsWith("model:") }?.substringAfter(':')?.replace('_', ' ').orEmpty()
        val transport = fields.firstOrNull { it.startsWith("transport_id:") }?.substringAfter(':')?.toLongOrNull()?.toString()
        AndroidTarget(serial, model, fields[1], transport)
    }.toList()

internal fun bridgeApkName(abis: String, characteristics: String): String {
    val supported = abis.trim().split(',').map { it.trim() }
    val television = characteristics.trim().split(',').any { it.trim() in setOf("tv", "television") }
    return if (television && "armeabi-v7a" in supported && supported.none { it in setOf("arm64-v8a", "x86", "x86_64") }) {
        "Metrolist-Bridge-TV-arm32.apk"
    } else {
        "Metrolist.apk"
    }
}

internal fun installResponse(output: String): InstallStep = when {
    "INSTALL_FAILED_INSUFFICIENT_STORAGE" in output -> InstallStep.STORAGE_FULL
    "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in output || "INSTALL_FAILED_VERSION_DOWNGRADE" in output ||
        "INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES" in output -> InstallStep.VERSION_CONFLICT
    "unauthorized" in output -> InstallStep.UNAUTHORIZED
    "offline" in output || "not found" in output -> InstallStep.OFFLINE
    output.lineSequence().any { it.trim() == "Success" } -> InstallStep.DONE
    else -> InstallStep.INSTALL_FAILED
}

internal fun interface AdbCommand {
    suspend fun execute(args: List<String>, timeout: Long, input: String?, installing: Boolean): String
}

internal class DesktopAdb(
    private val command: AdbCommand,
    private val fetch: suspend (String, File, (InstallStep, Float?) -> Unit) -> Unit = BridgeAndroidRelease::download,
) {
    constructor(executable: File) : this(PlatformTools(executable))

    companion object {
        fun find(saved: String): File? {
            val roots = listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT")) +
                listOfNotNull(System.getenv("LOCALAPPDATA")?.let { "$it/Android/Sdk" })
            val candidates = listOf(File(saved)) + roots.map { File(it, "platform-tools/adb.exe") } +
                System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
                    .map { File(it.trim('"')) }.filter { it.isAbsolute }.map { File(it, "adb.exe") }
            return candidates.firstOrNull { it.isAbsolute && it.name.equals("adb.exe", true) && it.isFile }
        }
    }

    private suspend fun runAdb(
        args: List<String>,
        timeout: Long = 20,
        input: String? = null,
        installing: Boolean = false,
    ): String = command.execute(args, timeout, input, installing)

    suspend fun devices(): List<AndroidTarget> = parseAdbDevices(runAdb(listOf("devices", "-l")))

    suspend fun connect(address: DebugAddress, pairingPort: Int?, code: String): List<AndroidTarget> {
        if (pairingPort != null) {
            require(pairingPort in 1..65535 && code.matches(Regex("[0-9]{6}")))
            // Pass the short-lived pairing code through stdin, never via the process command line.
            val answer = runAdb(listOf("pair", "${address.host}:$pairingPort"), 45, code)
            if (!answer.contains("Successfully paired", ignoreCase = true)) throw InstallFailure(InstallStep.CONNECTION_FAILED)
        }
        val reply = runAdb(listOf("connect", address.toString()), 35)
        val targets = devices()
        if (targets.none { it.serial == address.toString() } && !reply.contains("connected to $address")) {
            throw InstallFailure(InstallStep.CONNECTION_FAILED)
        }
        return targets
    }

    suspend fun install(target: AndroidTarget, report: (InstallStep, Float?) -> Unit) {
        require(target.ready)
        if (target !in devices()) throw InstallFailure(InstallStep.OFFLINE)
        val abis = runAdb(target.selector + listOf("shell", "getprop", "ro.product.cpu.abilist"))
        val characteristics = runAdb(target.selector + listOf("shell", "getprop", "ro.build.characteristics"))
        val asset = bridgeApkName(abis, characteristics)
        report(InstallStep.DOWNLOAD, 0f)
        val temp = Files.createTempFile("metrolist-bridge-", ".apk").toFile()
        try {
            fetch(asset, temp, report)
            if (target !in devices()) throw InstallFailure(InstallStep.OFFLINE)
            report(InstallStep.INSTALLING, null)
            val result = runAdb(target.selector + listOf("install", "-r", temp.absolutePath), 240, installing = true)
            val step = installResponse(result)
            if (step != InstallStep.DONE) throw InstallFailure(step)
            report(step, null)
        } finally {
            if (!temp.delete()) temp.deleteOnExit()
        }
    }
}

private class PlatformTools(private val executable: File) : AdbCommand {
    override suspend fun execute(
        args: List<String>,
        timeout: Long,
        input: String?,
        installing: Boolean,
    ): String = runInterruptible(Dispatchers.IO) {
        val process = ProcessBuilder(listOf(executable.absolutePath) + args).redirectErrorStream(true).start()
        val output = CompletableFuture.supplyAsync {
            process.inputStream.bufferedReader().use { it.readText().take(65536) }
        }
        try {
            process.outputStream.bufferedWriter().use { writer ->
                if (input != null) {
                    writer.write(input)
                    writer.newLine()
                }
            }
            if (!process.waitFor(timeout, TimeUnit.SECONDS)) throw InstallFailure(
                if (installing) InstallStep.INSTALL_FAILED else InstallStep.CONNECTION_FAILED,
            )
            val response = output.get(5, TimeUnit.SECONDS)
            if (process.exitValue() != 0) {
                val step = installResponse(response)
                throw InstallFailure(when {
                    step == InstallStep.DONE -> InstallStep.INSTALL_FAILED
                    !installing && step == InstallStep.INSTALL_FAILED -> InstallStep.CONNECTION_FAILED
                    else -> step
                })
            }
            response
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

internal object BridgeAndroidRelease {
    private const val SIGNER = "02ad3a37c61a02322092e34b988d80c3f7bb8660952b99adb43f431d474101c5"
    private const val MAX_BYTES = 320L * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy {
        sharedOkHttpClient.newBuilder().followSslRedirects(false)
            .callTimeout(5, TimeUnit.MINUTES).readTimeout(45, TimeUnit.SECONDS).build()
    }

    fun verifySigner(file: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        val verified = try {
            ApkVerifier.Builder(file).build().verify()
        } catch (_: Exception) {
            throw InstallFailure(InstallStep.INVALID_APK)
        }
        val cert = verified.signerCertificates.singleOrNull()
        if (!verified.isVerified || cert == null || HexFormat.of().formatHex(digest.digest(cert.encoded)) != SIGNER) {
            throw InstallFailure(InstallStep.INVALID_APK)
        }
    }

    suspend fun download(name: String, destination: File, report: (InstallStep, Float?) -> Unit) =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("https://api.github.com/repos/$BRIDGE_REPOSITORY/releases/latest").build()
            val release = http.newCall(request).execute().use {
                if (!it.isSuccessful) throw InstallFailure(InstallStep.DOWNLOAD_FAILED)
                json.decodeFromString<GitHubDesktopRelease>(it.body.string())
            }
            val asset = release.assets.singleOrNull { it.name == name && it.state == "uploaded" }
                ?: throw InstallFailure(InstallStep.DOWNLOAD_FAILED)
            val expected = "https://github.com/$BRIDGE_REPOSITORY/releases/download/${release.tagName}/$name"
            if (release.draft || release.prerelease || asset.downloadUrl != expected || asset.size !in 1..MAX_BYTES) {
                throw InstallFailure(InstallStep.INVALID_APK)
            }
            val hash = try {
                parseGitHubSHA256(asset.digest)
            } catch (_: IllegalArgumentException) {
                throw InstallFailure(InstallStep.INVALID_APK)
            }
            http.newCall(Request.Builder().url(expected).build()).execute().use { response ->
                if (!response.isSuccessful) throw InstallFailure(InstallStep.DOWNLOAD_FAILED)
                response.body.byteStream().use { input ->
                    destination.outputStream().buffered().use { output ->
                        var lastProgress = -1
                        try {
                            copyVerifiedUpdate(input, output, asset.size, hash) { percent ->
                                if (percent != lastProgress) {
                                    lastProgress = percent
                                    report(InstallStep.DOWNLOAD, percent / 100f)
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: IllegalStateException) {
                            throw InstallFailure(InstallStep.INVALID_APK)
                        }
                    }
                }
            }
            report(InstallStep.VERIFY, null)
            verifySigner(destination)
        }
}
