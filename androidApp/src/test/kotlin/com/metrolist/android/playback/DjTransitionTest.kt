package com.metrolist.android.playback

import org.junit.Assert.*
import org.junit.Test

class DjTransitionTest {
    // One minute of 5 ms energy frames. The songs are each three minutes long.
    private fun transition(outro: Int, intro: Int, delay: Int = 0, bpm: Double = 120.0, quiet: Int = 0): DjPlan? {
        val tail = DjScan(120000.0, DoubleArray(12000) { i ->
            val t = (12000 - i) * .005
            when {
                t <= quiet -> .0
                t > outro -> .68
                else -> .08 + .92 * (t - quiet) / (outro - quiet)
            } * 100
        }, listOf(BeatGrid(500.0, 150000.0)))
        val head = DjScan(.0, DoubleArray(12000) { i ->
            val t = i * .005 - delay
            when {
                t < 0 -> .0
                t >= intro -> .78
                else -> .05 + .95 * t / intro
            } * 100
        }, listOf(BeatGrid(60000 / bpm, 30000.0)))
        return chooseTransition(tail, head, 180000, 180000)
    }

    @Test fun startDependsOnTheEnvelopesAtConstantTempo() {
        assertEquals(170000L, transition(10, 10)!!.start)
        assertEquals(150000L, transition(32, 30, delay = 4)!!.start)
        assertEquals(126000L, transition(54, 54)!!.start)
    }

    @Test fun seekWithinTheIntroAndFinishBeforeSilence() {
        assertEquals(44000L, transition(18, 12, delay = 44)!!.cue)
        assertEquals(170000L, transition(20, 10, quiet = 10)!!.finish)
    }

    @Test fun rejectIncompatibleTempos() {
        assertNull(transition(20, 20, bpm = 150.0))
    }

    @Test fun neverExceedEitherWindow() {
        for (i in 4..60 step 2) {
            val plan = transition(i, 64 - i, delay = i / 2) ?: continue
            assertTrue(plan.start >= 120000 && plan.finish <= 180000 && plan.start < plan.finish)
            assertTrue(plan.cue >= 0 && plan.cue + (plan.finish - plan.start) * plan.speed <= 60002)
        }
    }
}
