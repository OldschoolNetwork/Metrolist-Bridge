package com.metrolist.desktop.state.playback

internal fun finiteWave(mode: String) = mode == "ai"

internal fun needsWavePage(mode: String, index: Int, size: Int) =
    !finiteWave(mode) && index >= 0 && size - index in 1..6

// On very small catalogues first exhaust fresh radio pages, then relax the history
// window only. Always exclude the current track and everything already queued ahead.
internal fun waveWindow(size: Int, index: Int, attempt: Int): Int {
    val upcoming = (size - index).coerceIn(0, size)
    val history = if (attempt < 3) 120 else minOf(32, index.coerceAtLeast(0) / 2)
    return minOf(size, upcoming + history)
}

// Start with a few anchors. Later batches come from radio, interleaved with unused anchors.
private val holidayPairs = listOf(
    "Wham! - Last Christmas" to "Дискотека Авария - Новогодняя",
    "Mariah Carey - All I Want for Christmas Is You" to "Верка Сердючка - Новогодняя",
    "ABBA - Happy New Year" to "Блестящие - Новогодняя песня",
    "Ed Sheeran & Elton John - Merry Christmas" to "Андрей Губин - Зима-холода",
    "Sia - Snowman" to "Людмила Гурченко - Пять минут",
    "Ariana Grande - Santa Tell Me" to "Воплі Відоплясова - Щедрик",
    "Kelly Clarkson - Underneath the Tree" to "Стекловата - Новый год",
    "Coldplay - Christmas Lights" to "Пламя - Снег кружится",
    "Brenda Lee - Rockin’ Around the Christmas Tree" to "Мумий Тролль - С Новым годом, крошка!",
    "Bobby Helms - Jingle Bell Rock" to "Друга Ріка - З Новим роком",
)

internal fun holidayAnchors(): List<String> =
    (holidayPairs.take(2) + holidayPairs.drop(2).shuffled()).flatMap { listOf(it.first, it.second) }

internal fun <T> alternating(first: List<T>, second: List<T>) = buildList {
    repeat(maxOf(first.size, second.size)) { i ->
        if (i < first.size) add(first[i])
        if (i < second.size) add(second[i])
    }
}

internal fun regional(text: String) = text.any { it in 'А'..'я' || it in "ЁёЇїЄєҐґІіЎў" }
private val winterWords = Regex("christmas|xmas|x-mas|new year|jingle|santa|snow|winter|sleigh|merry|mistletoe|holly|holiday|navidad|noël|natale|новогод|новоріч|нов[а-яії]+ (год|р[іо]к|рок)|рождеств|різдв|щедр|снег|сніг|зим[ауыноеі]|ёлоч|елоч|мороз|курант|декабр|ялинк|пять минут", RegexOption.IGNORE_CASE)
internal fun festiveTitle(text: String) = winterWords.containsMatchIn(text)
internal fun holidayKey(title: String): String {
    val clean = title.substringAfter(" - ").substringBefore(" (").substringBefore(" [").lowercase().trim()
    return when {
        "let it snow" in clean -> "let it snow"
        "white christmas" in clean -> "white christmas"
        "last christmas" in clean -> "last christmas"
        "all i want for christmas is you" in clean -> "all i want for christmas is you"
        else -> clean
    }
}
