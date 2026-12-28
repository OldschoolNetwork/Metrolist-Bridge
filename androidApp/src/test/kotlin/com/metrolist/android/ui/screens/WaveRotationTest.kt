package com.metrolist.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class WaveRotationTest {
    @Test fun onlyExplicitPlaylistStops() {
        for (mode in listOf("", "mood", "activity", "event", "artist", "holiday")) {
            assertFalse(needsWavePage(mode, -1, 5))
            assertFalse(needsWavePage(mode, 10, 17))
            assertTrue(needsWavePage(mode, 11, 17))
            assertTrue(needsWavePage(mode, 16, 17))
            assertFalse(needsWavePage(mode, 17, 17))
        }
        assertFalse(needsWavePage("ai", 16, 17))
    }

    @Test fun freshFirstAndNeverRepeatUpcoming() {
        for (size in 1..250) for (index in (size - 6).coerceAtLeast(0) until size) {
            for (attempt in 0..3) {
                val window = waveWindow(size, index, attempt)
                assertTrue(window in (size-index)..size)
                if (attempt < 3) assertTrue(window >= minOf(size,120))
            }
        }
        assertEquals(8, waveWindow(8,7,0))
        assertEquals(4, waveWindow(8,7,3))
    }

    @Test fun openingAndRotation() {
        repeat(40) {
            val songs = holidayAnchors()
            assertTrue(songs[0].startsWith("Wham!"))
            assertTrue(songs[2].startsWith("Mariah Carey"))
            songs.forEachIndexed { i, song -> assertEquals(i % 2 == 1, regional(song)) }
            assertEquals(songs.size, songs.distinct().size)
        }
        assertEquals(listOf(1,2,3,4,5), alternating(listOf(1,3), listOf(2,4,5)))
        assertEquals(listOf(1,2), alternating(emptyList(), listOf(1,2)))
    }

    @Test fun skipHolidayCoversAndOffTopicTracks() {
        assertTrue(festiveTitle("Happy New Year"))
        assertTrue(festiveTitle("З Новим роком"))
        assertTrue(festiveTitle("Новогодняя"))
        assertFalse(festiveTitle("Summer of 69"))
        assertEquals(holidayKey("Let It Snow!"), holidayKey("Let It Snow, Let It Snow (Remastered)"))
        assertEquals(holidayKey("Bing - White Christmas"), holidayKey("White Christmas [Cover]"))
    }
}
