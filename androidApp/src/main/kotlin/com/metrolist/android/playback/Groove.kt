package com.metrolist.android.playback

import kotlin.math.*

/**
 * Evidence at each beat, in the actual transition window. Beat This can find meter
 * in a piano ballad, but meter alone does not mean that a kick can be sampled.
 */
internal class Groove(private val side: DjScan, predicted: BeatGrid) {
    private val length = predicted.periodMs
    private val first = side.origin + (predicted.phaseMs - side.origin).mod(length)
    private val hits = DoubleArray((side.energy.size * 5 / length).toInt() + 1)
    private val offsets = DoubleArray(hits.size)
    private val kicks = DoubleArray(hits.size)
    private val reference = side.energy.sortedArray().let { it[it.size * 9 / 10].coerceAtLeast(1.0) }
    private val flux = DoubleArray(side.energy.size)
    val grid: BeatGrid

    init {
        val bass = side.bass ?: side.energy
        val high = side.treble
        for (i in 10 until flux.size - 4) {
            // Relative attacks suppress sustained bass notes. Retain a separate
            // measure of broadband attack; a high level by itself is not a drum.
            val lowAttack = max(0.0, (bass[i+3]+bass[i+2]+bass[i+1])/3 - (bass[i-4]+bass[i-7]+bass[i-10])/3)
            val highAttack = if (high == null) 0.0 else
                max(0.0, (high[i]+high[i+1])*.5 - (high[i-2]+high[i-4])*.5)
            val attack = max(0.0,side.energy[i+1] - (side.energy[i-5]+side.energy[i-9])*.5)
            flux[i] = (.46*attack + .40*lowAttack + .65*highAttack) / reference
        }
        for (i in hits.indices) {
            val pos = ((first+i*length-side.origin)/5).roundToInt()
            val lo = max(10,pos-10)
            val hi = min(flux.size-5,pos+10)
            if (lo >= hi) continue
            var peak = lo
            for (j in lo..hi) if (flux[j] > flux[peak]) peak = j
            offsets[i] = (peak-pos)*5.0
            var off = 0.0
            var n = 0
            for (j in max(0,pos-35)..min(pos+35,flux.lastIndex)) {
                if (abs(j-pos) > 11) { off += flux[j]; n++ }
            }
            hits[i] = ((flux[peak] - off / max(1,n)*1.8 - .055)/.34).coerceIn(0.0,1.0)
            val before = (bass[peak-10]+bass[peak-6]+bass[peak-4])/3
            val thump = (bass[peak+1]+bass[peak+2]+bass[peak+3])/3
            val ratio = ((thump-before)/reference-.10)/.46
            val edge = if (high == null) 0.0 else
                ((high[peak]+high[peak+1]+high[peak+2])/(reference*3)-.017)/.11
            kicks[i] = min(hits[i],ratio.coerceIn(0.0,1.0)) * (.65+.35*edge.coerceIn(0.0,1.0))
        }
        // Correct a consistent detector latency, but never move a grid towards
        // an isolated snare or an off-beat pickup.
        val sharp = hits.indices.filter { hits[it] > .45 }.map { offsets[it] }.sorted()
        val median = if (sharp.isEmpty()) 0.0 else sharp[sharp.size/2]
        val locked = sharp.count { abs(it-median) <= 13.0 }
        grid = if (locked >= 7 && locked >= sharp.size*.6 && abs(median) <= 35)
            predicted.copy(phaseMs=predicted.phaseMs+median) else predicted
    }

    private fun average(values: DoubleArray, start: Double, duration: Double): Double {
        var sum = 0.0
        val lo = ceil((start-first-55)/length).toInt().coerceAtLeast(0)
        val hi = ceil((start+duration-first-55)/length).toInt().coerceAtMost(values.size)
        for (i in lo until hi) sum += values[i]
        return sum / max(1,hi-lo)
    }

    fun pulse(t: Double, n: Double) = average(hits,t,n)
    fun drum(t: Double, n: Double) = average(kicks,t,n)

    fun steady(t: Double, n: Double): Boolean {
        val lo = ceil((t-first-55)/length).toInt().coerceAtLeast(0)
        val hi = ceil((t+n-first-55)/length).toInt().coerceAtMost(hits.size)
        if (hi-lo < 6) return false
        var count = 0
        for (i in lo until hi) if (kicks[i] > .39 && abs(offsets[i] - (grid.phaseMs-first+length*.5).mod(length) + length*.5) < 19) count++
        return count >= (hi-lo)*.70
    }
}

internal fun DjPlan.perform(a: Groove?, b: Groove?, advice: MixAdvice?): DjPlan {
    if (a == null || b == null || period <= 0) return copy(effect="gentle",carry=0f)
    val n = (finish-start).toDouble()
    val exchange = start+n*swap
    val landing = cue+n*swap*speed
    val out = a.drum(exchange-6*period,6*period)
    val incoming = b.drum(landing,4*period*speed)
    val steady = n >= period*16 && period in 330.0..593.0 &&
        a.steady(exchange-8*period,8*period) && a.drum(exchange-3*period,3*period) > .50
    val canLoop = steady && out > .53 && incoming < .16 && b.pulse(landing,8*period*speed) > .25 &&
        b.drum(landing+4*period*speed,8*period*speed) > .30 && abs(speed-1f) <= .04
    val effect = when {
        advice?.effect == "blend" || advice?.effect == "gentle" -> "blend"
        canLoop && advice?.effect != "echo" -> "loop"
        steady && incoming > .4 && (advice?.effect == "echo" || out > .75 && b.pulse(landing,period*4*speed) > .76) -> "echo"
        else -> "blend"
    }
    return copy(effect=effect,carry=if (effect=="loop") min(.82,out).toFloat() else 0f)
}
