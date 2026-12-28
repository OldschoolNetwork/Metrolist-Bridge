package com.metrolist.android.ui.screens

import android.content.Context
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.generated.resources.bridge_wave
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.metrolist.android.R
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.model.*
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.compose.koinInject

internal object WaveFeedback {
    val revision = MutableStateFlow(0)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wave_feedback", Context.MODE_PRIVATE)
    fun rows(ctx: Context): Map<String,String> {
        val json = Settings.shared.bridgeWaveExclusions
        if (json.isBlank()) return prefs(ctx).all.mapValues { it.value.toString() }
        return runCatching { kotlinx.serialization.json.Json.decodeFromString<Map<String,String>>(json) }.getOrDefault(emptyMap())
    }
    fun set(ctx: Context, key: String, name: String?) {
        val entries = rows(ctx).toMutableMap()
        if (name == null) entries.remove(key) else entries[key] = name
        Settings.shared.bridgeWaveExclusions = kotlinx.serialization.json.Json.encodeToString(entries)
        revision.value++
    }
    fun artist(song: SongItem) = song.artists.firstOrNull()?.let { it.id ?: it.name.lowercase() }.orEmpty()
    fun excluded(song: SongItem, rows: Map<String,String>, ordinary: Boolean): Boolean =
        song.artists.any { "ban:" + (it.id ?: it.name.lowercase()) in rows } ||
            ordinary && ("song:" + song.id in rows || song.artists.any { "artist:" + (it.id ?: it.name.lowercase()) in rows })
}

@Composable
internal fun feedbackActions(item: YTItem, dismiss: () -> Unit): List<PlayerMenuAction> {
    val ctx = LocalContext.current
    val player = LocalPlayerConnection.current ?: return emptyList()
    val title by player.queueTitle.collectAsState()
    val base = org.jetbrains.compose.resources.stringResource(com.metrolist.shared.generated.resources.Res.string.bridge_wave)
    val standard = title == "♫ $base" || title == base
    val song = item as? SongItem
    val artist = if (item is ArtistItem) ArtistTiny(item.id, item.title) else song?.artists?.firstOrNull()
    fun apply(key: String, value: String) {
        WaveFeedback.set(ctx, key, value)
        dismiss()
    }
    return buildList {
        if (standard && song != null && !song.isLocal) {
            add(PlayerMenuAction(MetrolistIcons.Outlined.Tune, ctx.getString(R.string.wave_less)) {
                WaveFeedback.set(ctx, "near:" + song.id, WaveFeedback.artist(song))
                apply("song:" + song.id, song.title + " · " + song.artists.joinToString { it.name })
                if (player.currentSong.value?.id == song.id && player.currentMediaItemIndex.value < player.queueSongs.value.lastIndex)
                    player.skipToNext()
            })
        }
        if (artist != null && (item is ArtistItem || standard || title?.startsWith("♫ ") == true)) {
            val key = artist.id ?: artist.name.lowercase()
            if (standard || item is ArtistItem) add(PlayerMenuAction(MetrolistIcons.Outlined.Tune, ctx.getString(R.string.wave_less_artist), artist.name) {
                apply("artist:$key", artist.name)
            })
            add(PlayerMenuAction(MetrolistIcons.Outlined.Tune, ctx.getString(R.string.wave_ban), artist.name) { apply("ban:$key", artist.name) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WaveFeedbackScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val db: MusicDatabase = koinInject()
    val revision by WaveFeedback.revision.collectAsState()
    val rows = remember(revision) { WaveFeedback.rows(ctx).filterKeys { !it.startsWith("near:") } }
    val dislikes by SongLikeState.dislikedSongIds.collectAsState()
    val names by produceState<Map<String,String>>(emptyMap(), dislikes) {
        value = dislikes.chunked(400).flatMap { db.dao().getSongsByIds(it) }.associate { it.id to it.title }
    }
    Scaffold(topBar = { TopAppBar(title = { Text(ctx.getString(R.string.wave_feedback)) }, navigationIcon = {
        IconButton(onClick = back) { Icon(MetrolistIcons.AutoMirrored.Filled.ArrowBack, "Back") }
    }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 140.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (rows.isEmpty() && dislikes.isEmpty()) item { Text(ctx.getString(R.string.wave_empty_feedback)) }
            val all = rows + dislikes.associate { "dis:$it" to (names[it] ?: it) }
            items(all.keys.sorted(), key = { it }) { key ->
                val kind = key.substringBefore(':')
                val id = key.substringAfter(':')
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(all.getValue(key), style = MaterialTheme.typography.titleMedium)
                            Text(ctx.getString(when (kind) {
                                "dis" -> R.string.wave_dislikes
                                "artist" -> R.string.wave_less_artist
                                "ban" -> R.string.wave_ban
                                else -> R.string.wave_less
                            }), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = {
                            if (kind == "dis") SongLikeState.removeDislike(id) else {
                                if (kind == "song") WaveFeedback.set(ctx, "near:$id", null)
                                WaveFeedback.set(ctx, key, null)
                            }
                        }) { Text(ctx.getString(R.string.wave_restore)) }
                    }
                }
            }
        }
    }
}
