package com.metrolist.desktop.utils

import com.metrolist.shared.settings.Settings
import java.security.MessageDigest
import java.util.HexFormat

/** Persist only the most recent result per endpoint. Subscription URLs never enter the cache. */
internal object DesktopBridgeTests {
    private fun id(key: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.toByteArray()))

    private val results by lazy {
        val saved = linkedMapOf<String, Long>()
        Settings.shared.desktopBridgeLatency.lineSequence().take(512).forEach { line ->
            val key = line.substringBefore('=')
            val ms = line.substringAfter('=').toLongOrNull()
            if (key.length == 64 && ms != null) saved[key] = ms
        }
        saved
    }

    operator fun get(key: String): Long? = results[id(key)]

    fun record(key: String, ms: Long) {
        val hash = id(key)
        results.remove(hash)
        results[hash] = ms
        if (results.size > 512) results.remove(results.keys.first())
        Settings.shared.desktopBridgeLatency = results.entries.joinToString("\n") { "${it.key}=${it.value}" }
    }
}
