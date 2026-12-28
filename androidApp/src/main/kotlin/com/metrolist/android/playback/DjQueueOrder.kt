package com.metrolist.android.playback

import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.LyricsEntity
import com.metrolist.shared.model.LyricsEntry
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.playback.MusicQueueEntry
import com.metrolist.shared.playback.QUEUE_SOURCE_ADDED_MANUALLY
import com.metrolist.shared.playback.isRecommendationGeneratedQueueSource
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.max

/** Session cues are absolute line starts in the audio timelines, not display timestamps. */
internal object LyricCues {
    private val cues = linkedMapOf<Pair<String, String>, Pair<Long, Long>>()
    private val tempos = linkedMapOf<String, Double>()

    @Synchronized
    fun get(outId: String, inId: String): Pair<Long, Long>? =
        if (Settings.shared.bridgeDjOrder) cues[outId to inId] else null

    @Synchronized
    fun rememberTempo(id: String, bpm: Double) {
        if (id.isBlank() || bpm !in 40.0..250.0) return
        tempos[id] = bpm
        if (tempos.size > 512) tempos.remove(tempos.keys.first())
    }

    @Synchronized
    fun tempo(id: String) = tempos[id]

    @Synchronized
    fun publish(additions: Map<Pair<String, String>, Pair<Long, Long>>) {
        cues.putAll(additions)
        while (cues.size > 96) cues.remove(cues.keys.first())
    }

    @Synchronized
    fun clear() = cues.clear()
}

/**
 * Process the current window once. Reordering entries preserves the selected occurrence,
 * so our own reorder does not trigger a new pass. The underlying playlist never changes.
 */
internal suspend fun watchDjQueue(
    player: AndroidPlaybackPlayer,
    wave: Boolean,
    canChange: () -> Boolean,
    onSave: () -> Unit,
) {
    var plannedThrough = -1
    val queue = player.queueState.map { state ->
        state.entries.getOrNull(state.currentIndex)?.key to state.entries.size
    }.distinctUntilChanged()
    queue.combine(snapshotFlow { Settings.shared.bridgeDjOrder }) { marker, enabled ->
        marker to enabled
    }.collectLatest { (_, enabled) ->
        if (!enabled) {
            LyricCues.clear()
            plannedThrough = -1
            return@collectLatest
        }
        val snapshot = player.queueState.value
        val index = snapshot.currentIndex
        val entries = snapshot.entries
        if (index !in entries.indices || index >= entries.lastIndex || plannedThrough > index + 8 || !canChange()) return@collectLatest
        val first = max(index + 1, plannedThrough + 1)
        if (first > entries.lastIndex) return@collectLatest
        val end = minOf(first + 32, entries.size)
        val window = entries.subList(first - 1, end)
        val shuffle = player.isShuffleEnabled
        val plan = try {
            withContext(Dispatchers.Default) {
                val dao = GlobalContext.get().get<MusicDatabase>().dao()
                val features = window.map { entry ->
                    currentCoroutineContext().ensureActive()
                    val row = dao.cachedLyrics(entry.song.id)
                    val raw = row?.userLyrics ?: row?.takeUnless { it.provider == LyricsEntity.LYRICS_NOT_FOUND }?.lyrics
                    val lines = raw?.takeIf { it.length <= 250_000 }?.let(LyricsUtils::parseLyrics).orEmpty()
                    profile(entry, lines, row?.offsetMs ?: 0)
                }
                arrange(features, wave)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Timber.tag("BridgeMix").w("Local cue search unavailable: %s", e.javaClass.simpleName)
            return@collectLatest
        }

        val active = player.queueState.value
        if (!canChange() || !Settings.shared.bridgeDjOrder || player.isShuffleEnabled != shuffle ||
            active.currentIndex != index || active.entries.size != entries.size ||
            window.indices.any { active.entries[first - 1 + it].key != window[it].key }
        ) return@collectLatest

        plannedThrough = end - 1
        // Never replace a prepared deck close to the handoff, including after seeking.
        if (first == index + 1) {
            val length = player.duration.value.takeIf { it > 0 } ?: entries[index].song.duration?.times(1000L)
            val position = player.currentPosition.value
            if (position > 1500L && (length == null || length - position < 65000L)) {
                plannedThrough = index + 1
                return@collectLatest
            }
        }
        LyricCues.publish(plan.cues)
        if (plan.order.indices.all { it == plan.order[it] }) return@collectLatest
        val permutation = entries.indices.toMutableList()
        plan.order.forEachIndexed { target, source -> permutation[first - 1 + target] = first - 1 + source }
        player.reorderQueue(permutation)
        onSave()
    }
}

private data class Phrase(val words: List<String>, val positionMs: Long?)

private data class Profile(
    val song: SongItem,
    val intro: List<Phrase>,
    val outro: List<Phrase>,
    val title: Set<String>,
    val inThemes: Set<Int>,
    val outThemes: Set<Int>,
    val bpm: Double?,
)

private data class OrderPlan(
    val order: List<Int>,
    val cues: Map<Pair<String, String>, Pair<Long, Long>>,
)

private data class Match(val score: Double, val cue: Pair<Long, Long>? = null)

private val tokens = Regex("""[\p{L}\p{N}]+""")
private val filler = setOf(
    "the", "and", "you", "your", "have", "this", "that", "what", "with", "from", "for", "was", "but", "are",
    "yeah", "baby", "ooh", "woah", "oh", "hey", "как", "это", "мне", "тебя", "меня", "тебе", "что", "мой",
    "моя", "где", "его", "она", "они", "так", "ты", "все", "уже", "когда", "только", "чтобы",
    "official", "video", "audio", "lyrics", "feat", "remix", "version", "live", "music", "клип", "видео",
)
private val vocalisation = Regex("""(.)\1{2,}|(?:la|na|ba|da|ла|на|па|да){2,}""")

private fun words(text: String) =
    tokens.findAll(text.lowercase().replace('ё', 'е')).map { it.value }
        .filter { it.length >= 3 && it !in filler && !vocalisation.matches(it) && it.any(Char::isLetter) }
        .toList()

// Bilingual cue vocabulary only supplies a weak association. A real lyric handoff
// always beats topical similarity, metadata, or proximity of the two tempos.
private val motifs = listOf(
    "dance dancing party beat rhythm rock disco groove танц ритм дискот вечерин рок",
    "night moon midnight star tonight dark ноч лун звезд темнот",
    "sunrise morning dawn sun light sunshine утр рассвет солнц свет",
    "heart love kiss darling lover сердц любл любов поцелуй целуй",
    "remember forget memory memories miss помн забы забуд скуча",
    "never forever always eternity никогд навсегд вечн всегд",
    "fire burn flame heat огон гори сгор пламен жар",
    "water sea ocean rain river storm море океан дожд рек волн шторм",
    "road home drive car city street дорог дом машин город улиц",
    "dream sleep fly sky cloud снов мечт спат лети небо облак",
    "alone lonely cry tears sadness pain одинок груст печал слез боль плач",
    "winter snow cold ice снег зим холод лед",
    "summer beach warm hot лето пляж тепл жар",
    "goodbye leave farewell gone проща пока уход ушел расста",
    "time clock hour minute second врем час минут секунд",
).map { it.split(' ') }

private fun themes(words: List<String>): Set<Int> =
    motifs.indices.filterTo(mutableSetOf()) { index ->
        words.any { token -> motifs[index].any { root -> if (root.first() in 'a'..'z') token == root else token.startsWith(root) } }
    }

private fun profile(entry: MusicQueueEntry, lines: List<LyricsEntry>, offset: Int): Profile {
    val song = entry.song
    val timed = LyricsUtils.hasPlaybackTiming(lines)
    val duration = song.duration?.times(1000L)
    val linesWithText = lines.filterNot { it.isBackground || it.text.isBlank() }
    fun extract(lines: List<LyricsEntry>, intro: Boolean) =
        lines.mapNotNull { line ->
            val position = if (timed) (line.time - offset).coerceAtLeast(0L) else null
            if (position != null && (if (intro) position > 45_000 else duration != null && duration - position !in 0..58_000L)) {
                return@mapNotNull null
            }
            val words = words(line.text.take(360))
            if (words.isEmpty()) null else Phrase(words, position)
        }.take(3)

    val start = extract(linesWithText.take(6), true)
    val end = extract(linesWithText.takeLast(6).asReversed(), false)
    val title = words(song.title.substringBefore(" (").substringBefore(" ["))
    return Profile(
        song, start, end, title.toSet(),
        themes(title + start.flatMap { it.words }), themes(title + end.flatMap { it.words }), LyricCues.tempo(song.id),
    )
}

private fun match(a: Profile, b: Profile): Match {
    if (a.song.id == b.song.id) return Match(-5.0)
    var strongest = Match(0.0)
    for ((i, left) in a.outro.withIndex()) {
        for ((j, right) in b.intro.withIndex()) {
            val boundary = (minOf(3, left.words.size, right.words.size) downTo 1)
                .firstOrNull { left.words.takeLast(it) == right.words.take(it) } ?: 0
            val shared = left.words.toSet().intersect(right.words.toSet())
            val value = when {
                boundary > 0 -> 17.0 + 4 * boundary
                shared.size >= 2 -> 13.0
                shared.any { it.length >= 5 } -> 8.0
                else -> continue
            } - (i + j) * 1.5
            if (value > strongest.score) {
                val exact = boundary > 0 || shared.size >= 2
                val cue = if (exact && left.positionMs != null && right.positionMs != null) left.positionMs to right.positionMs else null
                strongest = Match(value, cue)
            }
        }
    }
    var score = strongest.score
    if (a.title.any { it in b.title }) score += 2.5
    if (a.outThemes.any { it in b.inThemes }) score += 3.0
    if (a.bpm != null && b.bpm != null) {
        val ratio = a.bpm / b.bpm
        val diff = minOf(abs(ratio - 1), abs(2 * ratio - 1), abs(ratio / 2 - 1))
        score += when {
            diff < .025 -> 4.0
            diff < .06 -> 2.5
            diff > .15 -> -1.0
            else -> 0.0
        }
    }
    if (!a.song.genre.isNullOrBlank() && a.song.genre.equals(b.song.genre, ignoreCase = true)) score += 2.0
    if (a.song.artists.firstOrNull()?.name?.equals(b.song.artists.firstOrNull()?.name, ignoreCase = true) == true) score -= 1.5
    return strongest.copy(score = score)
}

private fun arrange(tracks: List<Profile>, wave: Boolean): OrderPlan {
    val order = mutableListOf(0)
    val cues = mutableMapOf<Pair<String, String>, Pair<Long, Long>>()
    val remaining = tracks.indices.drop(1).toMutableList()
    while (remaining.isNotEmpty()) {
        val current = tracks[order.last()]
        val next = tracks[remaining.first()]
        var winner = 0
        var best = match(current, next)
        // Preserve explicit/manual insertions, generated recommendation boundaries and album continuity.
        val album = current.song.album?.id
        if (!current.song.isPodcast && (wave || album == null || album != next.song.album?.id)) {
            for ((distance, index) in remaining.withIndex()) {
                val candidate = tracks[index]
                if (candidate.song.isPodcast ||
                    (!wave && candidate.song.queueSourceTitle == QUEUE_SOURCE_ADDED_MANUALLY) ||
                    candidate.song.queueSourceTitle.isRecommendationGeneratedQueueSource() !=
                    next.song.queueSourceTitle.isRecommendationGeneratedQueueSource()
                ) break
                val option = match(current, candidate)
                val cost = distance * .14
                if (option.score >= 1.9 && option.score - cost > best.score - winner * .14 + .4) {
                    best = option
                    winner = distance
                }
            }
        }
        val chosen = tracks[remaining[winner]]
        best.cue?.let { cues[current.song.id to chosen.song.id] = it }
        order += remaining.removeAt(winner)
    }
    return OrderPlan(order, cues)
}
