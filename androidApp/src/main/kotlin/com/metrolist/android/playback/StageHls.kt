package com.metrolist.android.playback

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.max

/** Live HLS for one selected receiver. Neither artwork nor PCM nor TS fragments touch storage. */
internal class StageHls(local: InetAddress, private val receiver: InetAddress, private val legacyCast: Boolean = false, master: Boolean = !legacyCast) : Closeable {
    private data class Frame(val bytes: ByteArray, val time: Long, val video: Boolean, val key: Boolean = false)
    private data class Segment(val index: Long, val startMs: Long, val seconds: Double, val bytes: ByteArray)
    private val path = "/" + ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } + "/"
    private val host = checkNotNull(local.hostAddress).substringBefore('%').let { if (':' in it) "[$it]" else it }
    private val server = ServerSocket(0, 8, local).apply { soTimeout = 1000 }
    val url = "http://$host:" + server.localPort + path + if (master) "stage.m3u8" else "live.m3u8"
    @Volatile private var variant = "BANDWIDTH=6500000"
    private var epochMs = 0L
    @Volatile private var firstFrameNs = 0L
    val elapsedMs: Long get() = (System.nanoTime() - firstFrameNs) / 1_000_000

    fun describe(width: Int, height: Int, bitrate: Int) {
        variant = "BANDWIDTH=${bitrate * 3 / 2 + 250000},RESOLUTION=${width}x$height"
    }

    private val clients = ConcurrentHashMap<Socket, Long>()
    private val workers = ThreadPoolExecutor(0, 5, 15, TimeUnit.SECONDS, SynchronousQueue<Runnable>()) { job ->
        Thread(job, "Metrolist TV response").apply { isDaemon = true }
    }
    @Volatile private var closed = false
    @Volatile private var published = emptyList<Segment>()
    val ready: Boolean get() = !closed && published.size >= 3 && published.sumOf { it.seconds } >= (if (legacyCast) 5.5 else 3.0)

    private val served = java.util.concurrent.atomic.AtomicInteger()
    val servedSegments: Int get() = served.get()

    private val mux = TransportStream()
    private val pictures = ArrayDeque<Frame>()
    private val sounds = ArrayDeque<Frame>()
    private var stillPicture: ByteArray? = null
    @Volatile var holdingPicture = false
        private set
    private var nextKeyUs: Long? = null
    private var pictureBytes = 0
    private var originUs: Long? = null
    private var sequence = 0L

    init {
        thread(name = "Metrolist TV", isDaemon = true) {
            while (!closed) {
                val now = System.nanoTime()
                clients.forEach { (socket, since) ->
                    if (now - since > 15_000_000_000L) runCatching { socket.close() }
                }
                try {
                    val socket = server.accept()
                    if (socket.inetAddress != receiver || closed) {
                        socket.close()
                        continue
                    }
                    clients[socket] = System.nanoTime()
                    try {
                        workers.execute {
                            try {
                                socket.use { if (!closed) serve(it) }
                            } catch (_: IOException) {
                                // Receivers cancel preloads when a new playlist arrives.
                            } finally {
                                clients.remove(socket)
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        clients.remove(socket)
                        socket.close()
                    }
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    if (!closed) close()
                }
            }
        }
    }

    @Synchronized
    fun video(data: ByteArray, ptsUs: Long, key: Boolean) {
        // After repeating an IDR, predicted frames from the old GOP are no longer decodable.
        if (holdingPicture && !key) return
        if (closed || data.isEmpty() || data.size > 4_194_304 || ptsUs < 0) return
        if (pictures.isNotEmpty() && ptsUs <= pictures.last.time) return
        if (key && hasStandalonePicture(data)) {
            stillPicture = data.copyOf()
        } else if (holdingPicture) {
            return
        }
        holdingPicture = false
        appendVideo(data, ptsUs, key)
    }

    // Check the Annex B bitstream too. Some codecs mark non-IDR pictures as sync samples.
    private fun hasStandalonePicture(data: ByteArray): Boolean {
        var sps = false
        var pps = false
        for (i in 2 until data.lastIndex) {
            if (data[i] != 1.toByte() || data[i - 1] != 0.toByte() || data[i - 2] != 0.toByte()) continue
            when (data[i + 1].toInt() and 31) {
                7 -> sps = true
                8 -> pps = true
                5 -> return sps && pps
            }
        }
        return false
    }

    private fun appendVideo(data: ByteArray, ptsUs: Long, key: Boolean) {
        if (pictures.size >= 240 || pictureBytes + data.size > 8_388_608) {
            // If an encoder stops sending IDRs, wait for the next independently decodable unit.
            pictures.clear()
            pictureBytes = 0
            nextKeyUs = null
        }
        if (pictures.isEmpty()) {
            if (!key) return
            if (originUs == null) {
                originUs = ptsUs
                epochMs = System.currentTimeMillis()
                firstFrameNs = System.nanoTime()
            }
        } else if (key && nextKeyUs == null && ptsUs - pictures.first.time >= 500_000L) {
            nextKeyUs = ptsUs
        }
        pictures.add(Frame(data.copyOf(), ptsUs, true, key))
        pictureBytes += data.size
        seal()
    }

    @Synchronized
    fun audio(data: ByteArray, ptsUs: Long) {
        if (closed || data.isEmpty() || data.size > 8184 || ptsUs < 0) return
        if (sounds.isNotEmpty() && ptsUs <= sounds.last.time) return
        if (sounds.size >= 320) sounds.removeFirst()
        sounds.add(Frame(data.copyOf(), ptsUs, false))
        // Some devices stop drawing on virtual displays when the handset sleeps.
        // Keep publishing on the AAC clock, without waiting for the display to wake.
        val still = stillPicture
        if (still != null && pictures.isNotEmpty() && ptsUs - pictures.last.time >= 550_000L) {
            holdingPicture = true
            appendVideo(still, ptsUs, key = true)
            return
        }
        seal()
    }

    // Encoders drain independently. Hold the boundary until AAC reaches the new IDR,
    // or briefly allow video to run ahead if audio production has stopped.
    private fun seal() {
        val end = nextKeyUs ?: return
        if ((sounds.peekLast()?.time ?: Long.MIN_VALUE) < end - 21_334 && pictures.last.time < end + 300_000) return
        val start = pictures.first.time
        val bytes = ByteArrayOutputStream(pictureBytes + 64 * 1024)
        mux.tables(bytes)
        while (sounds.isNotEmpty() && sounds.first.time < start) sounds.removeFirst()
        while (pictures.first.time < end || (sounds.isNotEmpty() && sounds.first.time < end)) {
            val frame = if (sounds.isEmpty() || pictures.first.time <= sounds.first.time) {
                pictures.removeFirst().also { pictureBytes -= it.bytes.size }
            } else sounds.removeFirst()
            mux.write(bytes, frame, frame.time - checkNotNull(originUs))
        }
        val segment = Segment(sequence++, (start - checkNotNull(originUs)) / 1000L, (end - start) / 1_000_000.0, bytes.toByteArray())
        // Keep recently expired segments available for clients already fetching an older playlist.
        published = published.takeLast(47) + segment
        nextKeyUs = null
    }

    private fun playlist(segments: List<Segment>): ByteArray {
        // HLS receivers choose the live edge relative to the target duration.
        // Keep the seekable range stable for Cast's native progress display.
        var first = segments.lastIndex
        var seconds = segments.last().seconds
        while (first > 0 && seconds < (if (legacyCast) 8.0 else 3.5)) seconds += segments[--first].seconds
        val window = segments.subList(first, segments.size)
        return buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n")
            append("#EXT-X-MEDIA-SEQUENCE:").append(window.first().index).append('\n')
            if (!legacyCast) append("#EXT-X-START:TIME-OFFSET=-1.8,PRECISE=NO\n")
            if (!legacyCast) append("#EXT-X-INDEPENDENT-SEGMENTS\n")
            if (!legacyCast) append("#EXT-X-PROGRAM-DATE-TIME:").append(java.time.Instant.ofEpochMilli(epochMs + window.first().startMs)).append('\n')
            window.forEach {
                append("#EXTINF:").append(String.format(Locale.ROOT, "%.6f", it.seconds)).append(",\n")
                append(it.index).append(".ts\n")
            }
        }.toByteArray(Charsets.US_ASCII)
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 3500
        val input = socket.getInputStream().buffered()
        val buffer = StringBuilder()
        while (buffer.length < 8192 && !buffer.endsWith("\r\n\r\n")) {
            val ch = input.read()
            if (ch < 0) return
            buffer.append(ch.toChar())
        }
        if (!buffer.endsWith("\r\n\r\n")) return
        val headers = buffer.toString().split("\r\n")
        val request = headers.first().split(' ', limit = 3)
        if (request.size != 3) return
        val method = request[0]
        val resource = request[1].substringBefore('?')
        val output = socket.getOutputStream()
        fun reply(status: String, length: Int, extra: String = "") {
            output.write(
                ("HTTP/1.1 $status\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                    "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                    "Access-Control-Allow-Headers: Range, Content-Type, Origin, Accept\r\n" +
                    "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n" +
                    "Content-Length: $length\r\n$extra\r\n").toByteArray(Charsets.US_ASCII),
            )
        }
        if (!resource.startsWith(path)) return reply("404 Not Found", 0)
        if (method == "OPTIONS") return reply("204 No Content", 0)
        if (method != "GET" && method != "HEAD") return reply("405 Method Not Allowed", 0)
        val name = resource.removePrefix(path)
        val items = published
        if (items.isEmpty()) return reply("503 Service Unavailable", 0, "Retry-After: 1\r\n")
        val manifest = name == "stage.m3u8" || name == "live.m3u8"
        val body = when (name) {
            "stage.m3u8" -> "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:$variant\nlive.m3u8\n".toByteArray(Charsets.US_ASCII)
            "live.m3u8" -> playlist(items)
            else -> items.firstOrNull { name == it.index.toString() + ".ts" }?.bytes ?: return reply("404 Not Found", 0)
        }
        val type = if (!manifest) "video/mp2t" else if (legacyCast) "application/x-mpegURL" else "application/vnd.apple.mpegurl"
        var extra = "Content-Type: $type\r\nAccept-Ranges: bytes\r\n"
        val range = headers.firstOrNull { it.startsWith("Range:", ignoreCase = true) }
        var first = 0
        var last = body.lastIndex
        if (range != null) {
            fun badRange() = reply("416 Range Not Satisfiable", 0, "Content-Range: bytes */" + body.size + "\r\n")
            val match = Regex("bytes=(\\d*)-(\\d*)").matchEntire(range.substringAfter(':').trim()) ?: return badRange()
            val (left, right) = match.destructured
            if (left.isBlank()) {
                first = max(0, body.size - (right.toIntOrNull() ?: return badRange()))
            } else {
                first = left.toIntOrNull() ?: return badRange()
                if (right.isNotBlank()) last = minOf(last.toLong(), right.toLongOrNull() ?: return badRange()).toInt()
            }
            if (first !in 0..last) return badRange()
            extra += "Content-Range: bytes $first-$last/" + body.size + "\r\n"
        }
        val length = last - first + 1
        reply(if (range == null) "200 OK" else "206 Partial Content", length, extra)
        if (method == "GET") {
            output.write(body, first, length)
            if (!manifest) served.incrementAndGet()
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { server.close() }
        clients.keys.forEach { runCatching { it.close() } }
        workers.shutdownNow()
        stillPicture = null
        pictures.clear()
        sounds.clear()
        published = emptyList()
    }

    /** MPEG-TS, program 1, AVC PID 256 and AAC PID 257. A continuous 90 kHz clock spans all fragments. */
    private class TransportStream {
        private val counters = IntArray(8192)
        private val packet = ByteArray(188)
        private val delimiter = byteArrayOf(0, 0, 0, 1, 9, 0xf0.toByte())

        fun tables(out: ByteArrayOutputStream) {
            table(out, 0, intArrayOf(0, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1, 0xf0, 0))
            table(out, 4096, intArrayOf(2, 0xb0, 23, 0, 1, 0xc1, 0, 0, 0xe1, 0, 0xf0, 0,
                0x1b, 0xe1, 0, 0xf0, 0, 0x0f, 0xe1, 1, 0xf0, 0))
        }

        private fun table(out: ByteArrayOutputStream, pid: Int, fields: IntArray) {
            header(pid, true, false)
            packet[4] = 0
            var crc = -1
            var pos = 5
            for (value in fields) {
                packet[pos++] = value.toByte()
                crc = crc xor (value shl 24)
                repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
            }
            for (shift in 24 downTo 0 step 8) packet[pos++] = (crc ushr shift).toByte()
            packet.fill((-1).toByte(), pos)
            out.write(packet)
        }

        private fun header(pid: Int, first: Boolean, adaptation: Boolean) {
            packet[0] = 0x47
            packet[1] = ((if (first) 0x40 else 0) or (pid shr 8)).toByte()
            packet[2] = pid.toByte()
            packet[3] = ((if (adaptation) 0x30 else 0x10) or (counters[pid]++ and 15)).toByte()
        }

        fun write(out: ByteArrayOutputStream, frame: Frame, offsetUs: Long) {
            val data = frame.bytes
            val video = frame.video
            val pid = if (video) 256 else 257
            val pts = 90000L + offsetUs * 9L / 100
            val nal = if (data.size >= 5 && data[2] == 1.toByte()) 3 else 4
            val addDelimiter = video && (nal >= data.size || (data[nal].toInt() and 31) != 9)
            val prefix = ByteArrayOutputStream(24)
            prefix.write(0)
            prefix.write(0)
            prefix.write(1)
            prefix.write(if (video) 0xe0 else 0xc0)
            val size = if (video) 0 else 8 + 7 + data.size
            prefix.write(size shr 8)
            prefix.write(size)
            prefix.write(0x84)
            prefix.write(0x80)
            prefix.write(5)
            prefix.write(0x21 or ((pts ushr 29).toInt() and 14))
            prefix.write((pts ushr 22).toInt())
            prefix.write(((pts ushr 14).toInt() and 254) or 1)
            prefix.write((pts ushr 7).toInt())
            prefix.write(((pts shl 1).toInt() and 254) or 1)
            if (addDelimiter) prefix.write(delimiter)
            if (!video) {
                // ADTS, MPEG-4 AAC-LC, 48 kHz stereo, no CRC.
                val length = data.size + 7
                prefix.write(0xff)
                prefix.write(0xf1)
                prefix.write(0x4c)
                prefix.write(0x80 or (length shr 11))
                prefix.write(length shr 3)
                prefix.write((length shl 5) or 31)
                prefix.write(0xfc)
            }
            val preamble = prefix.toByteArray()
            var offset = 0
            while (offset < data.size) {
                val first = offset == 0
                val pcr = first && video
                val prefixSize = if (first) preamble.size else 0
                val available = 184 - prefixSize
                val count = minOf(available - (if (pcr) 8 else 0), data.size - offset)
                val gap = available - count
                header(pid, first, gap > 0)
                var pos = 4
                if (gap > 0) packet[pos++] = (gap - 1).toByte()
                if (gap > 1) {
                    packet[pos++] = (if (pcr) (if (frame.key) 0x50 else 0x10) else 0).toByte()
                    if (pcr) {
                        val clock = pts - 45000
                        for (shift in 25 downTo 1 step 8) packet[pos++] = (clock ushr shift).toByte()
                        packet[pos++] = (((clock and 1).toInt() shl 7) or 0x7e).toByte()
                        packet[pos++] = 0
                    }
                    packet.fill((-1).toByte(), pos, 4 + gap)
                    pos = 4 + gap
                }
                if (first) {
                    preamble.copyInto(packet, pos)
                    pos += preamble.size
                }
                data.copyInto(packet, pos, offset, offset + count)
                out.write(packet)
                offset += count
            }
        }
    }
}

