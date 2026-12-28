package com.metrolist.android.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class AutoMixTest {
    @Test fun fallbackRespondsToAudioAndDurations() {
        val long = liveMix(240000, 260000, 216500, 1f)!!
        val short = liveMix(120000, 260000, 96000, 1f)!!
        val dip = liveMix(240000, 260000, 216500, .25f)!!
        assertTrue(long.finish - long.start > short.finish - short.start)
        assertEquals(216500L, dip.start)
        assertTrue(long.start > dip.start)
        assertNull(liveMix(240000, 0, 230000, .9f))
    }

    @Test fun meterRespondsToDropAndDoesNotConsumeAudio() {
        val meter = MixMeter()
        for (step in 0..249) {
            val data = ByteBuffer.allocate(480 * 4).order(ByteOrder.nativeOrder())
            repeat(960) { data.putShort(if (step < 200) 15000 else 100) }
            data.flip()
            meter.measure(data, 2, 48000)
            assertEquals(0, data.position())
        }
        assertTrue(meter.ratio < .48f)
    }

    @Test fun energyPlanWorksWithoutBeatGrid() {
        val tail = DjScan(120000.0, DoubleArray(12000) { (12000 - it) / 12.0 }, emptyList())
        val head = DjScan(0.0, DoubleArray(12000) { it / 12.0 }, emptyList())
        val mix = energyMix(tail, head, 180000, 220000)!!
        assertEquals(1f, mix.speed, .001f)
        assertEquals(0.0, mix.period, .001)
        assertTrue(mix.start >= 120000 && mix.finish <= 180000)
    }

    @Test fun effectsStayFiniteAndIsolateChannels() {
        for (rate in listOf(44100,48000)) for (period in listOf(500.0,0.0,-1.0)) {
            val plan = DjPlan(0,12000,0,1f,period)
            val left = AutoMixFx(rate, 2, false, plan)
            val right = AutoMixFx(rate, 2, true, plan)
            var changed = 0
            for (i in 0..600) {
                val gain = i/600f
                val n = rate / 50
                left.begin(1-gain, n)
                right.begin(gain, n)
                repeat(n) { j ->
                    val x = 16000f * sin(2*PI*(70 + i%13)*(i*n+j)/rate).toFloat()
                    left.frame()
                    right.frame()
                    val a = left.sample(x, 0)
                    val b = right.sample(x, 0)
                    assertTrue(a.isFinite() && b.isFinite() && abs(a) <= 32768 && abs(b) <= 32768)
                    if (abs(b - gain*x) > 200) changed++
                    assertEquals(0f, left.sample(0f, 1), .01f)
                    assertEquals(0f, right.sample(0f, 1), .01f)
                    if (i == 600 && j == n-1) {
                        assertEquals(0f, a, 5f)
                        assertEquals(x, b, 5f)
                    }
                }
            }
            assertTrue(changed > 5000)
        }
    }
}
