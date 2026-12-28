package com.metrolist.android.ui.screens

import android.content.Context
import android.os.Build
import android.provider.MediaStore.Audio.Media
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.model.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun deviceMusicPermission(back: () -> Unit): Boolean {
    val context = LocalContext.current
    val permission = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == 0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(stringResource(Res.string.bridge_device), style = MaterialTheme.typography.headlineSmall)
        Button(onClick = { request.launch(permission) }) { Text(stringResource(Res.string.bridge_access)) }
        TextButton(onClick = back) { Text(stringResource(Res.string.back)) }
    }
    return granted
}

internal suspend fun deviceMusic(context: Context): List<SongItem> = withContext(Dispatchers.IO) {
    val songs = mutableListOf<SongItem>()
    try {
        context.contentResolver.query(Media.EXTERNAL_CONTENT_URI,
            arrayOf(Media._ID, Media.TITLE, Media.ARTIST, Media.ALBUM, Media.ALBUM_ID, Media.DURATION),
            "is_music != 0 AND duration > 0", null, "title COLLATE NOCASE ASC")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val album = c.getLong(4)
                songs.add(SongItem("local_device_$id", c.getString(1) ?: id.toString(),
                    "content://media/external/audio/albumart/$album",
                    listOf(ArtistTiny(null, c.getString(2).orEmpty())), AlbumTiny("device_$album", c.getString(3).orEmpty()),
                    duration = c.getLong(5) / 1000, isLocal = true))
            }
        }
    } catch (_: SecurityException) { return@withContext emptyList() }
    songs
}

/** Keep transient grants out of persisted queue identifiers. Never resolve remote URLs as local media. */
internal object OpenAudio {
    private val files = android.util.LruCache<String, String>(64)
    fun url(id: String): String? = files.get(id)

    fun accepts(intent: android.content.Intent): Boolean =
        intent.action == android.content.Intent.ACTION_VIEW &&
            intent.data?.scheme in setOf("file", "content") &&
            (intent.type?.startsWith("audio/") == true || intent.type in setOf("application/ogg", "application/flac") ||
                intent.type == null && intent.data?.scheme == "content")

    suspend fun read(context: Context, intent: android.content.Intent): SongItem = withContext(Dispatchers.IO) {
        val uri = requireNotNull(intent.data)
        val resolver = context.contentResolver
        val location = if (uri.scheme == "file") {
            val file = java.io.File(requireNotNull(uri.path)).canonicalFile
            val storage = android.os.Environment.getExternalStorageDirectory().canonicalPath + "/"
            require(file.path.startsWith(storage) && !file.path.startsWith(storage + "Android/") && file.isFile)
            android.net.Uri.fromFile(file)
        } else {
            require(uri.authority?.substringAfterLast('@')?.startsWith(context.packageName) == false)
            val mime = intent.type ?: resolver.getType(uri).orEmpty()
            require(mime.startsWith("audio/") || mime == "application/ogg" || mime == "application/flac")
            uri
        }
        val metadata = android.media.MediaMetadataRetriever()
        try {
            resolver.openAssetFileDescriptor(location, "r")!!.use { descriptor ->
                if (descriptor.declaredLength < 0) metadata.setDataSource(descriptor.fileDescriptor)
                else metadata.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
                fun tag(key: Int) = metadata.extractMetadata(key)?.trim()?.takeIf { it.isNotBlank() }
                require(tag(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                val name = tag(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?: if (location.scheme == "content") runCatching {
                        resolver.query(location, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull() else null
                val artist = tag(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                val album = tag(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)
                val duration = tag(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000L)
                val id = "local_open_" + java.util.UUID.nameUUIDFromBytes(location.toString().toByteArray())
                files.put(id, location.toString())
                SongItem(id, name ?: location.lastPathSegment?.substringAfterLast('/') ?: "Audio", null,
                    listOfNotNull(artist?.let { ArtistTiny(null, it) }),
                    album?.let { AlbumTiny("device_" + id, it) }, duration = duration, isLocal = true)
            }
        } finally { metadata.release() }
    }
}
