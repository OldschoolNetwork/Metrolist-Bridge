package com.metrolist.android.playback

import java.nio.ByteBuffer
import kotlin.math.*

/** If tempos disagree, prefer a dip in the outro and a gradual rise in the intro. Never retime these. */
internal fun energyMix(tail: DjScan, head: DjScan, end: Long, incoming: Long, advice: MixAdvice? = null): DjPlan? {
    val decoded = min(end, (tail.origin + tail.energy.size * 5).toLong())
    if (end - decoded > 1200) return null
    val last = min(decoded,tail.audibleEnd.toLong())
    val window = minOf(60000L, (end * .42).toLong(), (last - tail.origin).toLong())
    val intro = minOf(60000L, (incoming * .45).toLong(), head.energy.size * 5L)
    var result: DjPlan? = null
    var high = Double.NEGATIVE_INFINITY
    // Avoid removing audible intros when there is no reliable beat grid.
    var silence = head.audibleStart.toLong().coerceAtLeast(0)
    while (silence + 5000 < intro && head.strength(silence.toDouble(), 250.0) < .04) silence += 250
    // Don't transplant a loud club effect into a loosely metered or quiet passage,
    // even when the provider explicitly asks for it. Keep soft vocals and pickups.
    val busyOut = tail.strength(last-3400.0,3200.0)
    val busyIn = head.strength(silence.toDouble(),3200.0)
    val dense = min(busyOut,busyIn)
    // Without a shared beat, leave room for a smooth handover even if both
    // tracks enter at full level. Preserve very short clips when the available
    // audio cannot accommodate a normal fade.
    val shortest = minOf(3500L, window, intro - silence).takeIf { it >= 2100L } ?: return null
    val ceiling = if (dense > .5) 8000L else if (dense > .22) 13500L else 21000L
    val preferred = 10500 - 7200*dense.coerceAtMost(1.0)
    for (length in shortest..minOf(window, intro - silence, ceiling) step 125L) {
        val start = last - length
        val step = length / 12.0
        val dip = tail.strength(start.toDouble(), 450.0)
        var score = tail.strength(start - 850.0, 850.0) - dip
        var audible = 0.0
        for (i in 0..11) {
            val left = tail.strength(start + i*step, step)
            val right = head.strength(silence + i*step, step)
            val f = (i + .5) / 12
            score -= abs(left*(1-f) + right*f - .65)*.23 + min(left,right)*.11
            audible += right
        }
        if (dip < .05 || audible < 1.0 || tail.strength(start.toDouble(), step*4) < .05) continue
        val change = head.strength(silence + length - step, step) - head.strength(silence.toDouble(), step)
        score += change * .7 - abs(length-preferred)/13500.0
        if (advice != null) score -= min(1.0,abs(length-advice.overlap)/8000.0)*.5
        val leftMid = tail.mid(start+step*3,step*6)
        val rightMid = head.mid(silence+step*3,step*6)
        score -= max(0.0,min(leftMid,rightMid)-.50)*length/5500
        if (score > high) {
            high = score
            result = DjPlan(start, last, silence, 1f, 0.0, effect = "gentle")
        }
    }
    return result?.balanced(tail,head)
}

// Streaming fallback. Sample every 16 frames in the audio thread, with no allocations or network I/O.
internal class MixMeter {
    private var fast = 0f
    private var slow = 0f
    private var elapsed = 0f
    @Volatile var ratio = 1f
        private set
    fun clear() { fast = 0f; slow = 0f; elapsed = 0f; ratio = 1f }
    fun measure(input: ByteBuffer, channels: Int, sampleRate: Int) {
        val stride = channels * 32
        var pos = input.position()
        var sum = 0f
        var n = 0
        while (pos + 1 < input.limit()) {
            sum += abs(input.getShort(pos).toInt())
            n++
            pos += stride
        }
        if (n == 0) return
        val dt = input.remaining() / (2f * channels * sampleRate)
        elapsed += dt
        val level = sum / n
        fast += (level-fast) * (dt/(dt+.22f))
        slow += (level-slow) * (dt/(dt+2.8f))
        ratio = if (elapsed > 1.5f && slow > 24f) (fast / slow).coerceIn(0f, 2f) else 1f
    }
}

internal fun liveMix(end: Long, incoming: Long, position: Long, ratio: Float): DjPlan? {
    if (end <= 0 || position >= end || incoming <= 0) return null
    val ceiling = minOf(24000L, end / 4, incoming / 4)
    if (ceiling < 1000) return null
    val base = (minOf(end,incoming) * .067).toLong().coerceIn(3300L, 15600L)
    val length = (base * (1.28f - .42f * ratio)).toLong().coerceIn(1000L, ceiling)
    // Bring the next track in earlier when there is a strong natural break.
    val atDip = ratio < .48f && (end - position) <= ceiling
    return DjPlan(if (atDip) position else end - length, end, 0, 1f, -1.0, effect = "gentle")
}

/** Per-player, per-channel PCM effects. Buffers are allocated before the transition starts. */
internal class AutoMixFx(
    val rate: Int,
    val channels: Int,
    val incoming: Boolean,
    plan: DjPlan,
) {
    private val duration = (plan.finish - plan.start).coerceAtLeast(1L)
    private val aligned = plan.period > 0.0 && plan.effect != "gentle"
    private val pivot = plan.swap.coerceIn(.25f, .75f)
    private val beat = if (aligned) (plan.period / duration).toFloat() else 0f
    private val balance = (if (incoming) plan.balance else -plan.balance).coerceIn(-.32f, .32f)
    private val initial = if (incoming) 0f else 1f
    private val bass = Ramp(initial)
    private val body = Ramp(initial)
    private val treble = Ramp(initial)
    private val send = Ramp(0f)
    private val low = FloatArray(channels)
    private val mid = FloatArray(channels)
    private val lowAlpha = coefficient(155.0)
    private val midAlpha = coefficient(3300.0)
    private var progress = 0f
    private var remaining = 0

    // Missing, unrecognised and unaligned effects always have a dry signal path.
    // Neither a bass-level difference alone nor a provider's "loop" is sufficient.
    private val kick =
        if (aligned && !incoming && plan.effect == "loop" && plan.carry > 0f && beat <= .125f) {
            KickLoop(plan.period, plan.carry.coerceAtMost(1f))
        } else {
            null
        }
    private val echo =
        if (aligned && !incoming && plan.effect == "echo" && beat <= .25f) Echo(plan.period) else null

    private fun coefficient(hz: Double) = (1.0 - exp(-2 * PI * hz / rate)).toFloat()

    private class Ramp(initial: Float) {
        var value = initial
            private set
        private var target = initial
        private var step = 0f

        fun to(next: Float, frames: Int) {
            target = next
            step = (next - value) / frames
        }

        fun advance(last: Boolean) {
            value = if (last) target else value + step
        }
    }

    private fun smooth(x: Float, from: Float, to: Float): Float {
        val u = ((x - from) / (to - from)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    private fun power(fraction: Float): Float =
        sqrt((if (incoming) fraction else 1f - fraction).coerceIn(0f, 1f))

    // Both decks receive the same linear progress, including the non-grid fallback.
    // Apply each fader curve once, then interpolate in audio frames across short packets.
    fun begin(gain: Float, frames: Int) {
        val x = (if (incoming) gain else 1f - gain).coerceIn(0f, 1f)
        if (x == progress) return
        progress = x
        remaining = max(frames, rate / 200)
        val center = 4f * x * (1f - x)
        if (!aligned) {
            body.to(power(smooth(x, 0f, 1f)) * (1f + center * balance.coerceAtMost(0f)), remaining)
            return
        }

        // Bass crosses on the chosen beat. Hihats arrive before the vocal handover.
        // A pivot-biased curve keeps the endpoints exactly dry even for early swaps.
        val width = (beat * .85f).coerceIn(.02f, .17f)
        val handover = x * (1f - pivot) / (pivot + x * (1f - 2f * pivot))
        val trim = 1f + center * (balance.coerceAtMost(.07f) - .07f)
        bass.to(power(smooth(x, pivot - width, pivot + width)) * trim, remaining)
        body.to(power(smooth(handover, .09f, .91f)) * trim, remaining)
        treble.to(power(smooth(handover, 0f, .83f)) * trim, remaining)
        if (kick != null || echo != null) {
            val start = if (kick != null) pivot - width else max(0f, pivot - 1.5f * beat)
            val peak = min(.92f, pivot + .5f * beat)
            val end = min(1f, pivot + (if (kick != null) 4f else 3f) * beat)
            val envelope = smooth(x, start, peak) * (1f - smooth(x, peak, end))
            kick?.freezeIfReady(x)
            send.to(if (kick != null && !kick.frozen) 0f else envelope, remaining)
        }
    }

    fun frame() {
        if (remaining == 0) return
        val last = --remaining == 0
        body.advance(last)
        if (aligned) {
            bass.advance(last)
            treble.advance(last)
            send.advance(last)
        }
    }

    fun sample(input: Float, ch: Int): Float {
        if (!aligned) return input * body.value
        low[ch] += lowAlpha * (input - low[ch])
        mid[ch] += midAlpha * (input - mid[ch])
        // Complementary bands reconstruct the original PCM exactly at unity.
        var y = input * treble.value +
            mid[ch] * (body.value - treble.value) +
            low[ch] * (bass.value - body.value)
        if (kick != null) {
            y += kick.sample(low[ch], ch) * send.value * (1f - bass.value)
        } else if (echo != null) {
            y += echo.sample(input - mid[ch] + .18f * (mid[ch] - low[ch]), ch) * send.value
        }
        return y.coerceIn(-32768f, 32767f)
    }

    // Capture two beats of *transient* low end, rejecting sustained notes, vocals
    // and DC. Crossfade the seam without shortening the period of the repeated beat.
    private inner class KickLoop(period: Double, strength: Float) {
        private val length = (period * rate * .002).roundToInt().coerceIn(8, rate * 2)
        private val overlap = min(rate / 100, length / 8)
        private val ring = FloatArray((length + overlap) * channels)
        private val cutoff = coefficient(125.0)
        private val subCutoff = coefficient(30.0)
        private val attack = coefficient(22.0)
        private val release = coefficient(2.3)
        private val level = coefficient(.85)
        private val filtered = FloatArray(channels)
        private val sub = FloatArray(channels)
        private val fast = FloatArray(channels)
        private val slow = FloatArray(channels)
        private val amount = strength * .65f
        private var write = 0
        private var full = false
        private var phase = 0
        var frozen = false
            private set

        fun freezeIfReady(x: Float) {
            if (full && x >= pivot - .35f * beat && x <= pivot + .5f * beat) frozen = true
        }

        fun sample(bass: Float, ch: Int): Float {
            if (!frozen) {
                filtered[ch] += cutoff * (bass - filtered[ch])
                sub[ch] += subCutoff * (filtered[ch] - sub[ch])
                val pulse = filtered[ch] - sub[ch]
                val levelDelta = abs(pulse) - fast[ch]
                fast[ch] += (if (levelDelta > 0f) attack else release) * levelDelta
                slow[ch] += level * (fast[ch] - slow[ch])
                val floor = slow[ch] + 64f
                val gate = ((fast[ch] - floor * 1.14f) / floor).coerceIn(0f, 1f)
                ring[write] = pulse * gate * amount
                if (++write == ring.size) {
                    write = 0
                    full = true
                }
                return 0f
            }
            var value = ring[(write + (phase + overlap) * channels + ch) % ring.size]
            val seam = phase - (length - overlap)
            if (seam >= 0) {
                val next = ring[(write + seam * channels + ch) % ring.size]
                value += (next - value) * (seam.toFloat() / overlap)
            }
            if (ch == channels - 1 && ++phase == length) phase = 0
            return value
        }
    }

    // Dotted eighth-note send, with a short all-pass diffuser and damped feedback.
    private inner class Echo(period: Double) {
        private val delay = FloatArray((period * rate * .00075).roundToInt().coerceIn(1, rate) * channels)
        private val diffuser = FloatArray((rate * .037).roundToInt() * channels)
        private val filtered = FloatArray(channels)
        private val damping = coefficient(4100.0)
        private var tap = 0
        private var scatter = 0

        fun sample(input: Float, ch: Int): Float {
            filtered[ch] += damping * (delay[tap] - filtered[ch])
            val bounce = filtered[ch]
            delay[tap] = input + bounce * .24f
            if (++tap == delay.size) tap = 0
            val diffuse = diffuser[scatter] - bounce * .43f
            diffuser[scatter] = bounce + diffuse * .43f
            if (++scatter == diffuser.size) scatter = 0
            return .14f * bounce + .07f * diffuse
        }
    }
}
