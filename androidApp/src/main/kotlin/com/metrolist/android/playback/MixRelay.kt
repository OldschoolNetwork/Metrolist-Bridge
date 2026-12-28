package com.metrolist.android.playback

import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.metrolist.android.BuildConfig
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Evaluated once per process, before onboarding or a restored profile can start playback.
// A TV-only APK has no neural runtime. Its score must reflect that even on a big box.
internal fun assessMixHardware(context: Context): Int {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val ram = ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem / (1024 * 1024)
    val cores = Runtime.getRuntime().availableProcessors()
    val heap = am.memoryClass
    val score = when {
        am.isLowRamDevice || heap < 96 || ram < 1350 || cores < 3 -> 15
        heap < 192 || ram < 2800 || cores < 4 -> 35
        else -> (ram / 160 + cores * 4 + heap / 20).coerceIn(45, 100).toInt()
    }
    val result = if (BuildConfig.BRIDGE_TV_ONLY) minOf(55, score) else score
    Log.i("BridgeMix", "hardware ramMiB=$ram heapMiB=$heap cores=$cores score=$result")
    return result
}

// One 20 ms packet, already mixed and volume-adjusted by both Media3 outputs.
// No separate LAN listener. Playback commands and PCM use the same paired channel.
private const val FRAME_BYTES = 3840
private const val FRAME_NS = 20_000_000L

internal fun CoroutineScope.watchMixRoute() = launch(Dispatchers.IO) {
    val manager = AndroidDeviceConnect.manager
    val remote = manager.remote
    remote.state.map { Triple(it.sessionId, it.audioSinkId, it.targetId) }.distinctUntilChanged()
        .collectLatest { (session, sink, engine) ->
            if (session == null || sink == null || engine == null) return@collectLatest
            try {
                if (remote.isFollowing) receiveMix(manager, session, engine)
                else sendMix(manager, session, sink)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Log.w("BridgeMix", "Mixed audio stopped: " + e.javaClass.simpleName)
                remote.stopMix(session)
            }
        }
}

private suspend fun sendMix(manager: DeviceConnectManager, session: String, sink: String) {
    withTimeout(6000) { manager.mixedAudio.first { it.first == session && it.second.isEmpty() } }
    check(!StageAudio.active)
    val frame = ByteArray(FRAME_BYTES)
    val view = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val samples = ShortArray(FRAME_BYTES / 2)
    var deadline = SystemClock.elapsedRealtimeNanos()
    StageAudio.start()
    try {
        Log.i("BridgeMix", "Phone mixing for TV")
        while (currentCoroutineContext().isActive) {
            check(StageAudio.active)
            StageAudio.read(samples)
            view.rewind()
            view.put(samples)
            check(manager.sendMixedAudio(sink, session, frame))
            val now = SystemClock.elapsedRealtimeNanos()
            deadline = maxOf(deadline + FRAME_NS, now)
            val sleep = (deadline - now) / 1_000_000L
            if (sleep > 0) delay(sleep)
        }
    } finally {
        StageAudio.stop()
    }
}

private suspend fun receiveMix(manager: DeviceConnectManager, session: String, engine: String): Unit = coroutineScope {
    val minimum = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
    check(minimum > 0)
    val output = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(maxOf(minimum, FRAME_BYTES * 4))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
    try {
        check(output.state == AudioTrack.STATE_INITIALIZED)
        val lastPacket = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
        val watchdog = launch {
            while (isActive) {
                delay(1500)
                if (SystemClock.elapsedRealtime() - lastPacket.get() > 6000) {
                    manager.remote.stopMix(session)
                    break
                }
            }
        }
        check(manager.sendMixedAudio(engine, session, ByteArray(0)))
        Log.i("BridgeMix", "TV ready for phone mix")
        var queued = 0
        try {
            manager.mixedAudio.collect { (id, data) ->
                if (id != session || data.size != FRAME_BYTES) return@collect
                lastPacket.set(SystemClock.elapsedRealtime())
                check(output.write(data, 0, data.size, AudioTrack.WRITE_BLOCKING) == data.size)
                if (queued < 2 && ++queued == 2) output.play()
            }
        } finally {
            watchdog.cancel()
        }
    } finally {
        output.release()
    }
}
