package com.metrolist.android.ui.menu

import com.metrolist.android.R
import android.os.Build
import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import android.app.Service
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.content.ContextCompat
import androidx.core.app.ServiceCompat
import androidx.core.app.NotificationCompat
import org.koin.core.context.GlobalContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import com.metrolist.android.playback.SongDownloadManager
import com.metrolist.android.ui.download.rememberDownloadPermissionGate
import com.metrolist.shared.api.playlistSongs
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.loadAndCachePlaylist
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.model.*
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.menu.MediaMenuModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.metrolist.shared.db.entities.toSongItem
import org.jetbrains.compose.resources.stringResource

private suspend fun allAlbums(artist: ArtistItem, tracks: Boolean, progress: (Int, Int, Int) -> Unit): List<SongItem> {
    val repo = GlobalYouTubeRepository.instance
    val page = repo.getArtist(artist.id)
    val albums = linkedMapOf<String, AlbumItem>()
    var missed = 0
    for ((section, items) in page.sections) {
        val preview = items.filterIsInstance<AlbumItem>()
        if (preview.isEmpty()) continue
        preview.forEach { albums[it.id] = it }
        val (id, params) = page.sectionBrowseIds[section] ?: continue
        if (id.isNullOrBlank() || id == artist.id) continue
        val more = try { repo.getBrowseItems(id, params).filterIsInstance<AlbumItem>() }
            catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        if (more.isEmpty()) missed++
        more.forEach { albums[it.id] = it }
    }
    val songs = mutableListOf<SongItem>()
    for ((i, album) in albums.values.withIndex()) {
        progress(i, albums.size, songs.size)
        currentCoroutineContext().ensureActive()
        val loaded = try { repo.getAlbum(album.id, loadAllPages = true) } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        if (loaded == null || loaded.songs.isEmpty()) { missed++; continue }
        songs += loaded.songs.map { song -> song.copy(
            album = song.album ?: AlbumTiny(album.id, album.title),
            thumbnail = loaded.album.thumbnail ?: song.thumbnail,
        ) }
    }
    progress(albums.size, albums.size, songs.size)
    if (tracks) try { songs += repo.getArtistSongs(artist.id, page) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { missed++ }
    if (missed > 0) progress(-missed, albums.size, songs.size)
    return songs
}


private data class Batch(
    val item: YTItem, val mp3: Boolean, val preparing: String, val cancel: String, val error: String,
    val partial: String, val local: (suspend () -> List<SongItem>)?,
    val wave: (suspend ((Int) -> Unit) -> List<SongItem>)? = null, val target: Int = 0,
)

// The service owns the coroutine. Only local synthetic playlists need a custom loader.
class CollectService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = linkedMapOf<Int, Job>()
    private val notices = linkedMapOf<Int, android.app.Notification>()
    private fun foreground() {
        val n = notices.values.firstOrNull()
        if (n == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStart)
        } else ServiceCompat.startForeground(this, 20145, n,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
    }
    private var lastStart = 0

    private fun notice(id: Int, task: Batch, done: Int = 0, total: Int = 0, songs: Int = 0) {
        val cancel = PendingIntent.getService(this, id, Intent(this, CollectService::class.java)
            .setAction("cancel").putExtra("id", id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val counts = if (total > 0) "  ·  $done/$total  ·  ♫ $songs" else ""
        notices[id] = NotificationCompat.Builder(this, SongDownloadManager.CHANNEL_ID)
            .setContentTitle(task.item.title + if (task.mp3) " · MP3" else "")
            .setContentText(task.preparing + counts)
            .setSmallIcon(R.drawable.ic_notification).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(total, done, total == 0).setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(R.drawable.ic_notification_close, task.cancel, cancel).build()
        foreground()
    }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val id = intent?.getIntExtra("id", -1) ?: -1
        if (intent?.action == "cancel") {
            jobs[id]?.cancel()
            if (jobs.isEmpty()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val batch = pending[id] ?: run { if (jobs.isEmpty()) stopSelfResult(startId); return START_NOT_STICKY }
        try { notice(id, batch) } catch (_: RuntimeException) {
            notices.remove(id)
            pending.remove(id)
            toast(batch.error)
            if (jobs.isEmpty()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val item = batch.item
                val db = GlobalContext.get().get<MusicDatabase>()
                val manager = GlobalContext.get().get<SongDownloadManager>()
                var missed = 0
                val songs = withContext(Dispatchers.IO) {
                    val repo = GlobalYouTubeRepository.instance
                    when (item) {
                        is ArtistItem -> allAlbums(item, batch.mp3) { done, total, count ->
                            if (done < 0) missed = -done else scope.launch { if (id in notices) notice(id, batch, done, total, count) }
                        }
                        is AlbumItem -> {
                            val stored = db.dao().storedAlbumSongs(item.id).first().map { it.toSongItem() }
                            val albumSongs = if (stored.isNotEmpty() && db.dao().isAlbumDownloaded(item.id).first()) stored
                                else try { repo.getAlbum(item.id, loadAllPages = true)?.songs.orEmpty() }
                                catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                            albumSongs.ifEmpty { stored }.map {
                            it.copy(album = it.album ?: AlbumTiny(item.id, item.title), thumbnail = item.thumbnail ?: it.thumbnail)
                        }
                        }
                        is SongItem -> listOf(item)
                        is PlaylistItem -> batch.wave?.invoke { count ->
                            scope.launch { if (id in notices) notice(id,batch,count,batch.target,count) }
                        } ?: batch.local?.invoke() ?: run {
                            val key = item.id.removePrefix("VL")
                            val stored = db.dao().playlist(item.id).first() ?: db.dao().playlistByBrowseId(key).first()
                                ?: db.dao().playlistByBrowseId("VL$key").first()
                            val local = stored?.let { db.dao().playlistSongs(it.id).first().map { row -> row.toSongItem() } }.orEmpty()
                            if (local.isNotEmpty() && db.dao().isPlaylistDownloaded(key).first()) local else try {
                                db.loadAndCachePlaylist(repo, item.id).playlistSongs().ifEmpty { local }
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { local }
                        }
                        else -> emptyList()
                    }.filterNot { it.isLocal || it.isUnavailable || it.id.isBlank() }.distinctBy { it.id }
                }
                ensureActive()
                if (songs.isEmpty()) toast(batch.error) else {
                    val count = manager.downloadAll(songs, mp3 = batch.mp3)
                    if (batch.wave != null) toast(org.jetbrains.compose.resources.getString(
                        com.metrolist.shared.generated.resources.Res.string.bridge_wave_saved_count, count, batch.target))
                    else toast(getString(R.string.bridge_queued, count) + if (missed > 0) "\n" + batch.partial.replace("99999", missed.toString()) else "")
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { toast(batch.error) }
            finally {
                jobs.remove(id)
                notices.remove(id)
                pending.remove(id)
                if (scope.isActive) foreground()
            }
        }
        jobs[id] = job
        job.start()
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) { scope.cancel(); stopSelf() }
    override fun onDestroy() {
        jobs.keys.toList().forEach { pending.remove(it) }
        scope.cancel()
        super.onDestroy()
    }
    companion object {
        private val pending = ConcurrentHashMap<Int, Batch>()
        private val ids = AtomicInteger()
        internal fun start(context: Context, item: YTItem, mp3: Boolean, preparing: String, cancel: String,
                           error: String, partial: String, load: suspend () -> List<SongItem>,
                           target: Int = 0, wave: (suspend ((Int) -> Unit) -> List<SongItem>)? = null) {
            if (pending.values.any { it.item.id == item.id && it.mp3 == mp3 }) {
                Toast.makeText(context, preparing, Toast.LENGTH_SHORT).show()
                return
            }
            val id = ids.incrementAndGet()
            val local = item is PlaylistItem && (item.isLocal || item.id.startsWith("auto:"))
            pending[id] = Batch(item, mp3, preparing, cancel, error, partial, if (local) load else null, wave, target)
            try {
                ContextCompat.startForegroundService(context, Intent(context, CollectService::class.java).putExtra("id", id))
            } catch (_: RuntimeException) {
                pending.remove(id)
                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
internal fun bridgeActions(item: YTItem, dismiss: () -> Unit, load: suspend () -> List<SongItem>): List<PlayerMenuAction> {
    if (item is PlaylistItem && item.id == "auto:device") return emptyList()
    if (item is SongItem && (item.isLocal || item.isUnavailable)) return emptyList()
    val context = LocalContext.current.applicationContext
    val gate = rememberDownloadPermissionGate()
    var confirm by remember(item.id) { mutableStateOf<Boolean?>(null) }
    val failed = stringResource(Res.string.home_load_item_failed, item.title)
    val preparing = stringResource(Res.string.bridge_preparing)
    val cancel = stringResource(Res.string.cancel)
    val partial = stringResource(Res.string.bridge_partial, 99999)
    val export = stringResource(when (item) {
        is AlbumItem -> Res.string.bridge_mp3_album
        is PlaylistItem -> Res.string.bridge_mp3_list
        is ArtistItem -> Res.string.bridge_mp3_artist
        else -> Res.string.bridge_mp3
    })
    val albums = stringResource(Res.string.bridge_all_albums)
    fun submit(mp3: Boolean) {
        gate {
            CollectService.start(context, item, mp3, preparing, cancel, failed, partial, load)
            dismiss()
        }
    }
    confirm?.let { mp3 ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(item.title) },
            text = { Text(stringResource(Res.string.bridge_batch)) },
            confirmButton = { TextButton(onClick = { confirm = null; submit(mp3) }) { Text(if (mp3) export else albums) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(cancel) } })
    }
    return buildList {
        if (item is ArtistItem) add(PlayerMenuAction(MetrolistIcons.Outlined.Download, albums) { confirm = false })
        if (Build.VERSION.SDK_INT >= 29) add(PlayerMenuAction(MetrolistIcons.Outlined.Download, export) {
            if (item is SongItem) submit(true) else confirm = true
        })
    }
}

@Composable
internal fun MediaMenuModel.withBridgeDownloads(item: YTItem, dismiss: () -> Unit, load: suspend () -> List<SongItem>): MediaMenuModel {
    val extra = bridgeActions(item, dismiss, load) + com.metrolist.android.ui.screens.feedbackActions(item, dismiss)
    if (extra.isEmpty()) return this
    val groups = actionGroups.toMutableList()
    fun isDownload(action: PlayerMenuAction) =
        action.icon == MetrolistIcons.Outlined.Download || action.icon == MetrolistIcons.Outlined.OfflinePin
    val index = groups.indexOfFirst { it.any(::isDownload) }
    if (index < 0) groups.add(0, extra) else {
        val group = groups[index].toMutableList()
        group.addAll(group.indexOfFirst(::isDownload) + 1, extra)
        groups[index] = group
    }
    return copy(actionGroups = groups)
}
