package com.metrolist.android.playback

import kotlin.math.*

// Beat This! small0, 30 s at 50 frames per second. See assets/musicbridge/LICENSE-Beat-This.txt.
internal object BeatFeatures {
    private val hann = DoubleArray(1024) { 0.5 - 0.5 * cos(it * PI / 512) }
    private val cosine = DoubleArray(512) { cos(it * PI / 512) }
    private val sine = DoubleArray(512) { -sin(it * PI / 512) }
    private fun mel(hz: Double) = if (hz < 1000) hz * 0.015 else 15 + 27 * ln(hz / 1000) / ln(6.4)
    private fun freq(m: Double) = if (m < 15) m / 0.015 else 1000 * 6.4.pow((m - 15) / 27)
    private val edges = DoubleArray(130) { freq(mel(30.0) + it * (mel(11000.0) - mel(30.0)) / 129) }
    private val weights = Array(128) { i ->
        DoubleArray(513) { j ->
            val f = j * 22050.0 / 1024
            max(0.0, min((f - edges[i]) / (edges[i+1] - edges[i]), (edges[i+2] - f) / (edges[i+2] - edges[i+1])))
        }
    }

    private fun fft(x: DoubleArray, y: DoubleArray) {
        var span = 1
        while (span < 1024) {
            for (base in 0 until 1024 step span * 2) {
                for (j in 0 until span) {
                    val k = j * 512 / span
                    val l = base + j
                    val r = l + span
                    val re = x[r] * cosine[k] - y[r] * sine[k]
                    val im = y[r] * cosine[k] + x[r] * sine[k]
                    x[r] = x[l] - re
                    y[r] = y[l] - im
                    x[l] += re
                    y[l] += im
                }
            }
            span *= 2
        }
    }

    fun spect(pcm: ShortArray, size: Int, rate: Int): FloatArray {
        require(rate in 8000..192000 && size >= rate * 6)
        val frames = min(1500, (size.toLong() * 50 / rate).toInt())
        val result = FloatArray(1500 * 128)
        val re = DoubleArray(1024)
        val im = DoubleArray(1024)
        val scale = rate / 22050.0
        // Low pass before resampling to the training sample rate.
        val mono = FloatArray(size)
        var v = 0.0
        val alpha = 1 - exp(-2 * PI * 10500 / rate)
        for (i in mono.indices) {
            v += alpha * (pcm[i] / 32768.0 - v)
            mono[i] = v.toFloat()
        }
        for (t in 0 until frames) {
            for (i in 0..1023) {
                val position = abs(t * 441 + i - 512) * scale
                val idx = position.toInt().coerceAtMost(size - 2)
                val sample = if (position >= size - 1) 0.0 else mono[idx] + (mono[idx+1] - mono[idx]) * (position - idx)
                re[Integer.reverse(i) ushr 22] = sample * hann[i]
            }
            im.fill(0.0)
            fft(re, im)
            for (k in 0..512) re[k] = sqrt(re[k]*re[k] + im[k]*im[k]) / 32
            for (i in 0..127) {
                var value = 0.0
                for (k in (edges[i]*1024/22050).toInt()..(edges[i+2]*1024/22050).toInt()) value += re[k] * weights[i][k]
                result[t * 128 + i] = ln1p(1000 * value).toFloat()
            }
        }
        return result
    }

    fun grid(beat: FloatArray, down: FloatArray, durationMs: Double, origin: Double): BeatGrid? {
        val end = min((durationMs / 20).toInt(), beat.size) - 4
        val peaks = (4 until end).filter { i ->
            beat[i] > 0f && (i-3..i+3).all { it == i || beat[it] < beat[i] }
        }
        if (peaks.size < 8) return null
        val gaps = peaks.zipWithNext { l, r -> r - l }.sorted()
        val median = gaps[gaps.size/2]
        if (median !in 16..43) return null
        val valid = gaps.filter { abs(it - median) <= 2 }
        if (valid.size < gaps.size * 0.75) return null
        // Fitting the full grid removes the tempo error from quantizing the first and
        // last peaks to 20 ms. Ignore missing and spurious detections when fitting.
        val initial = valid.average()
        val anchor = peaks.maxBy { down[it] }
        val points = peaks.map { ((it-anchor)/initial).roundToInt() to it }
            .filter { (n, i) -> abs(i-anchor-n*initial) <= 3 }
        if (points.size < peaks.size*.75) return null
        val center = points.map { it.first }.average()
        val mean = points.map { it.second }.average()
        val slope = points.sumOf { (n,i) -> (n-center)*(i-mean) } / points.sumOf { (n,_) -> (n-center).pow(2) }
        if (!slope.isFinite() || abs(slope-initial) > .4) return null
        val bpm = 3000/slope
        val period = if (points.size >= 30 && abs(bpm-bpm.roundToInt()) < .11) 3000.0/bpm.roundToInt() else slope
        val barPhase = (0..3).maxBy { k -> points.filter { it.first.mod(4)==k }
            .sumOf { (_,i) -> 1.0/(1.0+exp(-down[i].toDouble())) } }
        val intercepts = points.map { (n,i) -> i-n*period }.sorted()
        return BeatGrid(period*20,origin+(intercepts[intercepts.size/2]+barPhase*period)*20)
    }
}
