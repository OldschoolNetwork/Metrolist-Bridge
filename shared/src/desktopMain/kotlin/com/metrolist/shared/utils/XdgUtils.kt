/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.utils

import java.io.File

object XdgUtils {
    fun getXdgDataHome(): File = portable("data") ?: scoped(getSystemXdgDataHome())

    /** The user's real data home, for desktop integration that must stay visible to the system in portable mode. */
    fun getSystemXdgDataHome(): File = xdgHome("XDG_DATA_HOME", ".local/share")

    fun getXdgCacheHome(): File = portable("cache") ?: scoped(xdgHome("XDG_CACHE_HOME", ".cache"))

    fun getXdgStateHome(): File = portable("state") ?: scoped(getSystemXdgStateHome())

    /** The user's real state home, for data that must not live on portable media. */
    fun getSystemXdgStateHome(): File = xdgHome("XDG_STATE_HOME", ".local/state")

    fun getXdgConfigHome(): File = portable("config") ?: scoped(xdgHome("XDG_CONFIG_HOME", ".config"))

    val separateProfile: Boolean
        get() = OsUtil.isWindows && PortableMode.directory == null

    private fun scoped(home: File): File = if (separateProfile) File(home, "Metrolist-Bridge") else home

    fun prepareBridgeProfile() {
        if (separateProfile) {
            prepareWindowsProfile(getSystemXdgDataHome(), xdgHome("XDG_CONFIG_HOME", ".config"), getSystemXdgStateHome())
        }
    }

    private fun portable(name: String): File? = PortableMode.directory?.let { File(it, name) }

    private fun xdgHome(
        variable: String,
        fallback: String,
    ): File {
        val env = System.getenv(variable)
        return if (env != null && File(env).isAbsolute) {
            File(env)
        } else {
            File(System.getProperty("user.home"), fallback)
        }
    }
}
