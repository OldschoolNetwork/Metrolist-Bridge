package com.metrolist.android.playback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MixWindowTest {
    private fun side(tail: Boolean, period: Double, quiet: Int): DjScan {
        val a = DoubleArray(12000) { if (if (tail) it >= 12000-quiet else it < quiet) 0.0 else 1000.0 }
        val low = DoubleArray(12000) { if (!tail && it < 9000) 0.0 else a[it] }
        return DjScan(if (tail) 120000.0 else 0.0,a,listOf(BeatGrid(period,0.0,true)),low,a)
    }

    @Test fun trimBothEndsEvenWithUnsafeCloudTiming() {
        val a = side(true,500.0,210)
        val b = side(false,500.0,390)
        val bad = MixAdvice(700.0,0.0,500.0,"loop")
        for (p in listOf(chooseTransition(a,b,180000,180000,bad),energyMix(a,b,180000,180000,bad))) {
            requireNotNull(p)
            assertTrue(p.start < 178950 && p.finish <= 179000 && p.cue >= 1825)
        }
    }

    @Test fun silenceIsNeverAValidMix() {
        val a = side(true,500.0,12000)
        val b = side(false,500.0,0)
        assertNull(chooseTransition(a,b,180000,180000))
        assertNull(energyMix(a,b,180000,180000))
    }

    @Test fun incompatibleTempoUsesAnEnvelopeInsteadOfASnap() {
        val a = side(true,500.0,200)
        val b = side(false,400.0,0)
        val p = chooseTransition(a,b,180000,180000) ?: energyMix(a,b,180000,180000)!!
        assertTrue(p.finish-p.start >= 3500 && p.speed == 1f)
    }

    @Test fun tonalProfileIdentifiesConcertA() {
        for (hz in listOf(8000,44100,48000)) {
            val samples = ShortArray(hz) { (12000*sin(it*2*PI*440/hz)).toInt().toShort() }
            val profile = tonalProfile(samples,hz,hz).single()
            assertEquals(0,profile.indices.maxByOrNull { profile[it] })
        }
    }
}
