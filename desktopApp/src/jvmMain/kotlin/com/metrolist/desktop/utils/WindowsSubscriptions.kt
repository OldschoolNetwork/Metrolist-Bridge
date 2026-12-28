package com.metrolist.desktop.utils

import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import music.bridge.tunnel.MAX_LINK
import music.bridge.tunnel.MAX_SERVERS
import music.bridge.tunnel.SubscriptionProfiles
import music.bridge.tunnel.TunnelServer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

internal class WindowsSubscription(
    val title: String,
    val source: String,
    val servers: List<TunnelServer>,
) {
    val id = source.ifEmpty { servers.first().key }
}

internal object WindowsSubscriptions {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_DOWNLOAD = 1024L * 1024
    private val file: Path
        get() = Path.of(checkNotNull(System.getenv("LOCALAPPDATA")), "Metrolist", "bridge", "subscriptions.dpapi")

    private val downloader by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .followSslRedirects(false)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    fun import(title: String, link: String): WindowsSubscription {
        val input = link.trim()
        require(input.length in 1..MAX_LINK)
        val url = input.toHttpUrlOrNull()
        val servers =
            if (url == null) {
                listOfNotNull(SubscriptionProfiles.parse(input))
            } else {
                require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
                val request = Request.Builder().url(url).header("User-Agent", "MetrolistBridge/1.0 (Xray)").build()
                downloader.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException()
                    val source = response.body.source()
                    require(!source.request(MAX_DOWNLOAD + 1))
                    SubscriptionProfiles.parseList(source.readUtf8())
                }
            }
        require(servers.size in 1..MAX_SERVERS)
        val name = SubscriptionProfiles.display(title).ifBlank { url?.host ?: servers.first().title }
        return WindowsSubscription(name, url?.toString().orEmpty(), servers)
    }

    fun read(): List<WindowsSubscription> {
        val path = file
        if (Files.notExists(path)) return emptyList()
        require(Files.size(path) in 1L..(MAX_BYTES + 65536L))
        val bytes = Crypt32Util.cryptUnprotectData(Files.readAllBytes(path))
        val data = try {
            Json.parseToJsonElement(bytes.decodeToString()).jsonArray
        } finally {
            bytes.fill(0)
        }
        return data.map {
            val fields = it.jsonObject
            val links = fields.getValue("links").jsonArray
            require(links.size in 1..MAX_SERVERS)
            WindowsSubscription(
                fields.getValue("title").jsonPrimitive.content,
                fields.getValue("source").jsonPrimitive.content,
                links.map { link -> requireNotNull(SubscriptionProfiles.parse(link.jsonPrimitive.content)) },
            )
        }
    }

    fun write(groups: List<WindowsSubscription>) {
        val json = buildJsonArray {
            for (group in groups) {
                addJsonObject {
                    put("title", group.title)
                    put("source", group.source)
                    putJsonArray("links") { group.servers.forEach { add(it.link) } }
                }
            }
        }
        val bytes = json.toString().encodeToByteArray()
        val sealed = try {
            require(bytes.size <= MAX_BYTES)
            Crypt32Util.cryptProtectData(bytes)
        } finally {
            bytes.fill(0)
        }
        val path = file
        Files.createDirectories(path.parent)
        val temp = Files.createTempFile(path.parent, "bridge-", ".tmp")
        try {
            Files.write(temp, sealed)
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
