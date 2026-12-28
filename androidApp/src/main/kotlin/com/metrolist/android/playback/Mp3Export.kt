package com.metrolist.android.playback

import android.content.ContentValues
import android.content.Context
import android.media.*
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.metrolist.shared.model.SongItem
import de.sciss.jump3r.mp3.*
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.nio.ByteOrder

private class Mp3Encoder(rate: Int, private val channels: Int) : Closeable {
    private val lame = Lame()
    private val flags: LameGlobalFlags
    private val data = ByteArray(32768)
    private val left = IntArray(4096)
    private val right = IntArray(4096)
    init {
        require(channels in 1..2)
        val gain = GainAnalysis()
        val bits = BitStream()
        val presets = Presets()
        val quant = Quantize()
        val pvt = QuantizePVT()
        val tag = VBRTag()
        val version = Version()
        val id = ID3Tag()
        val reservoir = Reservoir()
        val take = Takehiro()
        val mpg = MPGLib()
        val api = Interface()
        val common = Common()
        lame.setModules(gain, bits, presets, pvt, quant, tag, version, id, mpg)
        bits.setModules(gain, mpg, version, tag)
        id.setModules(bits, version)
        presets.setModules(lame)
        quant.setModules(bits, reservoir, pvt, take)
        pvt.setModules(take, reservoir, lame.enc.psy)
        reservoir.setModules(bits)
        take.setModules(pvt)
        tag.setModules(lame, bits, version)
        mpg.setModules(api, common)
        api.setModules(tag, common)
        flags = lame.lame_init().apply {
            num_channels = channels
            in_samplerate = rate
            mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            brate = if (rate < 32000) 128 else 192
            quality = 5
            bWriteVbrTag = false
            write_id3tag_automatic = false
        }
        check(lame.lame_init_params(flags) >= 0)
    }
    fun encode(buffer: java.nio.ByteBuffer, out: OutputStream) {
        val pcm = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        while (pcm.remaining() >= channels) {
            val count = minOf(left.size, pcm.remaining() / channels)
            repeat(count) { i ->
                left[i] = pcm.get().toInt() shl 16
                right[i] = if (channels == 2) pcm.get().toInt() shl 16 else left[i]
            }
            val length = lame.lame_encode_buffer_int(flags, left, right, count, data, 0, data.size)
            check(length >= 0)
            out.write(data, 0, length)
        }
    }
    fun finish(out: OutputStream) {
        val length = lame.lame_encode_flush(flags, data, 0, data.size)
        check(length >= 0)
        out.write(data, 0, length)
    }
    override fun close() { lame.lame_close(flags) }
}

internal object Mp3Export {
    private val lock = Mutex()
    private suspend fun lyrics(song: SongItem): String? {
        if (!com.metrolist.shared.settings.Settings.shared.bridgeEmbedLyrics) return null
        return try {
            withTimeoutOrNull(9500) {
                val repo = org.koin.core.context.GlobalContext.get().get<com.metrolist.shared.repository.LyricsRepository>()
                val result = repo.getCachedLyrics(song.id) ?: repo.getLyrics(song.id, song.title,
                    song.artists.joinToString(", ") { it.name }, song.duration?.times(1000L), song.album?.name)
                result?.lyrics?.let { raw ->
                    com.metrolist.shared.api.lyrics.LyricsUtils.parseLyrics(raw)
                        .joinToString("\n") { it.text }.trim().ifBlank { raw.trim() }.take(64000)
                }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    private fun tags(song: SongItem, artwork: ByteArray?, out: OutputStream, lyrics: String?) {
        val frames = ByteArrayOutputStream()
        val stream = DataOutputStream(frames)
        fun frame(key: String, value: ByteArray) {
            stream.writeBytes(key)
            stream.writeInt(value.size)
            stream.writeShort(0)
            stream.write(value)
        }
        fun text(key: String, value: String?) {
            if (!value.isNullOrBlank()) frame(key, byteArrayOf(1) + value.toByteArray(Charsets.UTF_16))
        }
        if (!lyrics.isNullOrBlank()) frame("USLT", byteArrayOf(1) + "und".toByteArray() +
            byteArrayOf(-2, -1, 0, 0) + lyrics.toByteArray(Charsets.UTF_16))
        text("TIT2", song.title)
        text("TPE1", song.artists.joinToString(", ") { it.name })
        text("TALB", song.album?.name)
        text("TRCK", song.trackNumber?.toString())
        text("TYER", song.year?.toString())
        if (artwork != null) frame("APIC", byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + artwork)
        out.write(byteArrayOf(73, 68, 51, 3, 0, 0))
        for (bit in 3 downTo 0) out.write((frames.size() shr (7 * bit)) and 127)
        frames.writeTo(out)
    }

    suspend fun save(context: Context, song: SongItem, path: String, control: AudioDownloadControl) = lock.withLock {
        require(Build.VERSION.SDK_INT >= 29)
        val resolver = context.contentResolver
        val files = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val artist = song.artists.joinToString(", ") { it.name }
        val base = listOf(artist, song.title).filter { it.isNotBlank() }.joinToString(" - ")
            .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(66)
        val name = "$base" + (if (com.metrolist.shared.settings.Settings.shared.bridgeEmbedLyrics) " [L]" else "") + " [" + song.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(16) + "].mp3"
        val folder = "Music/Metrolist/"
        if (resolver.query(files, arrayOf("_id"), "relative_path=? AND _display_name=? AND is_pending=0",
                arrayOf(folder, name), null)?.use { it.moveToFirst() } == true) return@withLock
        val artwork = DownloadedArtwork(context).exportArtwork(song.thumbnail)?.png
        val uri = checkNotNull(resolver.insert(files, ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, folder)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).buffered().use { out ->
                tags(song, artwork, out, lyrics(song))
                var encoder: Mp3Encoder? = null
                try {
                    decodePcm(context, path, control) { samples, rate, channels, _ ->
                        val current = encoder ?: Mp3Encoder(rate, channels).also { encoder = it }
                        current.encode(samples, out)
                        true
                    }
                    checkNotNull(encoder).finish(out)
                } finally { encoder?.close() }
            }
            check(!control.isCancelled)
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) == 1)
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }
}

internal suspend fun decodePcm(
    context: Context,
    path: String,
    control: AudioDownloadControl,
    startUs: Long = 0L,
    remote: MediaDataSource? = null,
    fastScan: Boolean = false,
    onPcm: (java.nio.ByteBuffer, Int, Int, Long) -> Boolean,
) {
    val extractor = MediaExtractor()
    try {
        if (remote != null) extractor.setDataSource(remote)
        else if (path.startsWith("content://")) extractor.setDataSource(context, Uri.parse(path), null)
        else extractor.setDataSource(path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        extractor.selectTrack(track)
        if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var eof = false
            val info = MediaCodec.BufferInfo()
            var stalls = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                control.awaitIfPaused()
                check(!control.isCancelled && stalls++ < 1000)
                var fed = false
                if (!eof) {
                    val index = codec.dequeueInputBuffer(if (fastScan) 0L else 5000L)
                    if (index >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(index))
                        val n = extractor.readSampleData(buffer, 0)
                        eof = n < 0
                        codec.queueInputBuffer(index, 0, n.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0),
                            if (eof) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!eof) extractor.advance()
                        fed = true
                        stalls = 0
                    }
                }
                // Keep several packets in flight while scanning. Do not wait for a decoder
                // that needs more packets before it can return its first frame.
                val output = codec.dequeueOutputBuffer(info, if (fastScan && fed) 0L else if (fastScan) 1600L else 10000L)
                if (output < 0) continue
                stalls = 0
                if (info.size > 0) {
                    val fmt = codec.outputFormat
                    check(!fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) || fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                    val pcm = checkNotNull(codec.getOutputBuffer(output))
                    pcm.position(info.offset)
                    pcm.limit(info.offset + info.size)
                    if (!onPcm(pcm.order(ByteOrder.nativeOrder()), fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT), info.presentationTimeUs)) break
                }
                codec.releaseOutputBuffer(output, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        } finally {
            codec.release()
        }
    } finally { extractor.release() }
}
