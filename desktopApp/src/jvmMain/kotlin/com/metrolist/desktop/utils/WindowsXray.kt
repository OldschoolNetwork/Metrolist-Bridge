package com.metrolist.desktop.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import music.bridge.tunnel.TunnelServer
import java.io.File
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object WindowsXray {
    private const val DIGEST = "ae822a90c80378365c4656b6606b3f226d36aa7cd4c1255c37fb8f031fcab3eb"
    private const val HOST = "127.0.0.1"
    private const val PREFIX = "XRAY|"
    private val sessions = ConcurrentHashMap<Int, Session>()
    private val running = MutableStateFlow(false)
    val connected = running.asStateFlow()

    var selected: String? = null
        private set

    @Volatile
    var route: DesktopProxyProfile? = null
        private set

    // Fail closed if the selected engine cannot start. Never fall back to a direct connection silently.
    private val closed = DesktopProxyProfile(DesktopProxyMode.SOCKS5, "127.0.0.1:1")

    private val executable by lazy {
        val directory = System.getProperty("compose.application.resources.dir")
        val candidates = if (directory != null) {
            listOf(File(directory, "xray.exe"), File(directory, "windows/xray.exe"))
        } else {
            listOf(
                File("desktopApp/src/desktopMain/resources/windows/xray.exe"),
                File("src/desktopMain/resources/windows/xray.exe"),
            )
        }
        val file = candidates.first { it.isFile }.absoluteFile
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use {
            val buffer = ByteArray(65536)
            while (true) {
                val count = it.read(buffer)
                if (count == -1) break
                hash.update(buffer, 0, count)
            }
        }
        check(HexFormat.of().formatHex(hash.digest()) == DIGEST)
        Runtime.getRuntime().addShutdownHook(Thread { sessions.values.forEach { it.close() } })
        val original = Authenticator.getDefault()
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                if (requestingProtocol == "SOCKS5" && requestingSite?.hostAddress == HOST) {
                    sessions[requestingPort]?.let { return PasswordAuthentication("bridge", it.password.toCharArray()) }
                }
                return original?.requestPasswordAuthenticationInstance(
                    requestingHost, requestingSite, requestingPort, requestingProtocol,
                    requestingPrompt, requestingScheme, requestingURL, requestorType,
                )
            }
        })
        file
    }

    fun preference(server: TunnelServer, previous: DesktopProxyProfile): String =
        PREFIX + server.key + "|" + previous.serialize()

    // Called once before the desktop HTTP clients are built.
    fun load(value: String): String {
        if (!value.startsWith(PREFIX)) return value
        val settings = value.removePrefix(PREFIX)
        val key = settings.substringBefore('|')
        selected = key
        route = closed
        runCatching {
            val server = WindowsSubscriptions.read().asSequence().flatMap { it.servers }.first { it.key == key }
            val session = start(server)
            route = session.profile
            running.value = true
            session.process.onExit().thenRun {
                route = closed
                running.value = false
                session.close()
            }
        }
        return settings.substringAfter('|', "")
    }

    suspend fun test(server: TunnelServer): Long? =
        withContext(Dispatchers.IO) {
            try {
                start(server).use { DesktopBridgeProxy.test(it.profile) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    private class Session(val port: Int, val password: String, val process: Process) : AutoCloseable {
        val profile = DesktopProxyProfile(DesktopProxyMode.SOCKS5, HOST + ":" + port)

        override fun close() {
            sessions.remove(port, this)
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun start(server: TunnelServer): Session {
        val exe = executable
        val port = ServerSocket(0, 1, InetAddress.getByName(HOST)).use { it.localPort }
        val password = UUID.randomUUID().toString()
        val config = buildJsonObject {
            putJsonObject("log") {
                put("access", "none")
                put("error", "none")
                put("loglevel", "none")
            }
            putJsonArray("inbounds") {
                addJsonObject {
                    put("listen", HOST)
                    put("protocol", "socks")
                    put("port", port)
                    putJsonObject("settings") {
                        put("auth", "password")
                        put("udp", false)
                        putJsonArray("accounts") {
                            addJsonObject {
                                put("user", "bridge")
                                put("pass", password)
                            }
                        }
                    }
                }
            }
            putJsonArray("outbounds") { add(Json.parseToJsonElement(server.outbound)) }
        }
        // Never put subscription data in config files, command arguments, environment variables or logs.
        val process = ProcessBuilder(exe.path, "run", "-format", "json", "-config", "stdin:")
            .directory(exe.parentFile)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val session = Session(port, password, process)
        try {
            check(sessions.putIfAbsent(port, session) == null)
            process.outputStream.use { it.write(config.toString().encodeToByteArray()) }
            val address = InetSocketAddress(HOST, port)
            repeat(80) {
                check(!process.waitFor(50, TimeUnit.MILLISECONDS))
                val ready = runCatching {
                    Socket(Proxy.NO_PROXY).use { socket ->
                        socket.connect(address, 100)
                        socket.soTimeout = 500
                        socket.getOutputStream().write(byteArrayOf(5, 1, 2))
                        val input = socket.getInputStream()
                        input.read() == 5 && input.read() == 2
                    }
                }.getOrDefault(false)
                if (ready && process.isAlive) return session
            }
            error("Xray startup timeout")
        } catch (error: Throwable) {
            session.close()
            throw error
        }
    }
}
