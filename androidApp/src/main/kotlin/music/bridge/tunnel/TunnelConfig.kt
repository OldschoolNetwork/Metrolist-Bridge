package music.bridge.tunnel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal object TunnelConfig {
    const val MTU = 1400
    const val PROBE_URL = "https://music.youtube.com/generate_204"

    private fun JsonObjectBuilder.profile(outbound: String) {
        val server = Json.parseToJsonElement(outbound).jsonObject
        require(server["protocol"]?.jsonPrimitive?.content in setOf("vless", "vmess", "trojan", "shadowsocks"))
        putJsonObject("log") {
            put("access", "none")
            put("error", "none")
            put("loglevel", "none")
        }
        putJsonArray("outbounds") { add(server) }
    }

    fun probe(outbound: String): String = buildJsonObject { profile(outbound) }.toString()

    fun service(
        outbound: String,
        vpn: Boolean,
        password: String,
    ): String =
        buildJsonObject {
            profile(outbound)
            putJsonArray("inbounds") {
                addJsonObject {
                    put("protocol", "socks")
                    put("listen", "127.0.0.1")
                    put("port", 11808)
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
                if (vpn) {
                    addJsonObject {
                        put("protocol", "tun")
                        put("tag", "tun")
                        putJsonObject("settings") {
                            put("name", "tun0")
                            put("mtu", MTU)
                        }
                    }
                }
            }
        }.toString()
}
