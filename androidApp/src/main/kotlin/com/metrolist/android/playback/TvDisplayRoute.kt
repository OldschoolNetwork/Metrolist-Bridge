package com.metrolist.android.playback

import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.runtime.mutableStateOf

/** Follow the system video route. Never present to the encoder or to an arbitrary virtual display. */
internal object TvDisplayRoute {
    val name = mutableStateOf<String?>(null)
    private var current: StageWindow? = null

    fun available(manager: DisplayManager) =
        manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).filter {
            it.isValid && it.name != "Metrolist TV" && it.displayId != Display.DEFAULT_DISPLAY && it.flags and Display.FLAG_PRIVATE == 0
        }

    private var blocked: Int? = null
    private var detach: (() -> Unit)? = null
    private var userRequestUntil = 0L

    fun requestWireless() {
        blocked = null
        userRequestUntil = android.os.SystemClock.elapsedRealtime() + 120_000
    }

    fun watch(service: MusicService) {
        detach?.invoke()
        val manager = service.getSystemService(DisplayManager::class.java) ?: return
        val router = service.getSystemService(android.media.MediaRouter::class.java) ?: return
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val video = android.media.MediaRouter.ROUTE_TYPE_LIVE_VIDEO
        var mode: Triple<Int, Int, Int>? = null
        val refresh = Runnable {
            val screens = available(manager)
            val active = current?.display?.displayId
            val route = router.getSelectedRoute(video)
            val selected = route?.presentationDisplay?.displayId
            val pending = android.os.SystemClock.elapsedRealtime() < userRequestUntil
            val display = screens.firstOrNull { it.displayId == active }
                ?: screens.firstOrNull { it.displayId == selected }
                ?: screens.singleOrNull()?.takeIf { pending }
            if (display == null || display.state == Display.STATE_OFF) {
                if (active != null) stop()
                return@Runnable
            }
            if (blocked == display.displayId) return@Runnable
            val size = Triple(display.displayId, display.mode.physicalWidth, display.mode.physicalHeight)
            if (active == null || (mode != null && mode != size)) {
                if (open(service, display)) userRequestUntil = 0L
            }
            mode = size
        }
        fun schedule() {
            handler.removeCallbacks(refresh)
            handler.postDelayed(refresh, 220)
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = schedule()
            override fun onDisplayChanged(id: Int) = schedule()
            override fun onDisplayRemoved(id: Int) {
                if (current?.display?.displayId == id) stop()
                if (blocked == id) blocked = null
                schedule()
            }
        }
        val callback = object : android.media.MediaRouter.SimpleCallback() {
            override fun onRouteSelected(router: android.media.MediaRouter, type: Int, info: android.media.MediaRouter.RouteInfo) = schedule()
            override fun onRoutePresentationDisplayChanged(router: android.media.MediaRouter, info: android.media.MediaRouter.RouteInfo) = schedule()
        }
        router.addCallback(video, callback)
        manager.registerDisplayListener(listener, handler)
        detach = {
            manager.unregisterDisplayListener(listener)
            router.removeCallback(callback)
            handler.removeCallbacks(refresh)
        }
        schedule()
    }

    fun release() {
        detach?.invoke()
        detach = null
        stop()
        blocked = null
    }

    fun open(service: MusicService, display: Display): Boolean {
        stop()
        blocked = null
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
        blocked = screen?.display?.displayId ?: blocked
        current = null
        name.value = null
        screen?.setOnDismissListener(null)
        screen?.destroy()
    }
}
