package com.metrolist.android.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.*
import android.os.Environment
import android.util.Base64
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.metrolist.shared.backup.checkpointBackupDatabase
import com.metrolist.shared.db.*
import com.metrolist.shared.db.entities.*
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.PortableSettings
import com.metrolist.shared.settings.Settings
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.*
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject

data class PhoneParts(val mask: Int) {
    init { require(mask in 1..31) }
    val library get() = mask and 1 != 0
    val preferences get() = mask and 2 != 0
    val accounts get() = mask and 4 != 0
    val subscriptions get() = mask and 8 != 0
    val downloads get() = mask and 16 != 0
    val profile get() = mask != 16
    fun filter(data: PortableSettings) = Settings.shared.selectPhoneSettings(data, library, preferences, accounts)
}

private data class Track(val song: SongItem, val audio: CachedAudioEntity)

internal class IncomingMove(
    private val app: Context,
    private val database: MusicDatabase,
    val parts: PhoneParts,
    val cleanup: () -> Unit,
    private val acknowledge: () -> Unit,
) : Closeable {
    private val tracks = mutableListOf<Track>()
    private val created = mutableListOf<File>()
    private val ids = hashSetOf<String>()
    private val folder = File(app.filesDir, "downloads").apply { check(isDirectory || mkdir()) }

    suspend fun readTrack(header: JSONObject, input: DataInputStream) {
        val song = Json.decodeFromString<SongItem>(header.getString("song"))
        require(!song.isLocal && song.id.length in 1..256 && ids.add(song.id))
        val mime = header.getString("mime")
        require(mime.length <= 128 && mime.startsWith("audio/"))
        val size = header.getLong("size")
        require(size in 1..2_147_483_648L)
        if (database.dao().cachedAudio(song.id)?.kind == KIND_DOWNLOAD) {
            input.receiveFile(null, size)
            return
        }
        val file = File.createTempFile("move-", ".part", folder)
        created.add(file)
        input.receiveFile(file, size)
        val ext = when {
            "webm" in mime -> ".webm"
            "mpeg" in mime -> ".mp3"
            "ogg" in mime -> ".ogg"
            "flac" in mime -> ".flac"
            else -> ".m4a"
        }
        val final = File(folder, UUID.randomUUID().toString() + ext)
        check(file.renameTo(final))
        created.add(final)
        val now = System.currentTimeMillis()
        tracks.add(Track(song, CachedAudioEntity(
            songId = song.id, title = song.title, artist = song.artists.joinToString(", ") { it.name },
            album = song.album?.name, thumbnailUrl = song.thumbnail, filePath = final.path,
            mimeType = mime, fileSize = size, cachedAt = now, lastAccessedAt = now,
            cacheLocation = "DOWNLOAD_INTERNAL", kind = KIND_DOWNLOAD,
        )))
    }

    private suspend fun MusicDatabase.index(track: Track) {
        val dao = dao()
        val id = track.song.id
        if (dao.song(id).first() == null) dao.upsertHistorySong(track.song)
        dao.upsert(track.audio)
        dao.updateDownloadedInfo(id, true, Clock.System.now().toLocalDateTime(TimeZone.UTC))
        dao.updateCachedInfo(id, false)
    }

    suspend fun installSongs(snapshot: File?) {
        if (snapshot == null) {
            if (tracks.isNotEmpty()) database.withDatabaseTransaction {
                tracks.forEach {
                    check(database.dao().cachedAudio(it.song.id)?.kind != KIND_DOWNLOAD)
                    database.index(it)
                }
            }
            created.clear()
            return
        }
        // Paths in the sender's database never point to files on this device.
        SQLiteDatabase.openDatabase(snapshot.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use {
            it.execSQL("DELETE FROM cached_audio")
            it.execSQL("UPDATE song SET isDownloaded=0, dateDownload=NULL, isCached=0")
        }
        val copy = Room.databaseBuilder<MusicDatabase>(context = app, name = snapshot.path)
            .setDriver(AndroidSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        try {
            val existing = database.dao().cachedAudioByLastAccessed(KIND_DOWNLOAD)
            copy.withDatabaseTransaction {
                for (audio in existing) {
                    val song = database.dao().song(audio.songId).first()?.toSongItem() ?: continue
                    copy.index(Track(song, audio))
                }
                tracks.forEach { copy.index(it) }
            }
        } finally {
            copy.close()
        }
        AndroidSQLiteDriver().open(snapshot.path).use(::checkpointBackupDatabase)
    }

    fun committed() {
        created.clear()
        runCatching { acknowledge() }
    }

    override fun close() { created.forEach { it.delete() } }
}

// Each frame has a bounded JSON header. Binary bodies are streamed, followed by SHA-256.
private fun DataInputStream.header(): JSONObject {
    val count = readInt()
    require(count in 1..65536)
    return JSONObject(ByteArray(count).also { readFully(it) }.decodeToString())
}

private fun DataOutputStream.header(data: JSONObject) {
    val bytes = data.toString().encodeToByteArray()
    require(bytes.size in 1..65536)
    writeInt(bytes.size)
    write(bytes)
    flush()
}

private suspend fun InputStream.pump(output: OutputStream?, size: Long): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var left = size
    while (left > 0) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (n < 0) throw EOFException()
        digest.update(buffer, 0, n)
        output?.write(buffer, 0, n)
        left -= n
    }
    return digest.digest()
}

private suspend fun DataInputStream.receiveFile(file: File?, size: Long) {
    if (file != null) check(file.parentFile!!.usableSpace > size + 32L * 1024 * 1024)
    val actual = file?.outputStream().use { pump(it, size) }
    check(MessageDigest.isEqual(actual, ByteArray(32).also { readFully(it) }))
}

private suspend fun DataOutputStream.sendFile(data: JSONObject, input: InputStream, size: Long) {
    header(data.put("size", size))
    write(input.pump(this, size))
    flush()
}

internal sealed interface MoveStatus {
    data class Ready(val value: String) : MoveStatus
    data class Confirm(val parts: PhoneParts, val count: Int, val name: String, val reply: CompletableDeferred<Boolean>) : MoveStatus
    data class Working(val done: Int, val total: Int) : MoveStatus
    data class Finished(val count: Int) : MoveStatus
    data object Applying : MoveStatus
    data object Failed : MoveStatus
}

internal class PhoneMove(
    private val app: Context,
    private val database: MusicDatabase,
    private val report: (MoveStatus) -> Unit,
) : Closeable {
    private val backup = BackupRestoreManager(app, database)
    private val resources = mutableListOf<Closeable>()
    private var closed = false
    private val random = SecureRandom()
    private val profile = File(app.noBackupFilesDir, "transfer-" + UUID.randomUUID() + ".zip")

    private fun <T : Closeable> T.track(): T = synchronized(resources) {
        if (closed) {
            close()
            throw CancellationException()
        }
        resources.add(this)
        this
    }

    override fun close() {
        val active = synchronized(resources) {
            closed = true
            resources.toList().asReversed().also { resources.clear() }
        }
        active.forEach { runCatching { it.close() } }
    }

    suspend fun start(parts: PhoneParts?, usb: Boolean, qr: String?) = withContext(Dispatchers.IO) {
        val expiry = launch { delay(300_000); close() }
        try {
            val streams = when {
                usb -> usbLink(parts != null)
                parts != null -> wifiServer()
                else -> wifiClient(checkNotNull(qr))
            }
            expiry.cancel()
            val (input, output) = streams
            val count = if (parts != null) send(parts, input, output) else receive(input, output)
            report(MoveStatus.Finished(count))
        } finally {
            expiry.cancel()
            close()
            profile.delete()
        }
    }

    private fun usbLink(sending: Boolean): Pair<DataInputStream, DataOutputStream> {
        val code = (10000000 + random.nextInt(90000000)).toString()
        val server = LocalServerSocket("metrolist.bridge.move.$code").track()
        report(MoveStatus.Ready(code))
        val socket = server.accept().track()
        check(socket.peerCredentials.uid in setOf(2000, 0))
        socket.soTimeout = 180000
        val input = DataInputStream(socket.inputStream.buffered())
        val hello = input.header()
        check(hello.getString("code") == code && hello.getBoolean("send") == sending)
        return input to DataOutputStream(socket.outputStream.buffered())
    }

    private fun network(): Network {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.first { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    private fun pin(cert: X509Certificate) =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(cert.encoded), Base64.NO_WRAP or Base64.URL_SAFE)

    private fun wifiServer(): Pair<DataInputStream, DataOutputStream> {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val address = cm.getLinkProperties(network())!!.linkAddresses.map { it.address }
            .first { it is Inet4Address && it.isSiteLocalAddress }
        val identity = HeldCertificate.Builder().commonName("Metrolist Bridge").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(identity).build()
        val listener = tls.sslContext().serverSocketFactory.createServerSocket(0, 1, address).track()
        val token = UUID.randomUUID().toString()
        report(MoveStatus.Ready("metrolist-bridge://move?host=" + address.hostAddress +
            "&port=" + listener.localPort + "&pin=" + pin(identity.certificate) + "&token=$token"))
        val socket = listener.accept().track()
        socket.soTimeout = 180000
        val input = DataInputStream(socket.getInputStream().buffered())
        check(input.header().getString("token") == token)
        return input to DataOutputStream(socket.getOutputStream().buffered())
    }

    private fun wifiClient(qr: String): Pair<DataInputStream, DataOutputStream> {
        val uri = Uri.parse(qr)
        require(qr.startsWith("metrolist-bridge://move?"))
        val ip = requireNotNull(uri.getQueryParameter("host"))
        require(ip.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")))
        val address = InetAddress.getByName(ip)
        require(address is Inet4Address && address.isSiteLocalAddress)
        val expected = requireNotNull(uri.getQueryParameter("pin"))
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                throw java.security.cert.CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty() || pin(chain.first()) != expected) throw java.security.cert.CertificateException()
            }
        }
        val port = uri.getQueryParameter("port")!!.toInt()
        val raw = network().socketFactory.createSocket().track()
        raw.connect(InetSocketAddress(address, port), 15000)
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
        val socket = (tls.socketFactory.createSocket(raw, ip, port, true) as SSLSocket).track()
        socket.soTimeout = 180000
        socket.startHandshake()
        val out = DataOutputStream(socket.getOutputStream().buffered())
        out.header(JSONObject().put("token", requireNotNull(uri.getQueryParameter("token"))))
        return DataInputStream(socket.getInputStream().buffered()) to out
    }

    private fun openDownload(row: CachedAudioEntity): InputStream {
        val uri = Uri.parse(row.filePath)
        if (uri.scheme == "content" && android.os.Build.VERSION.SDK_INT >= 29) {
            require(uri.authority == "media" && uri.pathSegments.let {
                it.size == 4 && it[1] == "audio" && it[2] == "media" && it.last().toLongOrNull() != null
            })
            app.contentResolver.query(uri, arrayOf("relative_path", "_size"), null, null, null).use {
                check(it != null && it.moveToFirst() &&
                    it.getString(0).trimEnd('/') == "Music/Metrolist/Downloads" && it.getLong(1) == row.fileSize)
            }
            return checkNotNull(app.contentResolver.openInputStream(uri))
        }
        val file = File(row.filePath).canonicalFile
        val internal = File(app.filesDir, "downloads").canonicalFile
        val shared = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Metrolist/Downloads").canonicalFile
        require(file.parentFile in setOf(internal, shared) && file.isFile && file.length() == row.fileSize)
        return file.inputStream()
    }

    private suspend fun send(parts: PhoneParts, input: DataInputStream, output: DataOutputStream): Int {
        val entries = if (parts.downloads) database.dao().cachedAudioByLastAccessed(KIND_DOWNLOAD) else emptyList()
        output.header(JSONObject().put("type", "start").put("mask", parts.mask).put("count", entries.size)
            .put("name", com.metrolist.shared.deviceconnect.localDeviceDisplayName().take(80)))
        check(input.header().getString("type") == "accept")
        report(MoveStatus.Working(0, entries.size))
        if (parts.profile) {
            backup.backup(profile, profile = true, parts = parts).getOrThrow()
            profile.inputStream().use { output.sendFile(JSONObject().put("type", "profile"), it, profile.length()) }
            profile.delete()
        }
        for ((i, entry) in entries.withIndex()) {
            val song = checkNotNull(database.dao().song(entry.songId).first()).toSongItem()
            check(!song.isLocal && entry.fileSize in 1..2_147_483_648L)
            val info = JSONObject().put("type", "song")
                .put("song", Json.encodeToString(song.copy(libraryAddToken = null, libraryRemoveToken = null)))
                .put("mime", entry.mimeType?.takeIf { it.startsWith("audio/") } ?: "audio/mp4")
            openDownload(entry).use { output.sendFile(info, it, entry.fileSize) }
            report(MoveStatus.Working(i + 1, entries.size))
        }
        output.header(JSONObject().put("type", "end"))
        check(input.header().getString("type") == "ok")
        return entries.size
    }

    private suspend fun receive(input: DataInputStream, output: DataOutputStream): Int {
        val start = input.header()
        require(start.getString("type") == "start")
        val parts = PhoneParts(start.getInt("mask"))
        val count = start.getInt("count")
        require(count in 0..50000 && (parts.downloads || count == 0))
        val reply = CompletableDeferred<Boolean>()
        report(MoveStatus.Confirm(parts, count, start.getString("name").take(80), reply))
        check(withTimeout(150000) { reply.await() })
        output.header(JSONObject().put("type", "accept"))
        report(MoveStatus.Working(0, count))
        IncomingMove(app, database, parts, { profile.delete() }) { output.header(JSONObject().put("type", "ok")) }.use { move ->
            if (parts.profile) {
                val zip = input.header()
                require(zip.getString("type") == "profile")
                val size = zip.getLong("size")
                require(size in 1..1_073_741_824L)
                input.receiveFile(profile, size)
            }
            repeat(count) {
                val meta = input.header()
                require(meta.getString("type") == "song")
                move.readTrack(meta, input)
                report(MoveStatus.Working(it + 1, count))
            }
            require(input.header().getString("type") == "end")
            currentCoroutineContext().ensureActive()
            report(MoveStatus.Applying)
            if (parts.profile) {
                backup.restoreMove(profile, move).getOrThrow()
            } else {
                move.installSongs(null)
                move.committed()
            }
        }
        return count
    }
}
