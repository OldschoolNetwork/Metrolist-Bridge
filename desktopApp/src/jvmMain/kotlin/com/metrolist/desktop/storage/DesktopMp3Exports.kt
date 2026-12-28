package com.metrolist.desktop.storage

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.playback.ffmpeg.FFmpegFrameGrabber
import com.metrolist.shared.repository.LyricsRepository
import com.metrolist.shared.settings.Settings
import de.sciss.jump3r.lowlevel.LameEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16
import org.koin.mp.KoinPlatform
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.file.Files
import javax.sound.sampled.AudioFormat

internal class DesktopMp3Exports(
    private val scope: CoroutineScope,
) {
    data class Progress(
        val pending: Int = 0,
        val saved: Int = 0,
        val failedTitle: String? = null,
    )

    val folder = File(System.getProperty("user.home"), "Music/Metrolist")
    private val state = MutableStateFlow(Progress())
    val progress = state.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()
    private val encoder = Mutex()

    fun enqueue(entries: List<DownloadedFile>) {
        val embed = Settings.shared.bridgeEmbedLyrics
        val added =
            synchronized(jobs) {
                if (jobs.isEmpty()) state.value = Progress()
                entries
                    .mapNotNull { entry ->
                        if (entry.songId in jobs) return@mapNotNull null
                        var saved = false
                        var failed = false
                        val job =
                            scope.launch(start = CoroutineStart.LAZY) {
                                try {
                                    encoder.withLock { export(entry, embed) }
                                    saved = true
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    failed = true
                                    AppLogger.warning("DownloadManager", "Could not export a local file as MP3", e)
                                }
                            }
                        jobs[entry.songId] = job
                        job.invokeOnCompletion {
                            synchronized(jobs) {
                                jobs.remove(entry.songId)
                                val current = state.value
                                state.value =
                                    Progress(
                                        pending = jobs.size,
                                        saved = current.saved + if (saved) 1 else 0,
                                        failedTitle = if (failed) entry.title else current.failedTitle,
                                    )
                            }
                        }
                        job
                    }.also { state.value = state.value.copy(pending = jobs.size) }
            }
        added.forEach(Job::start)
    }

    fun cancel() {
        synchronized(jobs) { jobs.values.toList() }.forEach { it.cancel() }
    }

    suspend fun cancelAndAwait(ids: Set<String>? = null) {
        val pending = synchronized(jobs) { if (ids == null) jobs.values.toList() else ids.mapNotNull(jobs::get) }
        pending.forEach { it.cancel() }
        pending.joinAll()
    }

    private suspend fun export(
        entry: DownloadedFile,
        embed: Boolean,
    ) {
        val source = checkNotNull(DownloadManager.availableDownloadAudio(entry))
        val lyrics = if (embed) cachedLyrics(entry.songId) else null
        val suffix = if (lyrics != null) " [L]" else ""
        val base = DownloadManager.buildAudioBaseName(entry.title, entry.artist, entry.songId)
        val target = File(folder, base + suffix + " [" + entry.songId.take(16) + "].mp3")
        // A previous export or a file placed here by the user must never be replaced.
        if (target.isFile && target.length() > 0L) return
        Files.createDirectories(folder.toPath())
        val partial = Files.createTempFile(folder.toPath(), ".metrolist-", ".part")
        try {
            Files.newOutputStream(partial).buffered().use { output ->
                writeTags(output, entry, lyrics)
                encode(source, output)
            }
            currentCoroutineContext().ensureActive()
            Files.move(partial, target.toPath())
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    private suspend fun cachedLyrics(songId: String): String? =
        try {
            val repository = KoinPlatform.getKoinOrNull()?.getOrNull<LyricsRepository>()
            repository?.getCachedLyrics(songId)?.lyrics?.takeIf { it.isNotBlank() }?.let { raw ->
                LyricsUtils
                    .parseLyrics(raw)
                    .joinToString("\n") { it.text }
                    .trim()
                    .ifBlank { raw.trim() }
                    .take(64000)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun writeTags(
        output: OutputStream,
        entry: DownloadedFile,
        lyrics: String?,
    ) {
        val bytes = ByteArrayOutputStream()
        val tags = DataOutputStream(bytes)

        fun frame(
            key: String,
            data: ByteArray,
        ) {
            tags.writeBytes(key)
            tags.writeInt(data.size)
            tags.writeShort(0)
            tags.write(data)
        }

        fun text(
            key: String,
            value: String?,
        ) {
            if (!value.isNullOrBlank()) frame(key, byteArrayOf(1) + value.toByteArray(Charsets.UTF_16))
        }

        text("TIT2", entry.title)
        text("TPE1", entry.artist)
        text("TALB", entry.album)
        text("TYER", entry.year?.toString())
        if (lyrics != null) {
            frame("USLT", byteArrayOf(1) + "und".toByteArray() + byteArrayOf(-2, -1, 0, 0) + lyrics.toByteArray(Charsets.UTF_16))
        }
        val thumbnail = entry.thumbnailFilePath?.let(DownloadManager::safePersistedFile)
        if (thumbnail != null && thumbnail.length() in 8L..8_388_608L) {
            val image = runCatching { thumbnail.readBytes() }.getOrNull()
            if (image != null && image.size >= 8) {
                val mime =
                    when {
                        image[0] == (-1).toByte() && image[1] == (-40).toByte() -> "image/jpeg"
                        image.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) -> "image/png"
                        else -> null
                    }
                if (mime != null) frame("APIC", byteArrayOf(0) + mime.toByteArray() + byteArrayOf(0, 3, 0) + image)
            }
        }
        // ID3v2.3 stores the tag length as four seven-bit bytes.
        output.write(byteArrayOf(73, 68, 51, 3, 0, 0))
        for (index in 3 downTo 0) output.write((bytes.size() shr (index * 7)) and 127)
        bytes.writeTo(output)
    }

    private suspend fun encode(
        source: File,
        output: OutputStream,
    ) {
        val context = currentCoroutineContext()
        FFmpegFrameGrabber.tryLoad()
        FFmpegFrameGrabber(source).use { grabber ->
            grabber.options["protocol_whitelist"] = "file"
            grabber.sampleFormat = AV_SAMPLE_FMT_S16
            grabber.audioChannels = 2
            grabber.sampleRate = 48000
            grabber.start()
            val format = AudioFormat(grabber.sampleRate.toFloat(), 16, 2, true, false)
            val lame = LameEncoder(format, 192, LameEncoder.CHANNEL_MODE_JOINT_STEREO, LameEncoder.QUALITY_MIDDLE, false)
            try {
                val pcm = ByteArray(16384)
                val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val mp3 = ByteArray(32768)
                var written = false
                while (true) {
                    context.ensureActive()
                    val frame = grabber.grabSamples() ?: break
                    val sourceSamples = frame.samples?.singleOrNull() as? ShortBuffer ?: continue
                    while (sourceSamples.hasRemaining()) {
                        val count = minOf(samples.capacity(), sourceSamples.remaining())
                        check(count % 2 == 0)
                        samples.clear()
                        samples.put(sourceSamples.slice().limit(count))
                        sourceSamples.position(sourceSamples.position() + count)
                        output.write(mp3, 0, lame.encodeBuffer(pcm, 0, count * 2, mp3))
                        written = true
                    }
                }
                check(written)
                output.write(mp3, 0, lame.encodeFinish(mp3))
            } finally {
                lame.close()
            }
        }
    }
}
