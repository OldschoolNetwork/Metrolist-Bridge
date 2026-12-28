package com.metrolist.android.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Local media outputs only. Capture post-EQ, post-Sonic PCM, using the same
 * frame clocks as playback. A preloaded track can be written long before
 * play() so write timestamps cannot serve as the mix clock.
 */
internal object StageAudio {
    private const val RATE = 48_000
    private val enabled = MutableStateFlow(false)
    val state: StateFlow<Boolean> = enabled
    val active get() = enabled.value
    private val outputs = CopyOnWriteArrayList<Tap>()
    private var mix = FloatArray(0)

    fun start() = changeRoute(true)

    fun stop() = changeRoute(false)

    @Synchronized
    private fun changeRoute(toStage: Boolean) {
        if (enabled.value == toStage) return
        enabled.value = toStage
        outputs.forEach { it.route(toStage) }
        if (!toStage) mix.fill(0f)
    }

    /** Called by the paced stage encoder. Does not block waiting for either deck. */
    @Synchronized
    fun read(out: ShortArray) {
        if (!active || out.size % 2 != 0) {
            out.fill(0)
            return
        }
        if (mix.size != out.size) mix = FloatArray(out.size) else mix.fill(0f)
        outputs.forEach { it.render(mix) }
        for (i in out.indices) {
            val x = mix[i]
            val excess = abs(x) - 30000f
            // Transparent until peaks from overlapping tracks approach clipping.
            val y = if (excess <= 0f) x else {
                val limited = 30000f + 2767f * excess / (2767f + excess)
                if (x < 0f) -limited else limited
            }
            out[i] = y.roundToInt().toShort()
        }
    }

    internal class Tap(
        private val rate: Int,
        private val channels: Int,
        private val played: () -> Long,
        private val hardwareSpeed: () -> Float,
        private val setOutputVolume: (Float) -> Unit,
    ) {
        // A bounded history also covers attaching mid-song. Do not allocate
        // or make binder calls from write(), even while casting.
        private val capacity = if (rate in 8000..192000 && channels in 1..8) rate * 2 else 0
        private val pcm = ShortArray(capacity * channels)
        @Volatile private var written = 0L
        @Volatile private var playing = false
        @Volatile private var epoch = 0L
        @Volatile private var volume = 1f
        private var readEpoch = -1L
        private var cursor = -1.0
        private var gain = 0f
        private var routed = false
        private var closed = false

        init {
            synchronized(StageAudio) {
                outputs.add(this)
                if (active) route(true)
            }
        }

        @Synchronized
        fun route(toStage: Boolean) {
            if (closed) return
            routed = toStage
            epoch++
            runCatching { setOutputVolume(if (toStage) 0f else volume) }
        }

        @Synchronized
        fun setVolume(value: Float) {
            if (closed) return
            volume = value.coerceIn(0f, 1f)
            setOutputVolume(if (routed) 0f else value)
        }

        fun play() {
            playing = true
        }

        fun pause() {
            playing = false
        }

        fun flush() {
            written = 0L
            epoch++
        }

        @Synchronized
        fun close() {
            closed = true
            playing = false
            outputs.remove(this)
        }

        fun write(buffer: ByteBuffer, offset: Int, stop: Int) {
            if (capacity == 0 || stop <= offset) return
            val first = written
            val count = (stop - offset) / (channels * 2)
            var at = (first % capacity).toInt() * channels
            var source = offset
            repeat(count * channels) {
                pcm[at++] = buffer.getShort(source)
                source += 2
                if (at == pcm.size) at = 0
            }
            written = first + count
        }

        // Snapshot on the playback thread only. Keep the original channels for
        // AudioTrack even when the encoder consumes a stereo downmix.
        fun pending(head: Long): ByteBuffer? {
            val frames = (written - head).coerceIn(0L, capacity.toLong()).toInt()
            if (frames == 0) return null
            val offset = ((written - frames) % capacity).toInt() * channels
            val count = frames * channels
            val first = minOf(count, pcm.size - offset)
            val buffer = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
            buffer.asShortBuffer().put(pcm, offset, first).put(pcm, 0, count - first)
            return buffer
        }

        private fun sample(at: Int, side: Int): Int {
            if (channels == 1) return pcm[at].toInt()
            val front = pcm[at + side].toInt()
            if (channels == 2) return front
            // Android's 5.1 and 7.1 order starts L, R, C, LFE.
            val surround = if (channels >= 6) pcm[at + 4 + side].toInt() else 0
            return (front * 2 + pcm[at + 2] + surround) / 4
        }

        fun render(mix: FloatArray) {
            if (!playing || capacity == 0 || mix.isEmpty()) return
            val last = written
            if (last == 0L) return
            val serial = epoch
            val head = try { played().coerceIn(0L, last) } catch (_: RuntimeException) { return }
            val speed = try { hardwareSpeed().coerceIn(.25f, 4f) } catch (_: RuntimeException) { 1f }
            val first = (last - capacity).coerceAtLeast(0L)
            if (readEpoch != serial || cursor < first || abs(cursor - head) > rate * .14) {
                cursor = head.coerceAtLeast(first).toDouble()
                gain = 0f
                readEpoch = serial
            }
            // Follow short-term jitter with a free-running fractional cursor.
            // Correct real drift gradually, preserving the musical tempo.
            val error = head - cursor
            val correction = if (abs(error) < rate * .025) 0.0 else (error / (rate * 5)).coerceIn(-.003, .003)
            val step = rate.toDouble() / RATE * speed * (1 + correction)
            val target = volume
            val ramp = (target - gain) / minOf(240, mix.size / 2)
            for (i in mix.indices step 2) {
                val frame = cursor.toLong()
                if (frame >= last) break
                val f = (cursor - frame).toFloat()
                val current = (frame % capacity).toInt() * channels
                val next = when {
                    frame + 1 >= last -> current
                    current + channels == pcm.size -> 0
                    else -> current + channels
                }
                if (i < 480) gain += ramp else gain = target
                val l = sample(current, 0)
                val r = sample(current, 1)
                mix[i] += (l + (sample(next, 0) - l) * f) * gain
                mix[i + 1] += (r + (sample(next, 1) - r) * f) * gain
                cursor += step
            }
        }
    }
}
