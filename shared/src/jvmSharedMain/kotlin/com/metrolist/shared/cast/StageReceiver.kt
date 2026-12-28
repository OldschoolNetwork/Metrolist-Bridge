package com.metrolist.shared.cast

import com.metrolist.shared.youtube.playback.PlaybackResource
import java.io.Closeable
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class StageReceiver(scope: CoroutineScope, receiver: InetAddress, port: Int) : Closeable {
    private val session = GoogleCastSession(scope,receiver,port)
    val liveClock = session.liveClock
    val updates = session.state.map {
        CastState(status = if (it.connected) CastConnectionStatus.CONNECTED else CastConnectionStatus.DISCONNECTED,
            isPlaying = it.isPlaying, isBuffering = it.isBuffering, hasEnded = it.hasEnded, volume = it.volume)
    }.distinctUntilChanged()

    suspend fun open(url: String, title: String) {
        val stream = PlaybackResource("stage", url, emptyMap(), null, null, mimeType="application/x-mpegURL", isLive=true)
        session.load(url,CastMedia(title,null,stream,0L),0L,true,1f,1L)
    }

    suspend fun volume(level: Float) = session.setVolume(level.coerceIn(0f,1f))
    suspend fun stop() = session.stop()
    override fun close() = session.close()
}
