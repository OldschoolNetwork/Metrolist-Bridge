@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.screens

import android.widget.Toast
import com.metrolist.shared.ui.tv.tvFocusHighlight
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import android.content.Context
import com.metrolist.android.playback.AudioCacheManager
import com.metrolist.android.ui.download.rememberDownloadPermissionGate
import com.metrolist.android.ui.menu.CollectService
import com.metrolist.shared.model.PlaylistItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.takeWhile
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.metrolist.android.R
import com.metrolist.android.LocalPlaylistAdder
import com.metrolist.shared.api.lyrics.LyricsTranslationClient
import com.metrolist.shared.api.lyrics.LocalGemma
import com.metrolist.shared.api.lyrics.PlaylistProviderException
import com.metrolist.shared.api.lyrics.playlistFailure
import com.metrolist.shared.ui.components.lyrics.messageResource
import com.metrolist.shared.model.SearchFilter
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import java.util.concurrent.atomic.AtomicInteger
import com.metrolist.shared.model.ArtistItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.android.ui.component.AdaptiveModalBottomSheet
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.BridgeModelPicker
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import music.bridge.WebSearch
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.GlobalContext
import kotlin.math.*
import kotlin.random.Random

private fun SongItem.artistKey() = artists.firstOrNull()?.name.orEmpty().lowercase()
private fun SongItem.waveKey() = artistKey() + "|" + title.substringBefore(" (").lowercase().trim()

private data class WaveSet(val mode: String, val value: String, val artistId: String, val ai: Boolean, val count: Int, val languages: WaveLanguages, val festive: Boolean) {
    val playlist get() = finiteWave(mode)
    val generated get() = playlist || ai
}
private fun waveEligible(song: SongItem, rows: Map<String,String>, ordinary: Boolean, offline: Boolean = false): Boolean {
    val max = Settings.shared.bridgeWaveMaxMinutes
    val seconds = if (max == 0) Long.MAX_VALUE else max.coerceIn(3,30) * 60L
    return song.id.isNotBlank() && !song.isUnavailable && !song.isLocal && song.podcastId == null &&
        ((song.duration ?: 0L) in 40L..seconds || offline && song.duration == null) && !SongLikeState.isDisliked(song.id) &&
        !BlockedContent.isBlocked(song) && !WaveFeedback.excluded(song, rows, ordinary)
}

private class PlaylistIssue(val reason: StringResource) : Exception()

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

private suspend fun themedSongs(
    set: WaveSet, radio: WaveRadio, recent: List<SongItem>, exclude: Set<String>, rows: Map<String,String>, progress: suspend (Int, Int) -> Unit,
): List<SongItem> = coroutineScope {
    val repo = GlobalYouTubeRepository.instance
    fun valid(song: SongItem) = song.id !in exclude && waveEligible(song, rows, false)
    val responses = AtomicInteger()
    suspend fun find(q: String, filtered: Boolean = true): List<SongItem> = try {
        withTimeoutOrNull(4800L) {
            val items = if (filtered) {
                val page = repo.searchFiltered(q, SearchFilter.SONG, allowOfflineFallback = false)
                if (!page.onlineSearchFailed || page.items.isNotEmpty()) responses.incrementAndGet()
                page.items
            } else repo.getSearchSummary(q).summaries.flatMap { it.items }.also {
                if (it.isNotEmpty()) responses.incrementAndGet()
            }
            items.filterIsInstance<SongItem>().filter(::valid)
        }.orEmpty()
    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    val byArtist = set.mode == "artist"
    val all = set.languages.mode == 0
    val starting = recent.isEmpty()
    val anchors = if (set.festive && !set.generated) radio.anchors(if (starting) 8 else 4) else emptyList()
    val results = if (starting && set.generated || anchors.isNotEmpty()) {
        val guidance = (if (all && !byArtist)
            "Unless the listener specifies language or region, alternate international hits with CIS music including Russian and Ukrainian songs. " else "") +
            (if (set.festive && all) "Include Wham! - Last Christmas and Mariah Carey - All I Want for Christmas Is You. " else "")
        val prompt = when (set.mode) {
            "artist" -> "Only songs performed by " + set.value
            "ai" -> set.value
            else -> if (set.festive) "Christmas and New Year music" else set.mode + " — " + set.value
        }
        val requested = if (anchors.isNotEmpty()) anchors else try {
            withTimeoutOrNull(150000) {
                GlobalContext.get().get<LyricsTranslationClient>().suggestPlaylist(prompt + "\n" + set.languages.instruction() + guidance, set.count, playlist = set.playlist)
            } ?: throw PlaylistIssue(Res.string.bridge_ai_busy)
        } catch (e: CancellationException) { throw e }
        catch (e: PlaylistIssue) { throw e }
        catch (_: PlaylistProviderException) { throw PlaylistIssue(Res.string.bridge_ai_config) }
        catch (e: Exception) {
            if (Settings.shared.bridgeAiSelection(set.playlist).first == LocalGemma.ID) throw PlaylistIssue(Res.string.bridge_ai_local)
            throw PlaylistIssue(playlistFailure(e).messageResource())
        }
        if (requested.isEmpty()) throw PlaylistIssue(Res.string.bridge_ai_format)
        progress(0, requested.size)
        // A failed track must not hold up the queue. Try every primary query before
        // spending the remaining time on alternate matches, preserving playlist order.
        val limit = Semaphore(if (Settings.shared.tvMemoryProfile) 3 else 6)
        val finished = AtomicInteger()
        val matched = arrayOfNulls<SongItem>(requested.size)
        withTimeoutOrNull(18000L) {
            for (primary in listOf(true, false)) {
                requested.indices.filter { matched[it] == null }.map { i ->
                    async {
                        limit.withPermit {
                            val query = requested[i]
                            val hits = find(if (primary) query.replace(" - ", " ") else query, primary)
                            matched[i] = hits.map { it to matchScore(query, it) }
                                .filter { it.second > 0 }.maxByOrNull { it.second }?.first
                            if (matched[i] != null || !primary) progress(finished.incrementAndGet(), requested.size)
                        }
                    }
                }.awaitAll()
            }
        }
        val found = matched.filterNotNull()
        if (starting && found.isEmpty() && responses.get() == 0) throw PlaylistIssue(Res.string.bridge_ai_network)
        found
    } else if (byArtist) {
        repo.getArtistSongs(set.artistId).filter(::valid).shuffled()
    } else {
        if (!starting) emptyList() else {
            val global = async { find(set.value + " music").shuffled().distinctBy { it.artistKey() } }
            val local = if (all) find(set.value + " песни на русском").shuffled().distinctBy { it.artistKey() } else emptyList()
            alternating(global.await(), local).distinctBy { it.id }.take(6)
        }
    }
    val expand = !set.playlist && (!byArtist || results.isEmpty()) && (!starting || (!set.generated && !set.festive))
    val extra = if (expand) {
        val pool = (recent.takeLast(40) + results).filter { waveEligible(it, rows, false) }
            .shuffled().distinctBy { it.artistKey() }
        val liked = SongLikeState.likedSongs.value.mapTo(hashSetOf()) { it.id }
        val ranked = pool.sortedByDescending { it.id in liked }
        val seeds = if (all) ranked.balanced() else ranked
        val hits = radio.next(seeds).filter(::valid).filter { !set.festive || festiveTitle(it.title) }.shuffled()
        if (all) hits.balanced() else hits
    } else emptyList()
    val ordered = (if (starting) results + extra else alternating(extra, results)).filter { song ->
        !byArtist || song.artists.any { it.id == set.artistId || it.name.equals(set.value, true) }
    }.distinctBy { it.id }.distinctBy { it.waveKey() }
    val keep = if (set.festive) {
        val seen = recent.mapTo(hashSetOf()) { holidayKey(it.title) }
        ordered.filter { seen.add(holidayKey(it.title)) }
    } else {
        val seen = recent.mapTo(hashSetOf()) { it.waveKey() }
        ordered.filter { seen.add(it.waveKey()) }
    }
    return@coroutineScope keep.take(if (starting && set.generated) set.count else 48)
}

private suspend fun waveSongs(db: MusicDatabase, all: Boolean, exclude: Set<String>, rows: Map<String,String>): List<SongItem> = coroutineScope {
    val day = 86_400_000L
    val now = System.currentTimeMillis()
    val history = db.dao().waveHistory(now - 120 * day).associateBy { it.songId }
    val likes = SongLikeState.likedSongs.value
    val liked = likes.mapTo(hashSetOf()) { it.id }
    val repeated = history.values.sortedByDescending { it.lastTime }.filter { it.completePlays >= 2 && it.completePlays > it.skips }
    val known = db.dao().getSongsByIds(repeated.take(500).map { it.songId }).map { it.toSongItem() }
    val affinity = (likes + known).distinctBy { it.id }.groupingBy { it.artistKey() }.eachCount()
    val settings = Settings.shared
    fun eligible(song: SongItem) = waveEligible(song, rows, true)
    val quieter = rows.filterKeys { it.startsWith("near:") }.values.toSet()
    val mutedSeeds = rows.keys.filter { it.startsWith("song:") }.map { it.removePrefix("song:") }.toSet()
    val mutedArtists = rows.keys.filter { it.startsWith("artist:") }.map { it.removePrefix("artist:") }.toSet()
    fun score(song: SongItem): Double {
        val h = history[song.id]
        val recency = when {
            h == null -> 1.0
            now - h.lastTime < day / 4 -> 0.08
            now - h.lastTime < day -> 0.28
            now - h.lastTime < day * 28 -> 1.3
            else -> 1.0
        }
        return ((if (song.id in liked) 5.0 else 0.0) + ln(1.0 + (h?.completePlays ?: 0)) * 3 -
            (h?.skips ?: 0) * 2.6).coerceAtLeast(0.0) * recency /
            sqrt((affinity[song.artistKey()] ?: 1).toDouble()) * if (WaveFeedback.artist(song) in quieter) 0.18 else 1.0
    }
    val pool = (likes + known).distinctBy { it.id }.filter(::eligible).filter { score(it) > 0 }
        .map { it to -ln(Random.nextDouble().coerceAtLeast(1e-9)) / score(it) }.sortedBy { it.second }.map { it.first }
    val available = pool.filterNot { it.id in exclude }
    val seeds = (available.distinctBy { it.artistKey() } + pool.distinctBy { it.artistKey() } + pool)
        .distinctBy { it.id }.take(4)
    val radio = seeds.map { seed ->
        async {
            val songs = withTimeoutOrNull(8000) {
                try {
                    GlobalYouTubeRepository.instance.startRadioQueue(seed.id, classic = false).songs
                } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            }.orEmpty()
            if (songs.count { eligible(it) && it.id !in history && it.id !in liked } >= 4) songs
            else try {
                songs + WebSearch.radio(seed.id).filterIsInstance<SongItem>()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { songs }
        }
    }.awaitAll()
    val familiarKeys = pool.mapTo(hashSetOf()) { it.waveKey() }
    // A radio containing rejected songs/artists is a weaker match even for other artists.
    val support = radio.flatten().groupingBy { it.waveKey() }.eachCount()
    val fresh = radio.flatMap { page ->
        val weak = page.any { it.id in mutedSeeds || WaveFeedback.artist(it) in mutedArtists }
        page.filter { track -> (!weak || Random.nextDouble() < 0.25) &&
            (WaveFeedback.artist(track) !in quieter || Random.nextDouble() < 0.18) }
    }.filter { eligible(it) && it.id !in history && it.id !in liked &&
        it.id !in exclude && it.waveKey() !in familiarKeys }.distinctBy { it.waveKey() }.map {
            it to ((support[it.waveKey()] ?: 1).coerceAtMost(3) + Random.nextDouble()*2 +
                if (it.artistKey() in affinity) .25 else .0)
        }.sortedByDescending { it.second }.map { it.first }.toMutableList()
    val familiar = pool.filterNot { it.id in exclude }.toMutableList()
    val result = mutableListOf<SongItem>()
    val seen = hashSetOf<String>()
    val interval = listOf(2, 3, 6)[settings.bridgeWaveNovelty.coerceIn(0, 2)]
    while (result.size < 48 && (fresh.isNotEmpty() || familiar.isNotEmpty())) {
        val list = if (fresh.isEmpty() || (result.size % interval == 0 && familiar.isNotEmpty())) familiar else fresh
        val recent = result.takeLast(4).map { it.artistKey() }
        val regionalPick = if (all && list === fresh && result.takeLast(3).none { it.regionalSong() })
            list.indexOfFirst { it.artistKey() !in recent && it.regionalSong() } else -1
        val pick = list.removeAt(if (regionalPick >= 0) regionalPick else list.indexOfFirst { it.artistKey() !in recent }.coerceAtLeast(0))
        if (seen.add(pick.waveKey()) && eligible(pick) &&
            (affinity.size < 5 || result.count { it.artistKey() == pick.artistKey() } < 4)) result.add(pick)
    }
    result
}

internal object WaveNetwork {
    val offline = MutableStateFlow(false)
    private var connected = true
    private var verified = true
    private var reachable = false
    private var failed = false
    private var checking = false

    @Synchronized fun network(online: Boolean, validated: Boolean) {
        connected = online
        verified = validated
        if (!online) reachable = false
        refresh()
    }

    @JvmStatic @Synchronized fun checking() {
        checking = true
        reachable = false
        failed = false
        refresh()
    }

    @JvmStatic @Synchronized fun bridge(available: Boolean, unreachable: Boolean) {
        checking = false
        reachable = available
        failed = unreachable
        refresh()
    }

    private fun refresh() {
        offline.value = !connected || failed || (!checking && !verified && !reachable)
    }
}

private fun WaveSet.stationKey() = "station." +
    java.util.UUID.nameUUIDFromBytes((mode+"|"+value+"|"+artistId).toByteArray())

private fun Context.wavePrefs() = getSharedPreferences("offline_wave", Context.MODE_PRIVATE)

private suspend fun offlineSongs(
    ctx: Context, db: MusicDatabase, set: WaveSet?, exclude: Set<String> = emptySet(),
    savedOnly: Boolean = false,
): List<SongItem> {
    val cache = GlobalContext.get().get<AudioCacheManager>()
    val rows = WaveFeedback.rows(ctx)
    val saved = ctx.wavePrefs().getStringSet("songs", emptySet()).orEmpty()
    val station = if (set == null || set.mode.isEmpty()) emptySet() else
        ctx.wavePrefs().getStringSet(set.stationKey(),emptySet()).orEmpty()
    val pinned = if (set != null && set.value.isNotEmpty() && ctx.wavePrefs().getString("theme","") == set.value) saved else emptySet()
    val matches = station + pinned
    val ids = cache.cachedSongIds(when {
        savedOnly -> saved
        set?.playlist == true -> matches
        else -> null
    }) - exclude
    if (ids.isEmpty()) return emptyList()
    val stored = ids.chunked(600).flatMap { db.dao().getSongsByIds(it) }.associateBy { it.song.id }
    val related = matches.mapNotNull { stored[it]?.toSongItem()?.artistKey() }.toSet()
    val likes = SongLikeState.likedSongs.value
    val liked = likes.mapTo(hashSetOf()) { it.id }
    val artists = likes.mapTo(hashSetOf()) { it.artistKey() }
    val history = db.dao().waveHistory(System.currentTimeMillis() - 120L*86400000).associateBy { it.songId }
    val quieter = rows.filterKeys { it.startsWith("near:") }.values.toSet()
    val candidates = db.dao().cachedAudio().first().filter { it.songId in ids }.map {
        stored[it.songId]?.toSongItem() ?: it.toSongItem(null)
    }.filter { song ->
        waveEligible(song, rows, set?.mode.isNullOrEmpty(), offline = true) &&
            (set?.mode != "artist" || song.artists.any { it.id == set.artistId || it.name.equals(set.value,true) }) &&
            (set?.festive != true || festiveTitle(song.title) || song.id in matches)
    }.distinctBy { it.waveKey() }.map { song ->
        val played = history[song.id]
        val familiar = song.id in liked || (played?.completePlays ?: 0) >= 2
        val bonus = when {
            familiar -> 2.8 - Settings.shared.bridgeWaveNovelty
            song.artistKey() in artists -> 1.3
            else -> .6
        }
        val theme = when {
            song.id in matches -> 5.0
            song.artistKey() in related -> 2.0
            else -> 0.0
        }
        song to (Random.nextDouble()*3 + bonus + theme - (played?.skips ?: 0).coerceAtMost(4) -
            (if (WaveFeedback.artist(song) in quieter) 3 else 0) -
            (if (played != null && System.currentTimeMillis()-played.lastTime < 21600000L) 2 else 0))
    }.sortedByDescending { it.second }.map { it.first }
    val pool = (set?.languages?.filterSongs(ctx, candidates, offline = true) ?: candidates).toMutableList()
    val result = mutableListOf<SongItem>()
    while (pool.isNotEmpty() && (savedOnly || result.size < 48)) {
        val recentArtists = result.takeLast(3).map { it.artistKey() }
        result.add(pool.removeAt(pool.indexOfFirst { it.artistKey() !in recentArtists }.coerceAtLeast(0)))
    }
    return result
}

private suspend fun collectWave(
    ctx: Context, db: MusicDatabase, set: WaveSet, target: Int, initial: List<SongItem>, progress: (Int) -> Unit,
): List<SongItem> {
    val radio = WaveRadio()
    val songs = mutableListOf<SongItem>()
    val seen = hashSetOf<String>()
    val ids = hashSetOf<String>()
    val rows = WaveFeedback.rows(ctx)
    var stalls = 0
    for (attempt in 0..(target / 10 + 5)) {
        currentCoroutineContext().ensureActive()
        if (WaveNetwork.offline.value) break
        val raw = when {
            attempt == 0 && initial.isNotEmpty() -> initial
            set.mode.isEmpty() -> waveSongs(db,set.languages.mode == 0,ids,rows)
            set.generated && attempt > 0 && songs.isEmpty() -> break
            else -> themedSongs(set,radio,songs,ids,rows) { _,_ -> }
        }
        val before = songs.size
        val candidates = raw.filter { ids.add(it.id) && waveEligible(it,rows,set.mode.isEmpty()) }
        for (song in set.languages.filterSongs(ctx, candidates)) {
            if (seen.add(song.waveKey())) songs.add(song)
            if (songs.size == target) break
        }
        progress(songs.size)
        stalls = if (before == songs.size) stalls + 1 else 0
        if (songs.size >= target || set.playlist || stalls >= 3) break
    }
    val finalRows = WaveFeedback.rows(ctx)
    val result = songs.filter { waveEligible(it,finalRows,set.mode.isEmpty()) }
    if (result.isNotEmpty()) ctx.wavePrefs().edit().putStringSet("songs",result.mapTo(hashSetOf()) { it.id })
        .putString("theme",set.value).apply()
    return result
}

@Composable
internal fun PersonalMixCard(modifier: Modifier = Modifier) {
    val player = LocalPlayerConnection.current ?: return
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current.applicationContext
    val title = stringResource(Res.string.bridge_personal)
    val empty = stringResource(Res.string.bridge_wave_empty)
    val name by player.queueTitle.collectAsState()
    val playing by player.isPlaying.collectAsState()
    var busy by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
            .tvFocusHighlight(RoundedCornerShape(32.dp)),
        color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(32.dp),
        onClick = {
            if (title == name) player.togglePlayPause()
            else if (!busy) scope.launch {
                busy = true
                try {
                    val songs = withContext(Dispatchers.IO) {
                        val db = GlobalContext.get().get<MusicDatabase>()
                        if (WaveNetwork.offline.value) return@withContext offlineSongs(ctx,db,null)
                        val mix = withTimeoutOrNull(9500) {
                            GlobalYouTubeRepository.instance.getPlaylist("RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY")
                                .values.flatten().filterIsInstance<SongItem>()
                        }.orEmpty()
                        val recent = db.dao().waveHistory(System.currentTimeMillis() - 30L*86400000)
                            .filter { it.completePlays > 0 }.sortedByDescending { it.lastTime }.take(50)
                        val pool = (SongLikeState.likedSongs.value.shuffled().take(50) +
                            db.dao().getSongsByIds(recent.map { it.songId }).map { it.toSongItem() }).shuffled()
                        val radio = if (mix.isEmpty()) WaveRadio().next(pool.distinctBy { it.artistKey() }) else mix
                        alternating(radio,pool).distinctBy { it.id }.filter {
                            !it.isUnavailable && !SongLikeState.isDisliked(it.id) && !BlockedContent.isBlocked(it)
                        }.take(100)
                    }
                    if (songs.isNotEmpty()) {
                        continuation?.cancel()
                        player.playQueue(songs,queueTitle=title,finite=false,shuffleModeEnabled=false)
                    } else Toast.makeText(ctx,empty,Toast.LENGTH_LONG).show()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { Toast.makeText(ctx,empty,Toast.LENGTH_LONG).show() }
                finally { busy = false }
            }
        }
    ) {
        Row(Modifier.padding(24.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(32.dp))
            else Icon(if (name == title && playing) MetrolistIcons.Default.Pause else MetrolistIcons.Rounded.PlayArrow,
                title, Modifier.size(40.dp))
            Column {
                Text(title, style=MaterialTheme.typography.headlineSmall)
                Text(stringResource(Res.string.bridge_personal_summary),style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private var continuation: Job? = null

@Composable
internal fun WaveCard(settingsOnly: Boolean = false, modifier: Modifier = Modifier) {
    val tv = com.metrolist.shared.ui.LocalIsTv.current
    val player = LocalPlayerConnection.current ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val base = stringResource(Res.string.bridge_wave)
    val offline by WaveNetwork.offline.collectAsState()
    val activeTitle by player.queueTitle.collectAsState()
    val playing by player.isPlaying.collectAsState()
    val addToPlaylist = LocalPlaylistAdder.current
    val settings = Settings.shared
    val db = remember { GlobalContext.get().get<MusicDatabase>() }
    val modes = linkedMapOf(
        "" to context.getString(R.string.wave_plain),
        "mood" to stringResource(Res.string.bridge_mood), "activity" to stringResource(Res.string.bridge_activity),
        "artist" to stringResource(Res.string.artist), "event" to stringResource(Res.string.bridge_event),
        "ai" to stringResource(Res.string.bridge_ai),
    )
    val seasons = when (java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1) {
        12,1 -> listOf(stringResource(Res.string.bridge_winter))
        10,11 -> listOf(stringResource(Res.string.bridge_halloween))
        in 6..8 -> listOf(stringResource(Res.string.bridge_summer))
        else -> emptyList()
    }
    val variants = mapOf(
        "mood" to seasons + stringResource(Res.string.bridge_vibes).split(','),
        "activity" to stringResource(Res.string.bridge_activities).split(','),
        "event" to stringResource(Res.string.bridge_events).split(','),
    )
    val winter = stringResource(Res.string.bridge_winter)
    val holiday = stringResource(Res.string.bridge_holiday)
    if (settings.bridgeWaveMode == "holiday" || seasons.firstOrNull() == stringResource(Res.string.bridge_winter))
        modes["holiday"] = holiday
    val initial = settings.bridgeWaveMode.removeSuffix("+")
    val captions = mapOf("mood" to stringResource(Res.string.bridge_by_mood),
        "activity" to stringResource(Res.string.bridge_by_activity), "event" to stringResource(Res.string.bridge_by_event),
        "artist" to stringResource(Res.string.bridge_by_artist), "ai" to stringResource(Res.string.bridge_by_ai),
        "holiday" to stringResource(Res.string.bridge_by_event))
    val symbols = mutableMapOf<String,String>()
    modes.forEach { (id, label) -> symbols[label] = if (id == "holiday") "tree" else id }
    val seasonalSymbols = when (java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)+1) {
        12,1 -> listOf("tree")
        10,11 -> listOf("pumpkin")
        in 6..8 -> listOf("summer")
        else -> emptyList()
    }
    symbols.putAll(variants.getValue("mood").zip(seasonalSymbols + listOf("joy","relax","sad","love","bolt")))
    symbols.putAll(variants.getValue("activity").zip(listOf("workout","drive","focus","walk","sleep")))
    symbols.putAll(variants.getValue("event").zip(listOf("party","birthday","date","trip")))
    var languages by remember { mutableStateOf(WaveLanguages.load(context)) }
    var mode by rememberSaveable { mutableStateOf(initial) }
    var value by rememberSaveable { mutableStateOf(if (initial == "holiday") holiday else settings.bridgeWaveValue) }
    var artistId by rememberSaveable { mutableStateOf(settings.bridgeWaveArtist) }
    var ai by rememberSaveable { mutableStateOf(settings.bridgeWaveMode.endsWith("+")) }
    var count by rememberSaveable { mutableIntStateOf(settings.bridgeWaveCount) }
    fun choose(key: String) {
        mode = key
        value = if (key == "holiday") holiday else variants[key]?.firstOrNull().orEmpty()
        artistId = ""
        ai = false
    }
    fun label(key: String, name: String): String = "♫ " + if (key.isEmpty()) base else
        (captions[key] ?: base) + "\n" + name.trim().replace('\n', ' ').take(72)
    val active = activeTitle?.startsWith("♫ ") == true
    val aiError = stringResource(Res.string.bridge_ai_start_error)
    val matchesError = stringResource(Res.string.bridge_ai_matches)
    val waiting = stringResource(Res.string.bridge_ai_wait)
    val finding = stringResource(Res.string.bridge_ai_finding)
    var problem by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    val shortMessage = stringResource(Res.string.bridge_not_enough, 99999)
    val ctx = context.applicationContext
    val empty = stringResource(if (offline) Res.string.bridge_offline_empty else Res.string.bridge_wave_empty)
    val colors = MaterialTheme.colorScheme
    var busy by remember { mutableStateOf(false) }
    var configure by remember { mutableStateOf(settingsOnly) }
    var creation by remember { mutableStateOf<Job?>(null) }
    val checking = stringResource(Res.string.bridge_checking_lang)
    if (settingsOnly) {
        LaunchedEffect(configure, problem, busy) {
            if (!configure && problem == null && !busy) com.metrolist.shared.ui.player.WaveMenuRequest.open.value = false
        }
        if (busy) AlertDialog(
            onDismissRequest = { creation?.cancel() },
            text = {
                Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(status.ifBlank { base }, style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { creation?.cancel() }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
    fun start() {
        if (busy) return
        busy = true
        val set = WaveSet(mode, value.trim(), artistId, ai, count, languages,
            mode == "holiday" || (mode == "mood" && value == winter))
        creation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                problem = null
                status = if (set.ai || set.mode == "ai") waiting else ""
                val title = label(set.mode, set.value)
                val ordinary = set.mode.isEmpty()
                busy = true
                try {
                    val radio = WaveRadio()
                    suspend fun batch(recent: List<SongItem>) = withContext(Dispatchers.IO) {
                        val exclude = recent.mapTo(hashSetOf()) { it.id }
                        val rows = WaveFeedback.rows(ctx)
                        if (WaveNetwork.offline.value) {
                            return@withContext offlineSongs(ctx,db,set,exclude).ifEmpty {
                                if (recent.size > 1) offlineSongs(ctx,db,set,setOf(recent.last().id)) else emptyList()
                            }
                        }
                        val raw = if (ordinary) waveSongs(db, set.languages.mode == 0, exclude, rows) else themedSongs(set, radio, recent, exclude, rows) { done, total ->
                            if (recent.isEmpty()) withContext(Dispatchers.Main) { status = "$finding · $done/$total" }
                        }
                        if (exclude.isEmpty() && set.languages.mode != 0) withContext(Dispatchers.Main) { status = checking }
                        val filtered = set.languages.filterSongs(ctx, raw)
                        if (exclude.isEmpty() && raw.isNotEmpty() && filtered.isEmpty())
                            throw PlaylistIssue(Res.string.bridge_language_empty)
                        if (!ordinary && filtered.isNotEmpty()) {
                            val prefs = ctx.wavePrefs()
                            val keys = prefs.all.keys.filter { it.startsWith("station.") }
                            val key = set.stationKey()
                            val ids = (recent.takeLast(150) + filtered).mapTo(hashSetOf()) { it.id }
                            val update = prefs.edit()
                            if (keys.size >= 24 && key !in keys) update.remove(keys.first())
                            update.putStringSet(key,ids).apply()
                        }
                        filtered
                    }
                    val songs = batch(emptyList()).filterNot { WaveFeedback.excluded(it, WaveFeedback.rows(ctx), ordinary) || SongLikeState.isDisliked(it.id) }
                    if (songs.isEmpty()) {
                        if (!ordinary && !WaveNetwork.offline.value) problem = matchesError else Toast.makeText(context, empty, Toast.LENGTH_LONG).show()
                    } else {
                        if (!WaveNetwork.offline.value && (set.ai || set.mode == "ai") && songs.size < set.count)
                            Toast.makeText(ctx, shortMessage.replace("99999", songs.size.toString()), Toast.LENGTH_LONG).show()
                        settings.bridgeWaveValue = set.value
                        settings.bridgeWaveMode = set.mode + if (set.ai) "+" else ""
                        settings.bridgeWaveArtist = set.artistId
                        if (set.mode != "holiday") settings.bridgeWaveCount = set.count
                        continuation?.cancel()
                        // Disable the player's generic autoplay. Only the Wave collector below
                        // may extend this queue, since it applies the session filters.
                        player.playQueue(songs, queueTitle = title, finite = true, shuffleModeEnabled = false)
                        continuation = GlobalContext.get().get<CoroutineScope>().launch(Dispatchers.Main.immediate) {
                            var started = false
                            val moderation = launch {
                                combine(SongLikeState.dislikedSongIds, WaveFeedback.revision) { banned, _ -> banned }.collect { banned ->
                                    if (player.queueTitle.value == title) {
                                        val queue = player.queueSongs.value
                                        val index = player.currentMediaItemIndex.value
                                        val rows = WaveFeedback.rows(ctx)
                                        val remove = queue.indices.filterTo(hashSetOf()) { it > index &&
                                            (queue[it].id in banned || WaveFeedback.excluded(queue[it], rows, ordinary)) }
                                        if (remove.isNotEmpty()) player.removeQueueItems(remove)
                                    }
                                }
                            }
                            combine(player.queueTitle, player.currentMediaItemIndex, player.queueSongs, WaveNetwork.offline) { name, index, queue, _ ->
                                Triple(name, index, queue)
                            }.takeWhile { (name, _, _) ->
                                if (name == title) started = true
                                !started || name == title
                            }.collectLatest { (name, index, queue) ->
                                if (name == title && index >= 0 && WaveNetwork.offline.value) {
                                    val available = GlobalContext.get().get<AudioCacheManager>().cachedSongIds(
                                        queue.drop(index+1).mapTo(hashSetOf()) { it.id })
                                    val unavailable = queue.indices.filterTo(hashSetOf()) { it > index && queue[it].id !in available }
                                    if (unavailable.isNotEmpty() && player.queueSongs.value == queue && player.queueTitle.value == title) {
                                        player.removeQueueItems(unavailable)
                                        return@collectLatest
                                    }
                                }
                                if (name == title && needsWavePage(set.mode, index, queue.size)) {
                                    // Retry empty pages and transient errors even while the track is still playing.
                                    for (attempt in 0..3) {
                                        if (attempt != 0) delay(2000L * attempt * attempt)
                                        if (player.queueTitle.value != title || player.queueSongs.value != queue) break
                                        val more = try {
                                            batch(queue.takeLast(waveWindow(queue.size, index, attempt)))
                                        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                                        if (player.queueTitle.value != title || player.queueSongs.value != queue) break
                                        val feedback = WaveFeedback.rows(ctx)
                                        val next = more.filter { waveEligible(it, feedback, ordinary, WaveNetwork.offline.value) }
                                            .filterNot { item -> queue.drop(index).any { it.id == item.id } }
                                        if (next.isNotEmpty()) {
                                            player.addToQueue(next)
                                            break
                                        }
                                    }
                                }
                            }
                            moderation.cancel()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is PlaylistIssue) problem = getString(e.reason).substringAfter(": ")
                    else if (set.generated) problem = aiError
                    else Toast.makeText(context, empty, Toast.LENGTH_LONG).show()
                } finally { busy = false; status = "" }
            }
    }
    if (!settingsOnly) {
        val phase = if (!tv && active && playing) {
        rememberInfiniteTransition(label = "wave").animateFloat(0f, 6.283185f, infiniteRepeatable(tween(3600, easing = LinearEasing)), label = "phase")
    } else null
    Surface(
        onClick = {
            if (active) player.togglePlayPause() else {
                languages = WaveLanguages.load(context)
                mode = initial
                value = if (initial == "holiday") holiday else settings.bridgeWaveValue
                artistId = settings.bridgeWaveArtist
                ai = settings.bridgeWaveMode.endsWith("+")
                count = settings.bridgeWaveCount
                start()
            }
        },
        modifier = modifier.padding(horizontal = 16.dp, vertical = 10.dp).fillMaxWidth()
                .then(if (tv) Modifier.tvFocusHighlight(RoundedCornerShape(24.dp)) else Modifier),
        shape = RoundedCornerShape(if (tv) 24.dp else 32.dp),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Box(Modifier.background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.tertiaryContainer)))) {
            if (!tv) Canvas(Modifier.matchParentSize()) {
                for (i in 0..46) {
                    val x = i / 46f
                    val h = (0.1f + 0.8f * abs(sin(x * 9f + (phase?.value ?: 0f)) * cos(x * 4f))) * size.height * 0.35f
                    val center = size.height * (0.56f + 0.1f * sin(11f * x))
                    drawLine(colors.onTertiaryContainer.copy(alpha = 0.04f + 0.13f * x),
                        Offset(x * size.width, center - h), Offset(x * size.width, center + h), 3.dp.toPx(), StrokeCap.Round)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (tv) 16.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(color = colors.primary, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.size(56.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        if (busy) CircularProgressIndicator(Modifier.size(26.dp), color = colors.onPrimary)
                        else if (tv) Icon(if (active && playing) MetrolistIcons.Default.Pause else MetrolistIcons.Rounded.PlayArrow,
                            stringResource(if (active && playing) Res.string.pause else Res.string.play), Modifier.size(34.dp))
                        else AnimatedContent(active && playing, label = "wave play") { on ->
                            Icon(if (on) MetrolistIcons.Default.Pause else MetrolistIcons.Rounded.PlayArrow,
                                stringResource(if (on) Res.string.pause else Res.string.play), Modifier.size(34.dp))
                        }
                    }
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(base, style = MaterialTheme.typography.headlineSmall)
                    if (busy && status.isNotEmpty()) {
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    } else if (initial.isBlank()) {
                        Text(stringResource(Res.string.bridge_wave_summary), style = MaterialTheme.typography.bodySmall)
                    } else {
                        Spacer(Modifier.height(4.dp))
                        Surface(shape = RoundedCornerShape(18.dp), color = colors.surface.copy(alpha = .64f),
                            contentColor = colors.onSurface) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                WaveSymbol(if (initial == "holiday") "tree" else symbols[settings.bridgeWaveValue] ?: initial, colors.onSurface)
                                Text(if (initial == "holiday") holiday else settings.bridgeWaveValue, style = MaterialTheme.typography.labelMedium,
                                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                FilledTonalIconButton(onClick = { com.metrolist.shared.ui.player.WaveMenuRequest.open.value = true },
                    modifier = if (tv) Modifier.size(50.dp).tvFocusHighlight(RoundedCornerShape(50), color = colors.onPrimaryContainer) else Modifier) {
                    Icon(MetrolistIcons.Outlined.Settings, stringResource(Res.string.settings))
                }
            }
        }
    }
    }
    problem?.let { error ->
        AlertDialog(onDismissRequest = { problem = null },
            title = { Text(if (mode == "ai") stringResource(Res.string.bridge_ai) else base) },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = { problem = null; configure = true }) {
                Text(stringResource(Res.string.settings))
            } },
            dismissButton = {
                if (mode != "holiday" && (mode == "ai" || ai) && ("holiday" in modes || Regex("(?i)новогод|новы. год|christmas|new year|xmas").containsMatchIn(value))) {
                    TextButton(onClick = { problem = null; choose("holiday"); start() }) {
                        Text(stringResource(Res.string.bridge_holiday_button))
                    }
                } else TextButton(onClick = { problem = null }) { Text(stringResource(Res.string.cancel)) }
            })
    }
    if (configure) {
        @Composable fun options() {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).imePadding()
                .then(if (tv) Modifier else Modifier.animateContentSize()),
                verticalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 10.dp)) {
                if (!tv) Text(base, style = MaterialTheme.typography.headlineSmall)
                @Composable fun chips(items: List<String>, current: String, update: (String) -> Unit) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEachIndexed { index, label ->
                        val symbol = symbols[label] ?: when {
                            label.toIntOrNull() != null -> "limit"
                            mode == "artist" -> "artist"
                            else -> ""
                        }
                        WaveChoice(label,current == label,symbol,index) { update(label) }
                    }
                }
            }
            chips(modes.values.toMutableList().apply { if (remove(holiday)) add(1, holiday) }, modes[mode].orEmpty()) { name -> choose(modes.entries.first { it.value == name }.key) }
            if (mode != "ai") Text(stringResource(Res.string.bridge_radio_info), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            variants[mode]?.let { choices -> chips(choices, value) { value = it } }
            if (mode == "artist") {
                var query by remember { mutableStateOf("") }
                var artists by remember { mutableStateOf<List<Pair<String,String>>>(emptyList()) }
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(Res.string.bridge_find_artist)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, shape = MaterialTheme.shapes.large)
                LaunchedEffect(query) {
                    artists = emptyList()
                    if (query.isNotBlank()) delay(400)
                    artists = withContext(Dispatchers.IO) {
                        if (query.isBlank()) (db.dao().artistsByNameAsc(true).first().filter { it.artist.bookmarkedAt != null }
                            .map { it.id to it.title } + SongLikeState.likedSongs.value.flatMap { song -> song.artists.mapNotNull { x ->
                                x.id?.let { it to x.name }
                            } }).distinctBy { it.first }.take(60)
                        else try {
                            GlobalYouTubeRepository.instance.search(query).filterIsInstance<ArtistItem>().map { it.id to it.title }.take(12)
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    }
                }
                chips(artists.map { it.second }, value) { name -> value = name; artistId = artists.first { it.second == name }.first }
                if (value.isNotBlank()) Text(value, color = colors.primary, style = MaterialTheme.typography.titleMedium)
            }
            if (mode == "ai") OutlinedTextField(value, { value = it.take(400) },
                label = { Text(stringResource(Res.string.bridge_prompt)) }, modifier = Modifier.fillMaxWidth(),
                minLines = 2, maxLines = 4, shape = MaterialTheme.shapes.large)
            if (mode.isEmpty()) {
                val options = listOf(Res.string.bridge_familiar, Res.string.bridge_balance, Res.string.bridge_discover).map { stringResource(it) }
                chips(options, options[settings.bridgeWaveNovelty.coerceIn(0,2)]) { settings.bridgeWaveNovelty = options.indexOf(it) }
            } else if (mode != "ai" && mode != "holiday") Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.bridge_use_ai), Modifier.weight(1f))
                Switch(ai, { ai = it })
            }
            if (mode == "ai" || ai) {
                Text(stringResource(Res.string.bridge_ai_info), style = MaterialTheme.typography.bodySmall)
                BridgeModelPicker(playlist = mode == "ai")
                Text(stringResource(if (mode == "ai") Res.string.bridge_amount else Res.string.bridge_seed_count) + " · " + count)
                Slider(count.toFloat(), { count = it.roundToInt() }, valueRange = 1f..50f, steps = 48)
            }
            if (active && (initial == "ai" || initial == "holiday" || settings.bridgeWaveMode.endsWith("+"))) {
                    TextButton(onClick = { addToPlaylist(player.queueSongs.value); configure = false }) { Text(stringResource(Res.string.add_to_playlist)) }
            }
            LanguagePicker(languages) { choice ->
                languages = choice
                if (choice.mode == 0 || choice.codes.isNotEmpty()) choice.save(ctx)
            }
            Text(stringResource(Res.string.bridge_limit))
            val limits = listOf(5, 8, 10, 15, 30, 0)
            val labels = limits.map { if (it == 0) stringResource(Res.string.unlimited) else it.toString() }
            chips(labels, labels[limits.indexOf(settings.bridgeWaveMaxMinutes).coerceAtLeast(0)]) {
                settings.bridgeWaveMaxMinutes = limits[labels.indexOf(it)]
            }
            if (!tv) {
            val gate = rememberDownloadPermissionGate()
            val preparing = stringResource(Res.string.bridge_wave_collect)
            val cancel = stringResource(Res.string.cancel)
            val failed = stringResource(Res.string.home_load_item_failed,base)
            val savedTitle = stringResource(Res.string.bridge_wave_saved)
            val target = settings.bridgeWaveDownloadCount.coerceIn(50,500)
            if (mode != "ai") {
                HorizontalDivider()
                Text(stringResource(Res.string.bridge_wave_save) + "  ·  " + target, style = MaterialTheme.typography.titleMedium)
                Slider(target.toFloat(), { settings.bridgeWaveDownloadCount = (it/25).roundToInt()*25 },
                    valueRange = 50f..500f, steps = 17, enabled = !offline)
                Text(stringResource(Res.string.bridge_wave_offline_help),style=MaterialTheme.typography.bodySmall)
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = !offline && !busy &&
                    (languages.mode == 0 || languages.codes.isNotEmpty()) && (mode.isEmpty() || value.isNotBlank()) &&
                    (mode != "artist" || artistId.isNotEmpty()),onClick = {
                    val selection = WaveSet(mode,value.trim(),artistId,ai,count,languages,
                        mode == "holiday" || mode == "mood" && value == winter)
                    val initialSongs = if (activeTitle == label(mode,value) && !offline)
                        player.queueSongs.value.drop(player.currentMediaItemIndex.value.coerceAtLeast(0)) else emptyList()
                    gate {
                        CollectService.start(ctx, PlaylistItem("auto:wave",base,null),false,preparing,cancel,failed,"",
                            { emptyList() }, target) { progress -> collectWave(ctx,db,selection,target,initialSongs,progress) }
                        configure = false
                    }
                }) {
                    Icon(MetrolistIcons.Outlined.Download,null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(Res.string.bridge_wave_save))
                }
            }
            if (!ctx.wavePrefs().getStringSet("songs",emptySet()).isNullOrEmpty()) {
                val unavailable = stringResource(Res.string.bridge_offline_empty)
                TextButton(onClick = {
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) { offlineSongs(ctx,db,null,savedOnly=true) }
                        if (saved.isEmpty()) Toast.makeText(ctx,unavailable,Toast.LENGTH_LONG).show() else {
                            continuation?.cancel()
                            player.playQueue(saved,queueTitle=savedTitle,finite=true,shuffleModeEnabled=false)
                            configure = false
                        }
                    }
                }) { Text(savedTitle) }
            }
            }
            if (!tv) Button(onClick = { configure = false; start() }, modifier = Modifier.fillMaxWidth(),
                enabled = !busy && (languages.mode == 0 || languages.codes.isNotEmpty()) && (mode.isEmpty() || value.isNotBlank()) && (mode != "artist" || artistId.isNotEmpty())) {
                Text(stringResource(Res.string.bridge_apply))
            }
            }
        }
        if (tv) {
            androidx.compose.ui.window.Popup(
                alignment = Alignment.Center,
                onDismissRequest = { configure = false },
                properties = androidx.compose.ui.window.PopupProperties(focusable = true),
            ) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
                Surface(Modifier.fillMaxSize(), color = colors.surface) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 42.dp, vertical = 24.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(.34f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(base, style = MaterialTheme.typography.headlineLarge)
                            Text(value.ifBlank { modes[mode].orEmpty() }, style = MaterialTheme.typography.titleLarge,
                                color = colors.primary, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Button(onClick = { configure = false; start() },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).focusRequester(focus).tvFocusHighlight(RoundedCornerShape(50), color = colors.onSurface),
                                enabled = !busy && (languages.mode == 0 || languages.codes.isNotEmpty()) &&
                                    (mode.isEmpty() || value.isNotBlank()) && (mode != "artist" || artistId.isNotEmpty())) {
                                Text(stringResource(Res.string.bridge_apply))
                            }
                            OutlinedButton(onClick = { configure = false },
                                modifier = Modifier.fillMaxWidth().tvFocusHighlight(RoundedCornerShape(50))) { Text(stringResource(Res.string.cancel)) }
                        }
                        Surface(Modifier.weight(.66f), shape = RoundedCornerShape(28.dp), color = colors.surfaceContainer) {
                            options()
                        }
                    }
                }
            }
        } else AdaptiveModalBottomSheet(onDismissRequest = { configure = false }) { options() }
    }
}
