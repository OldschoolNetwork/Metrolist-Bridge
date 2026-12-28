package com.metrolist.android.playback

import android.util.Log
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import java.nio.ByteBuffer

/**
 * A bounded PCM sink for the live TV encoder. Xiaomi suspends muted AudioTracks after
 * 60 seconds in the background. During a TV session no PCM goes to the handset.
 * Both Media3 and the TV mixer follow the same monotonic frame counter per deck.
 */
internal class StagePcmOutput(
    output: AudioOutput,
    private val rate: Int,
    channels: Int,
    private val hardwareSpeed: Boolean,
) : ForwardingAudioOutput(output) {
    private val stride = channels * 2
    private val capacity = rate / 4
    private var written = 0L
    private var localBase = 0L
    private var pendingLocal: ByteBuffer? = null
    private var playing = false
    private var draining = false
    private var remote = false
    private var speed = if (hardwareSpeed) output.playbackParameters.speed else 1f
    private val clock = StageFrameClock(rate)
    private val tap = StageAudio.Tap(
        rate, channels,
        played = { clock.position() },
        hardwareSpeed = { clock.speed },
        setOutputVolume = { output.setVolume(it) },
    )

    // Only the Media3 playback thread touches the platform sink.
    private fun route(writing: Boolean = false) {
        val requested = StageAudio.active
        if (requested == remote) return
        if (requested) {
            val localUs = super.getPositionUs().coerceAtLeast(0L)
            val head = (localBase + (localUs * rate + 999_999L) / 1_000_000L).coerceAtMost(written)
            if (playing) super.pause()
            super.flush()
            pendingLocal = null
            clock.reset(head, written, playing || draining, speed)
            if (playing || draining) tap.play()
        } else {
            // Keep the software clock until the next write. An ending stream may
            // have no further writes, in which case it must still drain.
            if (!writing) return
            tap.pause()
            val tail = tap.pending(clock.position())
            pendingLocal = tail
            localBase = written - (tail?.remaining() ?: 0) / stride
            // Media3 resets its position tracker to 1x on flush.
            if (hardwareSpeed) super.setPlaybackParameters(playbackParameters)
            if (playing) super.play()
        }
        remote = requested
        Log.i("MetrolistTV", if (remote) "PCM clock connected" else "Handset output restored")
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        route(writing = true)
        val start = buffer.position()
        if (!remote) {
            // These frames already count towards Media3's written position.
            // Preserve them across partial writes without capturing them twice.
            pendingLocal?.let { tail ->
                if (!super.write(tail, 1, presentationTimeUs)) return false
                pendingLocal = null
            }
            val handled = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
            tap.write(buffer, start, buffer.position())
            written += (buffer.position() - start) / stride
            return handled
        }
        val room = (clock.position() + capacity - written).coerceAtLeast(0L)
        val count = minOf(buffer.remaining() / stride, room.toInt())
        if (count == 0) return !buffer.hasRemaining()
        val end = start + count * stride
        tap.write(buffer, start, end)
        buffer.position(end)
        written += count
        clock.submit(written)
        return !buffer.hasRemaining()
    }

    override fun getPositionUs(): Long {
        route()
        if (remote) return clock.position() * 1_000_000L / rate
        val local = super.getPositionUs()
        return if (local < 0L) local else local + localBase * 1_000_000L / rate
    }

    override fun isStalled(): Boolean = !remote && super.isStalled()

    override fun play() {
        route()
        playing = true
        draining = false
        if (remote) {
            clock.run(true, speed)
            tap.play()
        } else {
            super.play()
        }
    }

    override fun pause() {
        route()
        playing = false
        draining = false
        if (remote) clock.run(false, speed) else super.pause()
        tap.pause()
    }

    override fun stop() {
        route()
        playing = false
        draining = true
        if (remote) {
            clock.run(true, speed)
        } else {
            tap.pause()
            super.stop()
        }
    }

    override fun flush() {
        super.flush()
        written = 0
        localBase = 0
        pendingLocal = null
        draining = false
        clock.reset(0, 0, playing, speed)
        tap.flush()
    }

    override fun setVolume(volume: Float) = tap.setVolume(volume)

    override fun setPlaybackParameters(playbackParams: PlaybackParameters) {
        super.setPlaybackParameters(playbackParams)
        if (hardwareSpeed) {
            speed = playbackParameters.speed
            if (remote) clock.run(playing || draining, speed)
        }
    }

    override fun release() {
        tap.close()
        super.release()
    }
}

internal class StageFrameClock(private val rate: Int, private val now: () -> Long = System::nanoTime) {
    private var head = 0.0
    private var limit = 0L
    private var previous = 0L
    private var running = false
    @Volatile var speed = 1f
        private set

    @Synchronized fun reset(start: Long, written: Long, play: Boolean, multiplier: Float) {
        head = start.toDouble()
        limit = written
        previous = now()
        speed = multiplier
        running = play
    }

    @Synchronized fun position(): Long {
        val t = now()
        if (running) {
            val elapsed = (t - previous).coerceAtLeast(0L)
            head = minOf(limit.toDouble(), head + elapsed * (rate / 1e9) * speed)
        }
        previous = t
        return head.toLong()
    }

    @Synchronized fun submit(written: Long) {
        position()
        limit = written
    }

    @Synchronized fun run(play: Boolean, multiplier: Float) {
        position()
        running = play
        speed = multiplier
    }
}
