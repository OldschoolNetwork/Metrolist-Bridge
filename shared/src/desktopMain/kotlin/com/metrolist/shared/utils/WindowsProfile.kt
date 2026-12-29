package com.metrolist.shared.utils

import com.metrolist.shared.db.DATABASE_VERSION
import org.sqlite.SQLiteConfig
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Properties

/** Called under the Bridge instance lock, before settings, pending restores or Room are opened. */
internal fun prepareWindowsProfile(data: File, config: File, state: File) {
    fun destination(home: File) = File(home, "Metrolist-Bridge/metrolist")
    val marker = File(destination(state), ".profile-v1")
    if (marker.exists()) return
    val oldSettings = File(config, "metrolist/settings.properties")
    val source = File(data, "metrolist/metrolist.db")
    val target = File(destination(data), source.name)
    val settings = File(destination(config), oldSettings.name)
    val previousBridge = oldSettings.isFile && Properties().apply {
        oldSettings.inputStream().use { load(it) }
    }.stringPropertyNames().any { it.startsWith("bridge", true) || it.startsWith("desktopBridge") }

    fun publishOnce(file: File, build: (File) -> Unit) {
        if (file.exists()) return
        file.parentFile.mkdirs()
        val tmp = File(file.parentFile, file.name + ".bridge-import")
        try {
            Files.deleteIfExists(tmp.toPath())
            build(tmp)
            Files.move(tmp.toPath(), file.toPath())
        } finally {
            Files.deleteIfExists(tmp.toPath())
        }
    }

    // Never open a newer library through Room, change its version, or copy a live DB without its WAL.
    if (previousBridge && source.isFile && !target.exists() && !settings.exists()) {
        val options = SQLiteConfig().apply { setReadOnly(true) }
        DriverManager.getConnection("jdbc:sqlite:" + source.absolutePath, options.toProperties()).use { connection ->
            connection.createStatement().use { sql ->
                val version = sql.executeQuery("PRAGMA user_version").use { it.next(); it.getInt(1) }
                if (version in 1..DATABASE_VERSION) {
                    publishOnce(target) { tmp ->
                        val path = tmp.absolutePath.replace("'", "''")
                        sql.execute("VACUUM main INTO '$path'")
                    }
                } else {
                    System.err.println("Bridge: independent profile, legacy schema v$version, supported v$DATABASE_VERSION")
                }
            }
        }
    }
    if (previousBridge && (target.isFile || !source.exists())) {
        val secrets = File(state, "metrolist/secrets.properties")
        if (secrets.isFile) publishOnce(File(destination(state), secrets.name)) { secrets.copyTo(it) }
        val blobs = File(oldSettings.parentFile, "settings-blobs")
        blobs.listFiles()?.filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }?.forEach { blob ->
            publishOnce(File(settings.parentFile, "settings-blobs/" + blob.name)) { blob.copyTo(it) }
        }
        publishOnce(settings) { oldSettings.copyTo(it) }
    }
    marker.parentFile.mkdirs()
    marker.createNewFile()
}
