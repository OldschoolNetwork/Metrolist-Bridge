package com.metrolist.desktop.deviceconnect

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class DesktopAdbTest {
    private val listing = """
        * daemon started successfully
        List of devices attached
        10.0.0.10:5555 device product:tv model:Living_Room transport_id:7
        phone device model:Phone transport_id:9
        locked unauthorized transport_id:10
        unplugged offline transport_id:11
    """.trimIndent()

    @Test
    fun validateDebugAddress() {
        assertEquals("10.0.0.10:5555", DebugAddress.parse(" 10.0.0.10 ").toString())
        assertEquals("192.168.1.5:37111", DebugAddress.parse("192.168.1.5:37111").toString())
        listOf("host", "-s", "10.0.1.5:0", "1.2.3.4:65536", "10.0.0.257", "1.2.3.4:55:12", "1.2.3.4 shell").forEach {
            assertNull(DebugAddress.parse(it))
        }
    }

    @Test
    fun distinguishTargetsAndApks() {
        val devices = parseAdbDevices(listing)
        assertEquals(listOf("Living Room", "Phone"), devices.filter { it.ready }.map { it.model })
        assertEquals(listOf("-t", "7"), devices.first().selector)
        assertEquals("Metrolist-Bridge-TV-arm32.apk", bridgeApkName("armeabi-v7a,armeabi\r\n", "tv,nosdcard"))
        assertEquals("Metrolist.apk", bridgeApkName("armeabi-v7a", "default"))
        listOf("arm64-v8a,armeabi-v7a", "x86", "x86_64,x86", "").forEach {
            assertEquals("Metrolist.apk", bridgeApkName(it, "tv"))
        }
    }

    @Test
    fun pairUsingStdinThenConnectToDifferentPort() = runBlocking {
        val commands = mutableListOf<List<String>>()
        val adb = DesktopAdb(AdbCommand { args, _, input, _ ->
            commands.add(args)
            assertFalse(args.contains("001234"))
            when (args.first()) {
                "pair" -> {
                    assertEquals("001234", input)
                    "Successfully paired"
                }
                "connect" -> "connected to 10.0.0.10:5555"
                else -> listing
            }
        })
        adb.connect(DebugAddress("10.0.0.10", 5555), 40123, "001234")
        assertEquals(listOf("pair", "10.0.0.10:40123"), commands[0])
        assertEquals(listOf("connect", "10.0.0.10:5555"), commands[1])
    }

    @Test
    fun replaceOnlySelectedTargetAndCleanUp() = runBlocking {
        var temp: File? = null
        var installed = false
        val adb = DesktopAdb(AdbCommand { args, _, _, installing ->
            when {
                args.first() == "devices" -> listing
                installing -> {
                    assertEquals(listOf("-t", "7", "install", "-r", temp!!.absolutePath), args)
                    assertTrue(temp!!.exists())
                    installed = true
                    "Performing Streamed Install\nSuccess\n"
                }
                args.last() == "ro.build.characteristics" -> "tv"
                else -> "armeabi-v7a"
            }
        }) { name, file, _ ->
            assertEquals("Metrolist-Bridge-TV-arm32.apk", name)
            temp = file
        }
        val steps = mutableListOf<InstallStep>()
        adb.install(adb.devices().first()) { step, _ -> steps.add(step) }
        assertTrue(installed)
        assertEquals(InstallStep.DONE, steps.last())
        assertFalse(temp!!.exists())
    }

    @Test
    fun refuseReplacedTransportAndUnverifiedPackages() = runBlocking {
        for (invalid in listOf(false, true)) {
            var current = listing
            val adb = DesktopAdb(AdbCommand { args, _, _, installing ->
                assertFalse(installing)
                if (args.first() == "devices") current else "arm64-v8a"
            }) { _, _, _ ->
                if (invalid) throw InstallFailure(InstallStep.INVALID_APK)
                current = listing.replace("transport_id:7", "transport_id:12")
            }
            val error = assertFailsWith<InstallFailure> {
                adb.install(adb.devices().first()) { _, _ -> }
            }
            assertEquals(if (invalid) InstallStep.INVALID_APK else InstallStep.OFFLINE, error.step)
        }
    }

    @Test
    fun handleCommonInstallErrors() {
        assertEquals(InstallStep.STORAGE_FULL, installResponse("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"))
        assertEquals(InstallStep.VERSION_CONFLICT, installResponse("INSTALL_FAILED_VERSION_DOWNGRADE"))
        assertEquals(InstallStep.VERSION_CONFLICT, installResponse("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertEquals(InstallStep.INSTALL_FAILED, installResponse(""))
    }

    @Test
    fun rejectCorruptApk() {
        val broken = File.createTempFile("broken-", ".apk")
        try {
            broken.writeText("not an APK")
            val error = assertFailsWith<InstallFailure> { BridgeAndroidRelease.verifySigner(broken) }
            assertEquals(InstallStep.INVALID_APK, error.step)
        } finally {
            broken.delete()
        }
    }

    @Test
    fun verifyLocalReleaseSignersWhenSupplied() {
        val folder = System.getenv("BRIDGE_TEST_APKS")?.let(::File) ?: return
        for (name in listOf("Metrolist.apk", "Metrolist-Bridge-TV-arm32.apk")) {
            BridgeAndroidRelease.verifySigner(folder.resolve(name))
        }
    }
}
