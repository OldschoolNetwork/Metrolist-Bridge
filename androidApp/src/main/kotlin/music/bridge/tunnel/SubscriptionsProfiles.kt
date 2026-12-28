package music.bridge.tunnel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import java.net.URI
import java.net.URLDecoder

internal const val MAX_LINK = 8192
internal const val MAX_SERVERS = 512

// Only save share links. Rebuild the outbound from known fields on every load.
internal class TunnelServer(
    val link: String,
    val title: String,
    val protocol: String,
    val outbound: String,
    val key: String,
) {
    companion object {
        // Saved selections and single-link group IDs use the original nested serialization.
        // Keep those IDs stable across upgrades without sending the removed schema to Xray.
        fun selectionKey(
            outbound: JsonObject,
            credentials: JsonObject,
            userBased: Boolean,
        ): String {
            val settings = outbound.getValue("settings").jsonObject
            val legacy =
                buildJsonObject {
                    putJsonArray(if (userBased) "vnext" else "servers") {
                        addJsonObject {
                            put("address", settings.getValue("address"))
                            put("port", settings.getValue("port"))
                            if (userBased) {
                                putJsonArray("users") { add(credentials) }
                            } else {
                                credentials.forEach { (name, value) -> put(name, value) }
                            }
                        }
                    }
                }
            return JsonObject(outbound + ("settings" to legacy))
                .toString()
                .encodeUtf8()
                .sha256()
                .hex()
        }
    }
}

internal object SubscriptionProfiles {
    private val protocols = setOf("vless", "trojan", "vmess", "ss")
    private val uuid = Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
    private val address = Regex("[a-zA-Z0-9_.:-]{1,253}")
    private val shortId = Regex("([0-9A-Fa-f]{2}){0,8}")
    private val publicKey = Regex("[a-zA-Z0-9_-]{43}=?")
    private val unsafeDisplay = Regex("[\\p{Cc}\\u202a-\\u202e\\u2066-\\u2069]")
    private val ciphers =
        setOf(
            "aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305", "xchacha20-ietf-poly1305",
            "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305",
        )

    fun display(text: String) = unsafeDisplay.replace(text, "").trim().take(100)

    fun parseList(text: String): List<TunnelServer> {
        val raw = text.trim().removePrefix("\uFEFF")
        val lines = if (raw.contains("://")) raw else raw.decodeBase64()?.utf8().orEmpty()
        return lines
            .lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.substringBefore("://").lowercase() in protocols }
            .mapNotNull(::parse)
            .distinctBy { it.key }
            .take(MAX_SERVERS + 1)
            .toList()
    }

    fun parse(link: String): TunnelServer? =
        try {
            require(link.length in 8..MAX_LINK && link.none(Char::isISOControl))
            val scheme = link.substringBefore("://").lowercase()
            val body = link.substringAfter("://").substringBefore('#')
            val name = link.substringAfter('#', "").decoded()
            when (scheme) {
                "vless", "trojan" -> {
                    val uri = URI("$scheme://$body")
                    val params =
                        uri.rawQuery
                            .orEmpty()
                            .split('&')
                            .associate { it.substringBefore('=').lowercase() to it.substringAfter('=', "").decoded() }
                    server(link, name, scheme, uri.host, uri.port, uri.rawUserInfo.decoded(), params)
                }
                "vmess" -> vmess(link, body, name)
                "ss" -> shadowsocks(link, body, name)
                else -> null
            }
        } catch (_: Exception) {
            null
        }

    private fun String.decoded(): String =
        URLDecoder.decode(replace("+", "%2B"), "UTF-8").also { require(it.none(Char::isISOControl)) }

    private fun vmess(
        link: String,
        body: String,
        name: String,
    ): TunnelServer {
        val json = requireNotNull(body.decodeBase64()).utf8()
        // The v2rayN share format is flat. Do not parse nested configuration documents.
        require(json.count { it == '{' || it == '[' } <= 2)
        val fields = Json.parseToJsonElement(json).jsonObject.mapValues { it.value.jsonPrimitive.content }
        val params =
            mapOf(
                "type" to fields["net"].orEmpty(),
                "headertype" to fields["type"].orEmpty(),
                "security" to fields["tls"].orEmpty(),
                "sni" to fields["sni"].orEmpty(),
                "alpn" to fields["alpn"].orEmpty(),
                "fp" to fields["fp"].orEmpty(),
                "host" to fields["host"].orEmpty(),
                "path" to fields["path"].orEmpty(),
                "servicename" to fields["path"].orEmpty(),
                "scy" to fields["scy"].orEmpty(),
                "aid" to fields["aid"].orEmpty(),
            )
        return server(
            link,
            name.ifBlank { fields["ps"].orEmpty() },
            "vmess",
            fields.getValue("add"),
            fields.getValue("port").toInt(),
            fields.getValue("id"),
            params,
        )
    }

    private fun shadowsocks(
        link: String,
        body: String,
        name: String,
    ): TunnelServer {
        require(!body.substringAfter('?', "").contains("plugin=", ignoreCase = true))
        val encoded = body.substringBefore('?').removeSuffix("/")
        val authority = if ('@' in encoded) encoded else requireNotNull(encoded.decodeBase64()).utf8()
        val uri = URI("ss://" + authority.substringAfterLast('@'))
        val user = authority.substringBeforeLast('@').decoded()
        val credentials = if (':' in user) user else requireNotNull(user.decodeBase64()).utf8()
        val method = credentials.substringBefore(':').lowercase()
        require(method in ciphers)
        return server(link, name, "ss", uri.host, uri.port, credentials.substringAfter(':', ""), mapOf("method" to method))
    }

    private fun server(
        link: String,
        name: String,
        scheme: String,
        host: String,
        port: Int,
        secret: String,
        params: Map<String, String>,
    ): TunnelServer {
        val endpoint = host.removeSurrounding("[", "]")
        require(endpoint.matches(address) && port in 1..65535)
        require(secret.isNotBlank() && secret.none(Char::isISOControl))
        val protocol = if (scheme == "ss") "shadowsocks" else scheme
        val userBased = scheme == "vless" || scheme == "vmess"
        val credentials =
            buildJsonObject {
                if (userBased) {
                    user(scheme, secret, params)
                } else {
                    put("password", secret)
                    if (scheme == "ss") put("method", params.getValue("method"))
                }
            }
        val outbound =
            buildJsonObject {
                put("protocol", protocol)
                putJsonObject("settings") {
                    put("address", endpoint)
                    put("port", port)
                    credentials.forEach { (key, value) ->
                        if (key != "alterId") put(key, value)
                    }
                }
                if (scheme != "ss") putJsonObject("streamSettings") { stream(scheme, params) }
            }
        val key = TunnelServer.selectionKey(outbound, credentials, userBased)
        return TunnelServer(link, display(name).ifBlank { endpoint }, scheme.uppercase(), outbound.toString(), key)
    }

    private fun JsonObjectBuilder.user(
        scheme: String,
        secret: String,
        params: Map<String, String>,
    ) {
        require(secret.matches(uuid) || (scheme == "vless" && secret.encodeToByteArray().size <= 30))
        put("id", secret)
        if (scheme == "vless") {
            val flow = params["flow"].orEmpty()
            require(flow in setOf("", "none", "xtls-rprx-vision", "xtls-rprx-vision-udp443"))
            if (flow.startsWith("xtls")) put("flow", flow)
            val encryption = params["encryption"].orEmpty().ifBlank { "none" }
            require(encryption == "none" || encryption.startsWith("mlkem768x25519plus."))
            put("encryption", encryption)
        } else {
            val cipher = params["scy"].orEmpty().ifBlank { "auto" }
            require(cipher in setOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero"))
            put("security", cipher)
            put("alterId", params["aid"].orEmpty().ifBlank { "0" }.toInt().also { require(it in 0..65535) })
        }
    }

    private fun JsonObjectBuilder.stream(
        scheme: String,
        params: Map<String, String>,
    ) {
        val network =
            when (val type = params["type"].orEmpty().lowercase()) {
                "", "raw" -> "tcp"
                "splithttp" -> "xhttp"
                else -> type
            }
        val security = params["security"].orEmpty().lowercase().ifBlank { if (scheme == "trojan") "tls" else "none" }
        if (params["flow"].orEmpty().startsWith("xtls")) require(network == "tcp" && security != "none")
        val host = params["host"].orEmpty()
        val path = params["path"].orEmpty().ifBlank { "/" }
        require(host.none(Char::isISOControl) && path.none(Char::isISOControl))
        put("network", network)
        when (network) {
            "tcp" -> require(params["headertype"].orEmpty() in setOf("", "none"))
            "ws", "httpupgrade", "xhttp" ->
                putJsonObject(network + "Settings") {
                    put("path", path)
                    if (host.isNotBlank()) put("host", host)
                    if (network == "xhttp") {
                        val mode = params["mode"].orEmpty().ifBlank { "auto" }
                        require(mode in setOf("auto", "packet-up", "stream-up", "stream-one"))
                        put("mode", mode)
                    }
                }
            "grpc" ->
                putJsonObject("grpcSettings") {
                    put("serviceName", params["servicename"].orEmpty())
                    put("multiMode", params["mode"] == "multi")
                    params["authority"]?.let { put("authority", it) }
                }
            else -> error("transport")
        }
        put("security", security)
        val sni = params["sni"].orEmpty().ifBlank { params["servername"].orEmpty() }
        val fp = params["fp"].orEmpty()
        when (security) {
            "tls" ->
                putJsonObject("tlsSettings") {
                    val serverName = sni.ifBlank { host.substringBefore(',') }
                    if (serverName.isNotBlank()) put("serverName", serverName)
                    if (fp.isNotBlank()) put("fingerprint", fp)
                    val alpn = params["alpn"].orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
                    if (alpn.isNotEmpty()) putJsonArray("alpn") { alpn.forEach { add(it) } }
                }
            "reality" ->
                putJsonObject("realitySettings") {
                    val key = params["pbk"] ?: params["publickey"].orEmpty()
                    val sid = params["sid"] ?: params["shortid"].orEmpty()
                    require(key.matches(publicKey) && sid.matches(shortId) && sni.isNotBlank())
                    put("serverName", sni)
                    put("fingerprint", fp.ifBlank { "chrome" })
                    put("publicKey", key.removeSuffix("="))
                    put("shortId", sid)
                    put("spiderX", params["spx"].orEmpty().ifBlank { "/" })
                }
            "none" -> require(params["pbk"].isNullOrEmpty())
            else -> error("security")
        }
    }
}
