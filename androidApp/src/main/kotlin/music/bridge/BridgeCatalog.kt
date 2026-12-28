package music.bridge

import com.metrolist.shared.api.BridgeBrowse
import com.metrolist.shared.model.*
import com.metrolist.shared.playlistimport.ImportedPlaylistData
import com.metrolist.shared.playlistimport.UnifiedPlaylistImporter
import com.metrolist.shared.settings.BlockedContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object BridgeCatalog {
    @JvmStatic fun song(id: String, title: String, owner: String?, name: String?, duration: Long?, type: String?, image: String?) =
        SongItem(id, title, image ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            name?.takeIf { it.isNotBlank() }?.let { listOf(ArtistTiny(owner?.ifBlank { null }, it)) }.orEmpty(),
            null, duration, musicVideoType = type)

    private fun List<*>.visible() = BlockedContent.filterPlayableSongs(filterIsInstance<SongItem>())

    private suspend fun <T> fallback(block: () -> List<T>): List<T> =
        if (!Route.isActive()) emptyList() else withContext(Dispatchers.IO) {
            try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        }

    fun install() {
        UnifiedPlaylistImporter.bridgeParser = { input ->
            withContext(Dispatchers.IO) { MusicImporter.tryParseYandex(input) as? ImportedPlaylistData }
        }
        BridgeBrowse.publicMusic = {
            fallback {
                WebHome.musicShelves().mapNotNull {
                    val songs = it.videos.visible()
                    if (songs.isEmpty()) null else HomeSection(it.title, songs)
                }
            }
        }
        BridgeBrowse.artistSongs = { id -> fallback { WebArtist.officialSongs(id, null).visible() } }
        BridgeBrowse.search = { query, videos ->
            fallback {
                if (query.length !in 1..256) emptyList()
                else WebSearch.search(query, if (videos) "MUSIC_VIDEO_TYPE_UGC" else null).visible()
            }
        }
    }
}
