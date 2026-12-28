package music.bridge

import android.content.Context
import com.metrolist.shared.playlistimport.ImportedPlaylistData
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.playlistimport.UnifiedPlaylistImporter
import com.metrolist.shared.state.GlobalYouTubeRepository
import kotlinx.coroutines.*
import org.koin.core.context.GlobalContext
import com.metrolist.shared.db.MusicDatabase
import java.util.function.Consumer

object BridgeImport {
    @JvmStatic fun track(title: String, artist: String, album: String?, seconds: Long?) =
        PlaylistImportManager.CsvTrack(title, artist, null, album = album.orEmpty(), durationSeconds = seconds)
    @JvmStatic fun data(title: String, items: List<*>, cover: String?) =
        ImportedPlaylistData(title, items.filterIsInstance<PlaylistImportManager.CsvTrack>(), source = "Yandex Music", coverUrl = cover)
    @JvmStatic fun start(context: Context, input: String, favorites: Boolean, title: String?, status: Consumer<String>, finish: Consumer<String>) {
        val app = context.applicationContext
        GlobalContext.get().get<CoroutineScope>().launch(Dispatchers.IO) {
            val result = try {
                val parsed = MusicImporter.tryParseYandex(input) as? ImportedPlaylistData
                    ?: UnifiedPlaylistImporter.parseFromInput(input).getOrThrow()
                val manager = PlaylistImportManager(GlobalContext.get().get<MusicDatabase>(), GlobalYouTubeRepository.instance)
                val target = if (favorites) PlaylistImportManager.Destination.Favorites else PlaylistImportManager.Destination.NewLocal
                val matches = manager.resolveImportTracks(parsed.tracks, target, parsed.provider) { n, total, _ ->
                    android.os.Handler(app.mainLooper).post { status.accept("$n / $total") }
                }
                val saved = manager.importResolvedTracks(title?.takeIf { it.isNotBlank() } ?: parsed.title, matches, target,
                    parsed.provider, parsed.sourceYouTubePlaylistId, parsed.coverUrl).getOrThrow()
                saved.importedSongCount.toString() + " / " + parsed.tracks.size
            } catch (e: Exception) {
                BridgeUi.tr("Import failed", "Не удалось импортировать") + " · " + e.javaClass.simpleName
            }
            withContext(Dispatchers.Main) { finish.accept(result) }
        }
    }
}
