package com.metrolist.android.playback

import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.runtime.mutableStateOf

/** Only a display explicitly selected from the system presentation list can show the player. */
internal object TvDisplayRoute {
    val name = mutableStateOf<String?>(null)
    private var current: StageWindow? = null

    fun available(manager: DisplayManager) =
        manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).filter {
            it.isValid && it.displayId != Display.DEFAULT_DISPLAY && it.flags and Display.FLAG_PRIVATE == 0
        }

    fun open(service: MusicService, display: Display): Boolean {
        stop()
        val screen = runCatching { StageWindow(service, display) }.getOrNull() ?: return false
        current = screen
        screen.setOnDismissListener { if (current === screen) stop() }
        return runCatching {
            screen.present()
            name.value = display.name
            true
        }.getOrElse { stop(); false }
    }

    fun stop() {
        val screen = current
        current = null
        name.value = null
        screen?.setOnDismissListener(null)
        screen?.destroy()
    }
}
