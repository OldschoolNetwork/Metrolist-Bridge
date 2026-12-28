package com.metrolist.android.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import androidx.annotation.RequiresApi
import kotlinx.coroutines.*

/** Media3 handles focus. Also notice an additional active media stream when an app never requests focus. */
@RequiresApi(26)
internal class OtherPlaybackGuard(context: Context, private val scope: CoroutineScope,
    private val ownedStreams: () -> Int, private val pause: () -> Unit) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var pending: Job? = null
    private var count = 0
    private var closed = false
    private fun streams(configs: List<AudioPlaybackConfiguration>) = configs.count {
        it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA || it.audioAttributes.usage == AudioAttributes.USAGE_GAME
    }
    // During a fade both Metrolist players are audible. A third stream is still an interruption.
    private fun hasOtherMedia(total: Int): Boolean {
        val ours = ownedStreams()
        return ours > 0 && total > ours
    }
    private val observer = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val current = streams(configs)
            val increased = current > count
            count = current
            if (closed || current < 2) { pending?.cancel(); return }
            if (!increased || !hasOtherMedia(current)) return
            pending?.cancel()
            pending = scope.launch {
                delay(750)
                if (!closed && hasOtherMedia(count) &&
                    runCatching { hasOtherMedia(streams(audio.activePlaybackConfigurations)) }.getOrDefault(false)) pause()
            }
        }
    }
    init {
        runCatching { audio.registerAudioPlaybackCallback(observer, android.os.Handler(android.os.Looper.getMainLooper())) }
    }
    override fun close() {
        closed = true
        pending?.cancel()
        runCatching { audio.unregisterAudioPlaybackCallback(observer) }
    }
}
