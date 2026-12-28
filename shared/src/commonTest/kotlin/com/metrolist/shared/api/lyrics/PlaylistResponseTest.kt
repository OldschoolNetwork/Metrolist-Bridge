package com.metrolist.shared.api.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaylistResponseTest {
    @Test fun jsonMarkdownAndProse() {
        val expected = listOf("ABBA - Happy New Year", "Wham! - Last Christmas")
        for (reply in listOf(
            """Вот подборка:
            ```json
            {"lines":["ABBA - Happy New Year","Wham! - Last Christmas"]}
            ```""",
            """[{"artist":"ABBA","title":"Happy New Year"},{"artist":"Wham!","song":"Last Christmas"}]""",
            """<think>discard - this</think>
            1. **ABBA** — Happy New Year (1980)
            2) Wham! – Last Christmas — классика
            Хорошего праздника!""",
            """{"tracks":["ABBA - Happy New Year","Wham! - Last Christmas", "trunc""",
            """Happy New Year by ABBA
               - Wham! - Last Christmas""",
        )) assertEquals(expected,parsePlaylistResponse(reply, 20))
    }

    @Test fun doNotStripNumbersInArtistNames() {
        assertEquals(listOf("50 Cent - Candy Shop"),parsePlaylistResponse("50 Cent - Candy Shop",1))
        assertEquals(emptyList<String>(),parsePlaylistResponse("No results.",12))
    }
}
