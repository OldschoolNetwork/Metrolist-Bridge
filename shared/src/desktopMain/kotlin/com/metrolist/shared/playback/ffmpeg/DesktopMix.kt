package com.metrolist.shared.playback.ffmpeg

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** One point per 10 ms of decoded PCM. Only the render thread writes a live meter. */
internal class DesktopMixMeter(
    private val sampleRate: Int,
    private val channels: Int,
) {
    private val levels = FloatArray(1200)
    private var size = 0
    private var cursor = 0
    private var energy = 0.0
    private var samples = 0
    private var clock = 0
    private var endMs = 0.0

    @Synchronized
    fun accept(data: ByteArray, timestampMs: Long?) {
        val stride = channels * 2
        if (stride <= 0 || sampleRate <= 0) return
        var start = 0
        while (start + stride <= data.size) {
            val left = ((data[start].toInt() and 255) or (data[start + 1].toInt() shl 8)) / 32768.0
            val right = if (channels == 1) left else ((data[start + 2].toInt() and 255) or (data[start + 3].toInt() shl 8)) / 32768.0
            energy += (left * left + right * right) * .5
            samples++
            clock += 100
            if (clock >= sampleRate) {
                levels[cursor] = sqrt(energy / samples).toFloat()
                cursor = (cursor + 1) % levels.size
                size = minOf(size + 1, levels.size)
                clock -= sampleRate
                samples = 0
                energy = 0.0
            }
            start += stride
        }
        endMs = (timestampMs?.toDouble() ?: endMs) + data.size / stride * 1000.0 / sampleRate
    }

    fun profile(intro: Boolean): DesktopMixProfile {
        val values: FloatArray
        val offset: Double
        synchronized(this) {
            values = FloatArray(size) { levels[(cursor - size + levels.size + it) % levels.size] }
            offset = if (intro) 0.0 else endMs - size * 10.0 - samples * 1000.0 / sampleRate.coerceAtLeast(1)
        }
        val window = minOf(250, values.size)
        val from = if (intro) 0 else values.size - window
        var level = 0f
        for (i in from until from + window) level += values[i]
        level /= window.coerceAtLeast(1)
        val onset = if (intro) values.indexOfFirst { it > .005f } else 0
        val leadMs = (if (onset < 0) values.size else onset) * 10L
        val free = DesktopMixProfile(level, leadMs = leadMs)
        if (values.size < 280 || level < .002f) return free

        // Match recurring attacks, not the waveform itself. Reject noise and drones.
        val attacks = DoubleArray(values.size)
        for (i in 2 until values.size) {
            attacks[i] = (values[i] - (values[i - 1] + values[i - 2]) * .5 - level * .08).coerceAtLeast(0.0)
        }
        fun correlation(lag: Int): Double {
            var sum = 0.0
            var power = 0.0
            for (i in lag until attacks.size) {
                val a = attacks[i]
                val b = attacks[i - lag]
                sum += a * b
                power += a * a + b * b
            }
            return if (power > 1e-7) 2 * sum / power else 0.0
        }
        val scores = DoubleArray(88)
        for (lag in 32..86) scores[lag] = .75 * correlation(lag) + .25 * correlation(2 * lag)
        var best = (33..85).maxBy { scores[it] }
        // A strong pulse can also match every second beat. Prefer its actual repetition rate.
        if (best >= 66) {
            val half = (best / 2..(best + 1) / 2).maxBy { scores[it] }
            if (scores[half] >= maxOf(.35, .65 * scores[best])) best = half
        }
        if (scores[best] < .35) return free
        val curvature = 2 * scores[best] - scores[best - 1] - scores[best + 1]
        val correction = if (curvature > 0.0) .5 * (scores[best + 1] - scores[best - 1]) / curvature else 0.0
        val period = (best + correction) * 10.0
        val phase = DoubleArray(best)
        for (i in attacks.indices) {
            val bin = round(i * 10.0 * best / period).toInt() % best
            phase[bin] += attacks[i]
        }
        val peak = phase.indices.maxBy { phase[it] + .5 * (phase[(it + 1) % best] + phase[(it + best - 1) % best]) }
        if (phase[peak] < attacks.max() * 2.5) return free
        return DesktopMixProfile(level, period, offset + peak * period / best, leadMs)
    }
}

internal data class DesktopMixProfile(
    val level: Float,
    val beatMs: Double = 0.0,
    val phaseMs: Double = 0.0,
    val leadMs: Long = 0L,
)

class DesktopMixPlan internal constructor(
    val durationMs: Long,
    private val ratio: Float,
    private val balance: Float,
    private val lead: Float,
) {
    fun gains(progress: Float): Pair<Float, Float> {
        val audible = ((progress - lead) / (1f - lead)).coerceIn(0f, 1f)
        val t = (.5 - .5 * cos(PI * audible)).toFloat()
        val incoming = t * balance / (1f - t + t * balance)
        return (1f - incoming) to incoming
    }

    // Preserve pitch via FFmpeg atempo and return to the requested speed before promotion.
    fun tempo(progress: Float): Float {
        val release = ((progress - .65f) / .35f).coerceIn(0f, 1f)
        return 1f + (ratio - 1f) * (1f - release * release * (3f - 2f * release))
    }
}

internal fun desktopMixPlan(
    outgoing: DesktopMixProfile,
    incoming: DesktopMixProfile,
    mediaEndMs: Long,
    speed: Float,
    maximumMs: Long,
): DesktopMixPlan? {
    if (maximumMs < 1000L || speed !in .5f..2f) return null
    val periodic = outgoing.beatMs > 0.0 && incoming.beatMs > 0.0
    val ratio = if (periodic) incoming.beatMs / outgoing.beatMs else 1.0
    val matched = periodic && abs(1.0 - ratio) <= .045 && speed * ratio in .5..2.0
    val target = when {
        matched -> outgoing.beatMs * 16 / speed
        periodic -> 2800.0
        incoming.level < .02f || outgoing.level < .02f -> 7600.0
        else -> 5000.0
    }.coerceAtMost(maximumMs.toDouble())
    val duration = if (matched) {
        // Start the incoming deck when the two beat phases coincide, within the budget.
        val start = mediaEndMs - target * speed
        val delta = outgoing.phaseMs - incoming.phaseMs / ratio - start
        val adjustment = delta - round(delta / outgoing.beatMs) * outgoing.beatMs
        val adjusted = target - adjustment / speed
        if (adjusted > maximumMs) adjusted - outgoing.beatMs / speed else adjusted
    } else {
        target
    }
    val balance = sqrt((outgoing.level + .008f) / (incoming.level + .008f)).coerceIn(.6f, 1.7f)
    val length = duration.roundToLong().coerceIn(1000L, maximumMs)
    val tempo = if (matched) ratio.toFloat() else 1f
    val lead = (incoming.leadMs / (length * speed * tempo)).coerceIn(0f, .55f)
    return DesktopMixPlan(length, tempo, balance, lead)
}
