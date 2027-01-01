/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.deviceconnect

import android.os.Build

private var androidDeviceName: String? = null

fun loadAndroidDeviceName(context: android.content.Context) {
    androidDeviceName = runCatching {
        android.provider.Settings.Global.getString(context.contentResolver, "device_name")
            ?.trim()?.take(64)?.takeIf {
                it.isNotEmpty() && !it.contains(Build.MODEL, ignoreCase = true) &&
                    !it.startsWith("SM-", ignoreCase = true) && !it.equals("Android", true)
            }
    }.getOrNull()
}

actual fun getDeviceModelString(): String {
    val model = Build.MODEL.trim()
    return when (model.uppercase().take(7)) {
        "SM-S931" -> "Galaxy S25"
        "SM-S936" -> "Galaxy S25+"
        "SM-S938" -> "Galaxy S25 Ultra"
        "SM-S937" -> "Galaxy S25 Edge"
        "SM-S731" -> "Galaxy S25 FE"
        else -> if (model.startsWith(Build.MANUFACTURER, true)) model
            else Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + model
    }
}

internal actual fun getDefaultDeviceName(): String = androidDeviceName ?: getDeviceModelString()
