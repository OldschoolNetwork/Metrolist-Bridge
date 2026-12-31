package com.metrolist.desktop.utils

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

internal enum class DesktopProxyMode {
    SYSTEM,
    DIRECT,
    VPN,
    TOR,
    SOCKS5,
    HTTP,
    ;

    val custom: Boolean get() = this == SOCKS5 || this == HTTP
}

internal data class DesktopProxyProfile(
    val mode: DesktopProxyMode,
    val endpoint: String,
) {
    // Accept only host:port or [IPv6]:port. In particular, never persist credentials from pasted URLs.
    private val address =
        runCatching {
            val uri = URI("http://$endpoint")
            require(uri.rawAuthority == endpoint && uri.rawUserInfo == null && uri.port in 1..65535)
            val host = requireNotNull(uri.host).removeSurrounding("[", "]")
            InetSocketAddress.createUnresolved(host, uri.port)
        }.getOrNull()

    val valid: Boolean get() = when (mode) {
        DesktopProxyMode.VPN -> endpoint.length in 1..256 && !endpoint.startsWith('/') &&
            !endpoint.startsWith('-') && endpoint.none { it.isISOControl() || it in "\"|" }
        DesktopProxyMode.TOR -> (endpoint.toIntOrNull() ?: 0) in 1..65535
        else -> !mode.custom || address != null
    }

    fun serialize(): String {
        require(valid)
        return mode.name + "|" + if (mode.custom || mode == DesktopProxyMode.VPN || mode == DesktopProxyMode.TOR) endpoint else ""
    }

    fun proxy(): Proxy =
        when (mode) {
            DesktopProxyMode.TOR -> Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", endpoint.toInt()))
            DesktopProxyMode.HTTP -> Proxy(Proxy.Type.HTTP, checkNotNull(address))
            DesktopProxyMode.SOCKS5 -> Proxy(Proxy.Type.SOCKS, checkNotNull(address))
            else -> Proxy.NO_PROXY
        }

    companion object {
        fun parse(value: String): DesktopProxyProfile {
            val mode = DesktopProxyMode.entries.firstOrNull { it.name == value.substringBefore('|') } ?: DesktopProxyMode.SYSTEM
            val profile = DesktopProxyProfile(mode, value.substringAfter('|', ""))
            return if (profile.valid) profile else DesktopProxyProfile(DesktopProxyMode.SYSTEM, "")
        }
    }
}

internal object DesktopBridgeProxy {
    private val system = ProxySelector.getDefault()

    @Volatile
    var active = DesktopProxyProfile.parse("")
        private set

    // OkHttp snapshots the selector at construction. Install before any client can be created.
    fun install() {
        ProxySelector.setDefault(Selector { WindowsXray.route ?: active })
    }

    var paused = false
        private set
    var vpnFailed = false
        private set

    fun load(value: String, connect: Boolean) {
        paused = !connect && value.isNotEmpty() && !value.startsWith("DIRECT|")
        if (paused) {
            active = DesktopProxyProfile(DesktopProxyMode.DIRECT, "")
            return
        }
        active = DesktopProxyProfile.parse(WindowsXray.load(value))
        if (WindowsXray.selected == null && active.mode == DesktopProxyMode.VPN) {
            // Use the saved RAS profile. Never pass credentials or invoke a shell.
            val connected = runCatching {
                val system = requireNotNull(System.getenv("SystemRoot"))
                val process = ProcessBuilder(java.io.File(system, "System32/rasdial.exe").absolutePath, active.endpoint)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
                !process.isAlive && process.exitValue() == 0
            }.getOrDefault(false)
            if (!connected) {
                vpnFailed = true
                active = DesktopProxyProfile(DesktopProxyMode.SOCKS5, "127.0.0.1:1")
            }
        }
    }

    private class Selector(
        val profile: () -> DesktopProxyProfile,
    ) : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val current = profile()
            if (current.mode == DesktopProxyMode.SYSTEM) return system?.select(uri) ?: listOf(Proxy.NO_PROXY)
            // Never re-proxy the TCP connection to the proxy itself, or local Cast/Device Connect.
            if (uri.scheme !in setOf("https", "http", "wss", "ws") || isLocal(uri.host)) return listOf(Proxy.NO_PROXY)
            return listOf(current.proxy())
        }

        override fun connectFailed(
            uri: URI,
            sa: SocketAddress,
            ioe: IOException,
        ) {
            if (profile().mode == DesktopProxyMode.SYSTEM) system?.connectFailed(uri, sa, ioe)
        }

        private fun isLocal(host: String?): Boolean {
            val name = host?.removeSurrounding("[", "]")?.lowercase()?.trimEnd('.') ?: return true
            if (name == "localhost" || name.endsWith(".localhost") || name.endsWith(".local")) return true
            // Do not leak public hostnames to local DNS before the SOCKS5 handshake.
            if (':' !in name && !name.all { it.isDigit() || it == '.' }) return false
            val ip = runCatching { InetAddress.getByName(name) }.getOrNull() ?: return false
            return ip.isLoopbackAddress || ip.isAnyLocalAddress || ip.isLinkLocalAddress ||
                ip.isSiteLocalAddress || ip.isMulticastAddress ||
                (ip.address.size == 16 && (ip.address.first().toInt() and 0xfe) == 0xfc)
        }
    }

    suspend fun test(profile: DesktopProxyProfile): Long? =
        withContext(Dispatchers.IO) {
            val client =
                OkHttpClient
                    .Builder()
                    .proxySelector(Selector { profile })
                    .followRedirects(false)
                    .callTimeout(12, TimeUnit.SECONDS)
                    .build()
            val request = Request.Builder().url("https://music.youtube.com/generate_204").build()
            try {
                val started = System.nanoTime()
                client.newCall(request).execute().use { response ->
                    if (response.code == 204) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) else null
                }
            } catch (_: IOException) {
                null
            } finally {
                client.connectionPool.evictAll()
            }
        }
}
