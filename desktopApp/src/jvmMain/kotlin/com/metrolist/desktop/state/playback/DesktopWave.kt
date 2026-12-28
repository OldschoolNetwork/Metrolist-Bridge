package com.metrolist.desktop.state.playback

import androidx.compose.runtime.*
import com.metrolist.desktop.storage.DownloadManager
import com.metrolist.shared.api.lyrics.LyricsTranslationClient
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.core.context.GlobalContext


private fun SongItem.artistKey() = artists.firstOrNull()?.name.orEmpty().lowercase()

private class WaveRadio {
    private val anchors = holidayAnchors()
    private var offset = 0
    private var tokens = emptyList<String>()
    fun anchors(count: Int) = anchors.drop(offset).take(count).also { offset += it.size }

    suspend fun next(seeds: List<SongItem>): List<SongItem> = coroutineScope {
        val repo = GlobalYouTubeRepository.instance
        val pages = (tokens.take(2).map { token -> suspend { repo.continueRadioQueue(token) } } +
            seeds.take(if (tokens.isEmpty()) 4 else 2).map { song ->
                suspend { repo.startRadioQueue(song.id, classic = false) }
            }).map { fetch -> async {
                try { withTimeoutOrNull(9500) { fetch() } }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            } }.awaitAll().filterNotNull()
        tokens = pages.mapNotNull { it.continuation }.distinct().shuffled()
        pages.flatMap { it.songs }.distinctBy { it.id }
    }
}

private fun SongItem.regionalSong() = regional(title) || regional(artistKey())
private fun List<SongItem>.balanced(): List<SongItem> {
    val (local, global) = partition { it.regionalSong() }
    return alternating(global, local)
}

private val separators = Regex("[^\\p{L}\\p{N}]+")
private fun terms(text: String) = text.lowercase().replace('ё','е').split(separators).filter { it.isNotBlank() }.toSet()
private fun matchScore(query: String, song: SongItem): Int {
    val parts = query.split(" - ", limit = 2)
    val artist = terms(parts.first())
    val title = terms(parts.last())
    val actual = terms(song.title)
    val names = terms(song.artists.joinToString(" ") { it.name })
    val all = actual + names
    val a = artist.count { it in all }
    val t = title.count { it in actual }
    if (title.isEmpty() || t * 3 < title.size * 2 || a == 0) return -1
    val penalty = listOf("karaoke","cover","remix","live","instrumental","nightcore","slowed","sped","tribute")
        .count { it in actual && it !in title }
    return t * 8 + a * 3 + artist.count { it in names } * 4 +
        (if (actual == title) 20 else 0) - penalty * 25 - (actual - title - artist).size
}


internal object DesktopWave {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: Job? = null
    var active by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun toggle() {
        if (active) PlayerState.togglePlay() else start()
    }

    private fun marker() = PlayerState.queue.songs.value.take(8).joinToString("|") { it.id }

    fun restore() {
        if (session?.isActive == true || Settings.shared.desktopWaveQueue.isBlank()) return
        if (Settings.shared.desktopWaveQueue == marker()) start(restoring = true)
        else Settings.shared.desktopWaveQueue = ""
    }

    fun start(restoring: Boolean = false) {
        session?.cancel()
        val settings = Settings.shared
        val mode = if (settings.bridgeWaveEnabled) settings.bridgeWaveMode else ""
        val query = if (mode.isEmpty()) "" else settings.bridgeWaveValue.trim()
        val count = settings.bridgeWaveCount.coerceIn(5, 50)
        val limit = settings.bridgeWaveMaxMinutes.takeIf { it > 0 }?.times(60L) ?: Long.MAX_VALUE
        val interval = listOf(2, 3, 6)[settings.bridgeWaveNovelty.coerceIn(0, 2)]
        val startGeneration = PlayerState.playbackReplacementGeneration
        val frequent = PlayerState.historyEntries.groupBy { it.songId }.values.mapNotNull { entries ->
            if (entries.count { (it.playTimeMs ?: 0L) >= 30000L } < 2) null else entries.first().let {
                SongItem(it.songId, it.title, it.thumbnailUrl, listOf(ArtistTiny(null, it.artists)), null, duration = it.duration)
            }
        }
        val known = (PlayerState.likedSongs + frequent).distinctBy { it.id }
        val radio = WaveRadio()
        val pending = ArrayDeque<SongItem>()
        failed = false
        active = false
        loading = !restoring
        session = scope.launch(start = CoroutineStart.LAZY) {
            try {
                suspend fun batch(avoid: Set<String>, first: Boolean): List<SongItem> = withContext(Dispatchers.IO) {
                    fun eligible(song: SongItem) = song.id !in avoid && !song.isUnavailable &&
                        song.podcastId == null && (song.duration ?: 0L) in 40L..limit &&
                        !PlayerState.isDisliked(song.id) && !BlockedContent.isBlocked(song)
                    val library = known.filter(::eligible).shuffled()
                    suspend fun search(text: String): List<SongItem> = try {
                        withTimeoutOrNull(9000) {
                            GlobalYouTubeRepository.instance.searchFiltered(text, SearchFilter.SONG).items
                                .filterIsInstance<SongItem>().filter(::eligible)
                        }.orEmpty()
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }

                    if (mode == "ai" && first && query.isNotEmpty()) {
                        val titles = withTimeout(150000) {
                            GlobalContext.get().get<LyricsTranslationClient>().suggestPlaylist(query, count, playlist = true)
                        }
                        val lanes = Semaphore(3)
                        return@withContext titles.map { name -> async {
                            lanes.withPermit {
                                search(name.replace(" - ", " ")).map { it to matchScore(name, it) }
                                    .filter { it.second > 0 }.maxByOrNull { it.second }?.first
                            }
                        } }.awaitAll().filterNotNull().distinctBy { it.id }
                    }
                    val seeds = when {
                        query.isEmpty() -> library
                        first -> search(query).balanced()
                        else -> pending.filter(::eligible)
                    }
                    val page = radio.next(seeds.distinctBy { it.artistKey() }.take(4))
                        .filter(::eligible).filter { item -> known.none { it.id == item.id } }.balanced()
                    val fresh = page.toMutableList()
                    val usual = seeds.toMutableList()
                    val mixed = mutableListOf<SongItem>()
                    while (mixed.size < 36 && (usual.isNotEmpty() || fresh.isNotEmpty())) {
                        val pool = if (fresh.isEmpty() || (usual.isNotEmpty() && mixed.size % interval == 0)) usual else fresh
                        val recent = mixed.takeLast(4).map { it.artistKey() }
                        val pick = pool.indexOfFirst { it.artistKey() !in recent }.coerceAtLeast(0)
                        val song = pool.removeAt(pick)
                        if (mixed.none { it.id == song.id }) mixed.add(song)
                    }
                    pending.clear()
                    pending.addAll(page.takeLast(5))
                    if (mixed.isEmpty() && query.isEmpty()) {
                        return@withContext DownloadManager.downloadedFiles.value.map { it.toSongItem() }
                            .filter { eligible(it) && DownloadManager.isDownloaded(it.id) }.shuffled().take(36)
                    }
                    mixed
                }

                val songs = if (restoring) PlayerState.queue.songs.value else batch(emptySet(), true)
                ensureActive()
                if (startGeneration != PlayerState.playbackReplacementGeneration) return@launch
                if (songs.isEmpty()) { failed = true; return@launch }
                if (!restoring) PlayerState.playTrack(songs.first(), songs, songsOnly = true, shuffleModeEnabled = false)
                if (restoring) pending.addAll(songs.takeLast(4))
                settings.desktopWaveQueue = songs.take(8).joinToString("|") { it.id }
                val generation = PlayerState.playbackReplacementGeneration
                loading = false
                active = true
                while (isActive && PlayerState.playbackReplacementGeneration == generation) {
                    delay(1200)
                    val queue = PlayerState.queue.songs.value
                    val index = PlayerState.queue.currentIndex.value
                    if (generation != PlayerState.playbackReplacementGeneration) break
                    if (queue.isNotEmpty()) settings.desktopWaveQueue = marker()
                    if (!needsWavePage(mode, index, queue.size) || !PlayerState.isPlaying) continue
                    val avoid = queue.takeLast(waveWindow(queue.size, index, 0)).mapTo(hashSetOf()) { it.id }
                    val next = batch(avoid, false)
                    if (next.isEmpty()) {
                        delay(12000)
                    } else {
                        PlayerState.addToQueue(next, advanceGeneration = false, expectedReplacementGeneration = generation)
                    }
                }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) failed = true else throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                if (session == coroutineContext[Job]) {
                    if (isActive) settings.desktopWaveQueue = ""
                    active = false
                    loading = false
                }
            }
        }
        session?.start()
    }
}
