package com.metrolist.shared.utils

import com.metrolist.shared.db.DATABASE_VERSION
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class WindowsProfileTest {
    @Test
    fun coexistenceAndOneTimeCopy() {
        for ((version, bridge) in listOf(DATABASE_VERSION to true, DATABASE_VERSION + 1 to true, DATABASE_VERSION to false)) {
            val home = Files.createTempDirectory("bridge-profile").toFile()
            try {
                val old = File(home, "metrolist").apply { mkdirs() }
                val config = File(old, "settings.properties")
                config.writeText(if (bridge) "desktopBridgeProxy=test" else "theme=dark")
                val db = File(old, "metrolist.db")
                val target = File(home, "Metrolist-Bridge/metrolist/metrolist.db")
                DriverManager.getConnection("jdbc:sqlite:" + db.absolutePath).use { source ->
                    source.createStatement().use { statement ->
                        statement.execute("PRAGMA journal_mode=WAL")
                        statement.execute("PRAGMA user_version=$version")
                        statement.execute("CREATE TABLE songs(id INTEGER PRIMARY KEY)")
                        statement.execute("INSERT INTO songs VALUES(1)")
                        prepareWindowsProfile(home, home, home)
                        statement.execute("INSERT INTO songs VALUES(2)")
                        prepareWindowsProfile(home, home, home)
                        statement.executeQuery("PRAGMA user_version").use { it.next(); assertEquals(version, it.getInt(1)) }
                        if (bridge && version == DATABASE_VERSION) {
                            DriverManager.getConnection("jdbc:sqlite:" + target.absolutePath).use { dbCopy ->
                                dbCopy.createStatement().use { query ->
                                    query.executeQuery("SELECT count(*) FROM songs").use { it.next(); assertEquals(1, it.getInt(1)) }
                                    query.executeQuery("PRAGMA user_version").use { it.next(); assertEquals(version, it.getInt(1)) }
                                }
                            }
                            assertEquals(config.readText(), File(target.parentFile, config.name).readText())
                        } else {
                            assertFalse(target.exists())
                            assertFalse(File(target.parentFile, config.name).exists())
                        }
                    }
                }
            } finally {
                home.deleteRecursively()
            }
        }
    }
}
