package com.metrolist.android.playback

import kotlin.math.abs

/** Monotonic source history handles pauses, speed ramps and seeks without changing playback. */
internal class StageDelay {
    private data class Point(val time: Long, val position: Long)
    private val history = ArrayDeque<Point>()
    private var track: String? = null
    var delayMs = 2800L
        private set
    private var observed = false
    private var lastTarget = Long.MIN_VALUE

    fun measure(elapsedMs: Long, wallMs: Long, receiverMs: Long, edgeMs: Long?) {
        if (receiverMs <= 0) return
        val sample = when {
            wallMs - receiverMs in 250..12000L -> wallMs - receiverMs
            edgeMs != null && edgeMs - receiverMs in 300..11000L -> edgeMs - receiverMs + 420L
            elapsedMs - receiverMs in 250..12000L -> elapsedMs - receiverMs
            else -> return
        }
        delayMs = if (!observed) sample else delayMs + ((sample - delayMs) / 4).coerceIn(-200L, 200L)
        observed = true
    }

    fun sample(now: Long, song: String?, position: Long): Long {
        if (song != track) {
            track = song
            history.clear()
            lastTarget = Long.MIN_VALUE
        }
        if (position != history.lastOrNull()?.position) history.addLast(Point(now, position))
        val target = maxOf(lastTarget, now - delayMs)
        lastTarget = target
        while (history.size > 1 && history[1].time <= target) history.removeFirst()
        val head = history.first()
        val next = history.getOrNull(1) ?: return head.position
        val distance = next.position - head.position
        // Keep discontinuities discrete instead of scrolling through a seek.
        if (distance < 0 || abs(distance) > (next.time - head.time) * 3 || next.time <= head.time ||
            next.time - head.time > 550L || target <= head.time) return head.position
        return head.position + distance * (target - head.time) / (next.time - head.time)
    }
}
