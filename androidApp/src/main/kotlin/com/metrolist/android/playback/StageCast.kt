package com.metrolist.android.playback

import android.util.Log
import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.cast.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.player.StageStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress

/** Live Cast keeps playback local so changes to the queue never replace the receiver stream. */
internal object StageCast {
    private val current = MutableStateFlow(CastState())
    val state = current.asStateFlow()
    private var operation: Job? = null
    private var commands: Channel<Float>? = null
    private var generation = 0L

    fun volume(value: Float) {
        commands?.trySend(value.coerceIn(0f,1f))
    }

    fun stop() {
        generation++
        operation?.cancel()
        commands = null
        current.value = CastState()
        StageStatus.active.value = false
        if (com.metrolist.android.deviceconnect.AndroidDeviceConnect.manager.remote.state.value.audioSinkId == null) StageAudio.stop()
    }

    fun start(service: MusicService, scope: CoroutineScope, device: CastDevice, retry: Boolean = false) {
        val mixRemote = com.metrolist.android.deviceconnect.AndroidDeviceConnect.manager.remote
        if (mixRemote.state.value.audioSinkId != null) mixRemote.transferTo(com.metrolist.android.deviceconnect.AndroidDeviceConnect.manager.state.value.localDeviceId)
        val previous = operation
        stop()
        val stamp = generation
        val levels = Channel<Float>(Channel.CONFLATED)
        commands = levels
        current.value = CastState(status = CastConnectionStatus.CONNECTING, device = device, isBuffering = true)
        operation = scope.launch {
            previous?.join()
            if (stamp != generation) return@launch
            var server: StageHls? = null
            var encoder: StageEncoder? = null
            var remote: StageReceiver? = null
            var error: CastError? = null
            var started = false
            try {
                val (local, receiver) = withContext(Dispatchers.IO) {
                    val ip = InetAddress.getAllByName(device.host)
                        .filter { !it.isLoopbackAddress && !it.isMulticastAddress && !it.isAnyLocalAddress }
                        .minBy { if (it is Inet4Address) 0 else 1 }
                    val source = DatagramSocket().use { socket ->
                        socket.connect(ip,device.port)
                        socket.localAddress
                    }
                    check(!source.isAnyLocalAddress && !source.isLoopbackAddress)
                    source to ip
                }
                val model = device.model?.takeIf { it.isNotBlank() } ?: device.name
                val compact = retry || model.contains("Chromecast", ignoreCase = true) &&
                    !model.contains("Google TV", ignoreCase = true) && !model.contains("Ultra", ignoreCase = true)
                withContext(Dispatchers.IO) { server = StageHls(local, receiver, compact, master = if (retry) model.contains("Chromecast", true) else !compact) }
                val hls = checkNotNull(server)
                val stream = StageEncoder(service,hls,compact).also { encoder = it }
                // An existing Cast handoff owns the remote clock. End it before
                // starting our local decks and preserve the listening position.
                val old = service.castManager.state.value
                if (old.isConnected) {
                    service.castManager.disconnect()
                    service.restoreLocalPlaybackAfterCast(old.positionMs,old.isPlaying)
                }
                coroutineScope {
                    // Every advertised fragment must already contain real audio.
                    StageAudio.start()
                    val clock = StageDelay()
                    val history = launch {
                        while (isActive && stamp == generation) {
                            StageStatus.phonePosition.value = clock.sample(
                                System.nanoTime() / 1_000_000L, service.player.currentSong.value?.id, service.player.currentPosition.value,
                            )
                            delay(40)
                        }
                    }
                    val pipeline = launch(Dispatchers.Default) { stream.run() }
                    val monitor = launch {
                        snapshotFlow { Settings.shared.castEnabled && Settings.shared.bridgeCastVideo }.first { !it }
                        if (generation == stamp) stop()
                    }
                    val cast = StageReceiver(this, receiver, device.port).also { remote = it }
                    val timing = launch {
                        cast.liveClock.filterNotNull().collect { (position, edge) ->
                            val previousLag = clock.delayMs
                            clock.measure(hls.elapsedMs, System.currentTimeMillis(), position, edge)
                            if (kotlin.math.abs(clock.delayMs - previousLag) >= 100L) {
                                Log.i("MetrolistTV", "Receiver delay estimate (ms): " + clock.delayMs)
                            }
                        }
                    }
                    try {
                        withTimeout(if (compact) 25000L else 15000L) { while (!hls.ready) delay(70) }
                        withTimeout(if (compact) 36000L else 24000L) { cast.open(hls.url,service.applicationInfo.loadLabel(service.packageManager).toString()) }
                        ensureActive()
                        val startup = launch {
                        delay(18_000)
                        if (!started && generation == stamp) kotlin.error("Cast receiver did not start playback")
                    }
                    val levelsJob = launch { for (level in levels) cast.volume(level) }
                        var playingOnTV: Boolean? = null
                        try {
                            // StageReceiver provides transport state only. CastState.isConnected
                            // requires the selected device too, even on the first MEDIA_STATUS.
                            cast.updates.map { it.copy(device = device) }.takeWhile { status ->
                                status.isConnected && !status.hasEnded && generation == stamp
                            }.collect { status ->
                                current.value = status
                                StageStatus.active.value = true
                                if (!status.isBuffering && playingOnTV != status.isPlaying) {
                                    // Initial loading/idle reports are not remote pause commands.
                                    if (playingOnTV == true) service.player.pause()
                                    if (status.isPlaying) {
                                        if (playingOnTV == false) service.player.resume()
                                        started = true
                                    playingOnTV = true
                                        Log.i("MetrolistTV", "Receiver playing live video")
                                    } else if (playingOnTV != null) {
                                        playingOnTV = false
                                    }
                                }
                            }
                            if (!started && generation == stamp) throw java.io.IOException("Cast ended before playback")
                    } finally { startup.cancel(); levelsJob.cancel() }
                    } finally {
                        monitor.cancel()
                        history.cancel()
                        timing.cancel()
                        pipeline.cancel()
                        // Session owns heartbeat/read jobs in this scope.
                        withContext(NonCancellable) {
                            withTimeoutOrNull(800) { runCatching { cast.stop() } }
                            cast.close()
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                error = if (StageStatus.active.value) CastError.PLAYBACK_FAILED else CastError.CONNECTION_FAILED
                Log.w("MetrolistTV","Stream ended: "+e.javaClass.simpleName)
            } finally {
                server?.let { Log.i("MetrolistTV", "Session ended, HLS segments sent: " + it.servedSegments) }
                levels.close()
                if (generation == stamp) {
                    commands = null
                    current.value = CastState(device=device.takeIf { error != null },error=error)
                    StageStatus.active.value = false
                    StageAudio.stop()
                }
                encoder?.close()
                server?.close()
                remote?.close()
                if (error != null && !started && !retry && generation == stamp && isActive &&
                    Settings.shared.castEnabled && Settings.shared.bridgeCastVideo) {
                    Log.i("MetrolistTV", "Retrying live Cast with 720p compatibility playlist")
                    operation = null
                    start(service, scope, device, retry = true)
                }
            }
        }
    }
}
