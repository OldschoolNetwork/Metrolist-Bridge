package com.metrolist.android.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.metrolist.shared.settings.Settings
import android.net.Uri
import android.media.MediaDataSource
import com.metrolist.shared.playback.ffmpeg.HttpRangeInputStream
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.*

internal data class BeatGrid(val periodMs: Double, val phaseMs: Double, val neural: Boolean = false) {
    companion object {
        // A 5 ms onset envelope, normalized autocorrelation and folded peaks.
        fun estimate(energy: DoubleArray, originMs: Double): BeatGrid? {
            if (energy.size < 1200) return null
            val onset = DoubleArray(energy.size) { i ->
                if (i < 4) 0.0 else max(0.0, energy[i] - (energy[i-1] + energy[i-2] + energy[i-3] + energy[i-4]) / 4)
            }
            val total = onset.sumOf { it * it }
            if (total < 1e-8) return null
            fun correlation(lag: Int): Double {
                var score = 0.0
                for (i in lag until onset.size) score += onset[i] * onset[i - lag]
                return score / total
            }
            val peak = (67..160).maxBy { correlation(it) + 0.4 * correlation(2 * it) }
            val center = correlation(peak)
            if (center < 0.27) return null
            val left = correlation(peak - 1)
            val right = correlation(peak + 1)
            val delta = if (2 * center > left + right) (0.5 * (right - left) / (2 * center - left - right)).coerceIn(-0.5, 0.5) else 0.0
            val period = peak + delta
            val phase = DoubleArray(peak)
            onset.forEachIndexed { i, value -> phase[(i % period).roundToInt() % peak] += value }
            val index = phase.indices.maxBy { phase[it] }
            if (phase[index] < 2.0 * phase.average()) return null
            return BeatGrid(5 * period, originMs + index * 5)
        }

        private fun neural(context: Context, audio: ShortArray, size: Int, rate: Int, origin: Double): BeatGrid? {
            if (rate == 0 || size < 6 * rate) return null
            val env = OrtEnvironment.getEnvironment()
            val spect = BeatFeatures.spect(audio, size, rate)
            val model = context.assets.open("musicbridge/small.onnx").use { it.readBytes() }
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                env.createSession(model, options).use { session ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(spect), longArrayOf(1, 1500, 128)).use { tensor ->
                        session.run(mapOf("spect" to tensor)).use { result ->
                            fun scores(name: String) = (result.get(name).get().value as Array<*>)[0] as FloatArray
                            return BeatFeatures.grid(scores("beat"), scores("downbeat"), size * 1000.0 / rate, origin)
                        }
                    }
                }
            }
        }


        // Only feature envelopes and beat grids are cached, never PCM, URLs or headers.
        private val lightweight get() = com.metrolist.android.BuildConfig.BRIDGE_TV_ONLY || Settings.shared.tvLightMix
    private val cache by lazy { LruCache<String, DjScan>(if (lightweight) 4 else 18) }
        private val neuralLock = Mutex()
        private val serial = Mutex()
        suspend fun plan(context: Context, out: PlaybackResource, next: PlaybackResource, end: Long, incomingMs: Long,
                         provisional: (DjPlan,String) -> Unit) = serial.withLock {
            if (end < 16000 || incomingMs < 16000 || end > 3_600_000 || out.isLive || next.isLive ||
                out.hasVideo || next.hasVideo) return@withLock null
            coroutineScope {
                val started = SystemClock.elapsedRealtime()
                CloudMix.failure = ""
                val offline = com.metrolist.android.ui.screens.WaveNetwork.offline.value
                val config = if (lightweight) null else CloudSelection.active()
                val key = "$config|"+out.videoId+"|"+next.videoId+"|"+end+"|"+incomingMs
                val saved = if (config == null) null else CloudMix.cached(context,key)
                val needPcm = config != null && saved == null && !offline
                val tailTask = async(start = if (lightweight) CoroutineStart.LAZY else CoroutineStart.DEFAULT) { readSide(context, out, (end - 60000).coerceAtLeast(0),needPcm) }
                val head = readSide(context, next, 0,needPcm)
                val tail = tailTask.await()
                val elapsed = SystemClock.elapsedRealtime() - started
                Log.i("BridgeMix", "decodedMs=$elapsed tailFrames="+tail.scan.energy.size+" headFrames="+head.scan.energy.size)
                val advice = async {
                    if (Settings.shared.bridgeDjOrder && LyricCues.get(out.videoId,next.videoId) != null) return@async null
                    if (config != null && needPcm && tail.pcm != null && head.pcm != null) {
                        CloudMix.request(context,config,key,AudioClip(tail.pcm,tail.size,tail.rate),AudioClip(head.pcm,head.size,head.rate))
                    } else saved
                }
                if (head.pcm != null || tail.pcm != null) {
                    chooseTransition(tail.scan, head.scan, end, incomingMs)?.let { provisional(it,"onsets") }
                }
                val left = tail.refine(context)
                val right = head.refine(context)
                left.grids.lastOrNull()?.let { LyricCues.rememberTempo(out.videoId, 60000.0/it.periodMs) }
                right.grids.firstOrNull()?.let { LyricCues.rememberTempo(next.videoId, 60000.0/it.periodMs) }
                val lyrical = if (Settings.shared.bridgeDjOrder) LyricCues.get(out.videoId,next.videoId)
                    ?.let { lyricTransition(left, right, end, incomingMs, it) } else null
                val plan = lyrical ?: chooseTransition(left, right, end, incomingMs) ?: energyMix(left, right, end, incomingMs)
                Log.i("BridgeMix","analysisMs="+(SystemClock.elapsedRealtime()-started)+" grids="+left.grids.size+"/"+right.grids.size)
                if (config != null && plan != null) provisional(plan,"grid")
                val suggestion = advice.await()
                if (lyrical != null) return@coroutineScope lyrical
                if (suggestion != null && config == CloudSelection.active()) {
                    val recommended = chooseTransition(left,right,end,incomingMs,suggestion)
                        ?: energyMix(left,right,end,incomingMs,suggestion)
                    if (recommended != null) {
                        Log.i("BridgeMix","cloud plan accepted")
                        return@coroutineScope recommended.copy(cloud=config?.model.orEmpty())
                    }
                }
                plan?.copy(fallback = if (config != null) CloudMix.failure.ifEmpty { if (offline) "OFFLINE" else "INVALID" } else "")
            }
        }

        private class Side(val key: String, val scan: DjScan, val pcm: ShortArray? = null, val size: Int = 0, val rate: Int = 0) {
            suspend fun refine(context: Context): DjScan {
    if (lightweight) {
                cache.put(key, scan)
                return scan
            }
            val raw = pcm ?: return scan
                val result = mutableListOf<BeatGrid>()
                var neuralCount = 0
                for (offset in listOf(0, 30)) {
                    currentCoroutineContext().ensureActive()
                    val n = minOf(30 * rate, size - offset * rate)
                    if (n < 7 * rate) break
                    val time = scan.origin + offset * 1000
                    val detected = try {
                        neuralLock.withLock {
                            neural(context, raw.copyOfRange(offset * rate, offset * rate + n), n, rate, time)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: LinkageError) { Log.i("BridgeMix", "model="+e.javaClass.simpleName); null }
                    catch (e: Exception) { Log.i("BridgeMix", "model="+e.javaClass.simpleName); null }
                    if (detected != null) neuralCount++
                    val grid = detected?.copy(neural = true) ?: scan.grids.firstOrNull { it.phaseMs >= time && it.phaseMs < time+30000 }
                    if (grid != null) result.add(grid)
                }
                Log.i("BridgeMix","neural=$neuralCount bpm="+result.joinToString { (60000/it.periodMs).roundToInt().toString() })
                val refined = DjScan(scan.origin, scan.energy, result, scan.bass, scan.middle, tonalProfile(raw, size, rate), scan.treble)
                cache.put(key, refined)
                return refined
            }
        }

        private suspend fun readSide(context: Context, resource: PlaybackResource, startMs: Long, needPcm: Boolean): Side {
            val key = resource.videoId + "|" + resource.contentLengthBytes + "|" + startMs
            if (!needPcm) cache.get(key)?.let { return Side(key, it) }
            val url = resource.url
            val path = if (url.startsWith("file:")) checkNotNull(Uri.parse(url).path) else url
            val remote = when {
                url.startsWith("file:") || url.startsWith("content:") -> null
                resource.isDirectFile && url.startsWith("https://") && resource.contentLengthBytes != null &&
                    Settings.shared.maxSongCacheSize != 0 -> DjSource(resource)
                else -> error("No seekable audio")
            }
            // On TV keep only the 5 ms energy envelopes unless cloud analysis was explicitly enabled.
        var audio: ShortArray? = null
        var sampleLimit = 0
            var size = 0
            var hz = 0
            val energy = ArrayList<Double>(12000)
            var origin = -1.0
            var sum = 0.0
            var count = 0
            var low = 0.0
            var upper = 0.0
            var bassSum = 0.0
            var midSum = 0.0
            var highSum = 0.0
            val treble = DoubleArray(12000)
            val bass = DoubleArray(12000)
            val middle = DoubleArray(12000)
            try {
                decodePcm(context, path, AudioDownloadControl(), startMs * 1000, remote, fastScan = true) { samples, rate, channels, pts ->
                    if (pts / 1000 < startMs - 60) return@decodePcm true
                    if (origin < 0.0) origin = pts / 1000.0
                    if (hz == 0) {
                        require(rate in 8000..96000)
                        hz = rate
                        sampleLimit = 60 * rate
                    if (needPcm || !lightweight) audio = ShortArray(sampleLimit)
                    }
                    val pcm = samples.asShortBuffer()
                    require(channels in 1..2 && hz == rate)
                    val bassCoeff = 1.0 - exp(-2 * PI * 155 / rate)
                    val midCoeff = 1.0 - exp(-2 * PI * 3000 / rate)
                    while (pcm.remaining() >= channels && size < sampleLimit) {
                        var x = pcm.get().toDouble()
                        if (channels == 2) x = (x + pcm.get()) / 2
                        audio?.set(size, x.toInt().toShort())
                    size++
                        low += (x - low) * bassCoeff
                        upper += (x - upper) * midCoeff
                        bassSum += low * low
                        highSum += (x-upper)*(x-upper)
                        midSum += (upper-low)*(upper-low)
                        sum += 0.65 * low * low + 0.35 * x * x
                        count++
                        if (size.toLong() * 200 >= (energy.size + 1L) * rate) {
                            treble[energy.size] = sqrt(highSum/count)
                            highSum = 0.0
                            bass[energy.size] = sqrt(bassSum/count)
                            middle[energy.size] = sqrt(midSum/count)
                            bassSum = 0.0
                            midSum = 0.0
                            energy.add(sqrt(sum / count))
                            sum = 0.0
                            count = 0
                        }
                    }
                    size < sampleLimit
                }
            } finally { remote?.close() }
            require(hz > 0 && size > 8 * hz)
            val grids = mutableListOf<BeatGrid>()
            val envelope = energy.toDoubleArray()
            for (offset in listOf(0, 30)) {
                currentCoroutineContext().ensureActive()
                val n = minOf(30 * hz, size - offset * hz)
                if (n < 7 * hz) break
                val time = origin + offset * 1000
                estimate(envelope.copyOfRange(offset*200, minOf(envelope.size, (offset+30)*200)), time)?.let(grids::add)
            }
            return Side(key, DjScan(origin, envelope, grids, bass.copyOf(envelope.size), middle.copyOf(envelope.size), treble = treble.copyOf(envelope.size)), audio, size, hz)
        }
    }
}

// Reuse the same HTTP range reader and headers as playback. Bound additional traffic per side.
private class DjSource(resource: PlaybackResource) : MediaDataSource() {
    private val length = checkNotNull(resource.contentLengthBytes)
    private val reader = HttpRangeInputStream(url = resource.url, requestHeaders = resource.headers,
        mediaSize = length, chunkSize = 384 * 1024, initialChunkSize = 384 * 1024,
        startupRequestTimeoutMs = 6000L, requestTimeoutMs = 6000L)
    private var read = 0L
    override fun getSize() = length
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= length || read >= 5 * 1024 * 1024) return -1
        return reader.readAtMediaPosition(position, buffer, offset, size).also { if (it > 0) read += it }
    }
    override fun close() = reader.close()
}

internal data class MixAdvice(val fromEnd: Double, val cue: Double, val overlap: Double, val effect: String = "auto") {
    // Soft constraints keep the final choice on the measured grid.
    fun cost(start: Double, enter: Double, duration: Double): Double =
        (abs(start-fromEnd)+abs(enter-cue)+abs(duration-overlap)*.7)/5500
}

internal data class DjPlan(val start: Long, val finish: Long, val cue: Long, val speed: Float, val period: Double, val swap: Float = .5f,
    val carry: Float = 0f, val balance: Float = 0f, val neural: Boolean = false, val effect: String = "auto",
    val cloud: String = "", val fallback: String = "") {
    val launchAt: Long get() = if (period < 0) start else start - minOf(1600L, (cue / speed).toLong())
}
internal class DjScan(val origin: Double, val energy: DoubleArray, val grids: List<BeatGrid>,
                      val bass: DoubleArray? = null, val middle: DoubleArray? = null, val tones: Array<FloatArray>? = null,
                      val treble: DoubleArray? = null) {
    val grooves by lazy { if (treble == null) emptyMap() else grids.associateWith { Groove(this, it) } }
    private class Band(data: DoubleArray) {
        private val sum = DoubleArray(data.size + 1)
        private val scale = data.sortedArray()[data.size * 9 / 10].coerceAtLeast(1.0)
        init { data.indices.forEach { sum[it+1] = sum[it] + data[it] } }
        fun level(position: Double, duration: Double): Double {
            val lo = (position / 5).roundToInt().coerceIn(0, sum.lastIndex)
            val hi = (lo + (duration / 5).roundToInt()).coerceAtMost(sum.lastIndex)
            return if (hi <= lo) 0.0 else (sum[hi]-sum[lo])/(hi-lo)/scale
        }
    }
    private val lows = bass?.let(::Band)
    private val mids = middle?.let(::Band)
    fun low(t: Double, n: Double) = lows?.level(t-origin,n) ?: 0.0
    fun mid(t: Double, n: Double) = mids?.level(t-origin,n) ?: 0.0
    fun boundary(t: Double, bar: Double): Double {
        if (t < origin + bar * .9 || t + bar > origin + energy.size*5) return 0.0
        val n = minOf(2*bar, t-origin, origin + energy.size*5 - t)
        return (abs(low(t-n,n)-low(t,n)) + abs(mid(t-n,n)-mid(t,n))).coerceAtMost(1.0)
    }

    private val reference = energy.sortedArray().let { max(1.0, it[it.size * 9 / 10]) }
    // Prefix sums keep the per-bar search independent of the size of each window.
    private val integral = DoubleArray(energy.size + 1).also { sum ->
        for (i in energy.indices) sum[i + 1] = sum[i] + energy[i]
    }
    fun strength(ms: Double, length: Double): Double {
        val first = ((ms - origin) / 5).roundToInt().coerceIn(0, energy.size)
        val stop = (first + (length / 5).roundToInt()).coerceAtMost(energy.size)
        if (stop <= first) return 0.0
        return ((integral[stop] - integral[first]) / (stop-first) / reference).coerceAtMost(1.3)
    }
    fun level(ms: Double, n: Double) = strength(ms,n)*reference
    private fun edge(backwards: Boolean): Double {
        var frame = if (backwards) energy.size else 0
        while (frame in 0..energy.size) {
            val at = if (backwards) frame-24 else frame
            if (at < 0 || at + 24 > energy.size || strength(origin + at*5,120.0) >= (if (backwards) .075 else .035)) break
            frame += if (backwards) -5 else 5
        }
        // Refine inside the 120 ms block so a quiet pickup survives and digital
        // silence never counts toward the outgoing bar.
        while (frame in 0..energy.size) {
            val index = if (backwards) frame-1 else frame
            if (index !in energy.indices || energy[index] >= reference*.022) break
            frame += if (backwards) -1 else 1
        }
        return origin + frame*5
    }
    val audibleStart by lazy { edge(false) }
    val audibleEnd by lazy { edge(true) }
    fun tone(ms: Double) = tones?.getOrNull(((ms-origin)/1000).toInt())
}

// Sparse chroma at one-second intervals. Compare the pitches actually sounding near
// the exchange, not a single key label for the entire song. No pitch shifting vocals.
internal fun tonalProfile(pcm: ShortArray, size: Int, rate: Int): Array<FloatArray> {
    val stride = (rate/4000).coerceAtLeast(1)
    val hz = rate.toDouble()/stride
    val coeff = DoubleArray(36) { 2*cos(2*PI*(110*2.0.pow(it/12.0))/hz) }
    val n = (hz*.32).toInt()
    val window = DoubleArray(n) { (.5-.5*cos(2*PI*it/n))/stride }
    val samples = DoubleArray(n)
    return Array(size/rate) { sec ->
        val bands = FloatArray(12)
        for (part in 0..1) {
            var pos = sec*rate + part*rate/2
            for (i in samples.indices) {
                var v = 0.0
                repeat(stride) { v += pcm[pos++].toDouble() }
                samples[i] = v*window[i]
            }
            for (k in coeff.indices) {
                val f = coeff[k]
                var a = 0.0
                var b = 0.0
                for (v in samples) {
                    val next = v + f*a - b
                    b = a
                    a = next
                }
                bands[k%12] += sqrt(max(0.0,a*a+b*b-f*a*b)).toFloat()
            }
        }
        val mean = bands.sum()/12f
        val norm = sqrt(bands.sumOf { ((it-mean)*(it-mean)).toDouble() }).toFloat().coerceAtLeast(mean*.7f+1f)
        for (i in bands.indices) bands[i] = (bands[i]-mean)/norm
        bands
    }
}

private fun harmony(left: FloatArray?, right: FloatArray?): Double {
    if (left == null || right == null) return 0.0
    var match = 0.0
    for (i in left.indices) match += left[i]*(right[i]+.25*(right[(i+7)%12]+right[(i+5)%12]))
    return match
}

internal fun DjPlan.balanced(tail: DjScan, head: DjScan): DjPlan {
    val n = (finish-start).toDouble()
    val a = tail.level(start.toDouble(),n)
    val b = head.level(cue.toDouble(),n*speed)
    if (min(a,b) < 1) return this
    return copy(balance = (.5*ln(a/b)).coerceIn(-.32,.32).toFloat())
}

// Compare phrase boundaries, energy contours and tempo. Avoid removing substantial non-silent outros.
internal fun chooseTransition(tail: DjScan, head: DjScan, end: Long, incomingMs: Long, advice: MixAdvice? = null): DjPlan? {
    var best: DjPlan? = null
    var high = Double.NEGATIVE_INFINITY
    val detailed = tail.bass != null && head.bass != null
    for (outGrid in tail.grids) for (inGrid in head.grids) {
        val leftGroove = tail.grooves[outGrid]
        val rightGroove = head.grooves[inGrid]
        val a = leftGroove?.grid ?: outGrid
        val b = rightGroove?.grid ?: inGrid
        val speed = b.periodMs / a.periodMs
        if (speed !in 0.948..1.052) continue
        if (advice?.effect == "gentle") continue
        val bar = 4 * a.periodMs
        val inBar = 4 * b.periodMs
        val audible = min(end.toDouble(),tail.audibleEnd)
        val finalBar = audible - (audible - a.phaseMs).mod(bar)
        val first = b.phaseMs.mod(inBar)
        // Every downbeat is eligible. Shorten the outgoing tail only for an actual quiet ending.
        var finish = finalBar
        while (end - finish < 60000) {
            if (finish < finalBar && tail.strength(finish, bar) > .09 &&
                (!detailed || finalBar - finish > 3 * bar)) break
            for (bars in (if (detailed) 1 else 2)..(60000 / bar).toInt()) {
                val length = bar * bars
                val start = finish - length
                if (start < tail.origin || start < 10000 || end - start > 60000) break
                if (length > end * .44 || length * speed > incomingMs * .44) break
                if (length < 3500 && !detailed) continue
                val outgoingPulse = leftGroove?.pulse(start,length) ?: .5
                if (outgoingPulse < .18) continue
                val outStart = tail.strength(start, bar)
                val outEnd = tail.strength(finish - bar, bar)
                if (outStart < .12 || tail.strength(start, 250.0) < .05) continue
                for (skip in 0..(60000 / inBar).toInt()) {
                    val cue = first + skip * inBar
                    val arrival = cue + length * speed
                    if (arrival > minOf(60000.0, incomingMs * .55, head.origin + head.energy.size * 5 + 100)) break
                    val incomingPulse = rightGroove?.pulse(cue,length*speed) ?: .5
                    if (incomingPulse < .13 || min(outgoingPulse,incomingPulse) < .30 && abs(speed-1) > .023) continue
                    val inStart = head.strength(cue, inBar)
                    val inEnd = head.strength(arrival - inBar, inBar)
                    if (inEnd < .12 || inStart < .018 || cue + 125 < head.audibleStart) continue
                    var cost = 0.0
                    var clash = 0.0
                    for (i in 0..7) {
                        val x = i / 8.0
                        val left = tail.strength(start + length*x, length/8)
                        val right = head.strength(cue + length*x*speed, length*speed/8)
                        if (detailed) {
                            val both = min(tail.mid(start+length*x,length/8),head.mid(cue+length*x*speed,length*speed/8))
                            clash += max(0.0, both-.44) * (1-abs(2*x-1))
                        }
                        cost += abs(left*(1-x) + right*x - .62) + max(0.0, min(left,right)-.67)
                    }
                    // Avoid dropping a strong intro. Musical phrase length only breaks near ties.
                    val skipped = if (cue > 0) head.strength(0.0, cue) else 0.0
                    var score = outStart - outEnd + inEnd - inStart - cost * .32 - (if (outEnd < .015) .45 else 0.0) - abs(speed-1)*10 -
                        cue / 60000 * (.15 + skipped) + (if (bars % 4 == 0) .04 else 0.0) -
                        abs(a.phaseMs - start - length/2)/120000 - abs(b.phaseMs - cue - length*speed/2)/120000
                    var swap = .5f
                    if (detailed) {
                        // Prefer structural changes and complete phrases. Dense overlapping
                        // mids call for a short hand-off, sparse intros allow long blends.
                        var exchange = Double.NEGATIVE_INFINITY
                        score += .8 * (outgoingPulse + incomingPulse) - 1.2 * abs(outgoingPulse-incomingPulse)
                        for (beat in max(1, (bars*1.25).roundToInt())..(bars*2.75).roundToInt()) {
                            val f = beat/(bars*4.0)
                            val x = start + length*f
                            val y = cue + length*f*speed
                            val before = tail.low(x-bar,bar) - tail.low(x,bar)
                            val after = head.low(y,inBar) - head.low(y-inBar,inBar)
                            val speech = min(tail.mid(x-bar*.35,bar*.7),head.mid(y-inBar*.35,inBar*.7))
                            val ranked = .45*(before+after) - abs(f-.5) - speech*.35 + (if (beat%4==0) .2 else 0.0)
                            if (ranked > exchange) { exchange = ranked; swap = f.toFloat() }
                        }
                        val phrase = when {
                            bars == 16 -> .79
                            bars % 8 == 0 -> .62
                            bars % 4 == 0 -> .34
                            bars % 2 == 0 -> .07
                            else -> .0
                        }
                        val edges = tail.boundary(start,bar) + head.boundary(cue,inBar) +
                            tail.boundary(finish,bar) + head.boundary(arrival,inBar)
                        val cut = (finalBar-finish)/bar
                        score += phrase + edges*.58 + exchange*.7 - clash*min(1.2, bars/10.0) -
                            cut*(.07 + .09*tail.strength(finish,bar)) - max(0, bars-16)*.10
                        if (bars < 4) score -= (4-bars)*.28
                        for (index in 1..3) {
                            val fraction = .14 + index*.18
                            score += .22*harmony(tail.tone(start+length*fraction),head.tone(cue+length*speed*fraction))
                        }
                        if (a.neural && b.neural) score += .22
                    }
                    if (advice != null) score -= advice.cost(end-start,cue,length)
                    if (score > high) {
                        high = score
                        best = DjPlan(start.roundToLong(), finish.roundToLong(), cue.roundToLong(), speed.toFloat(), a.periodMs, swap,
                            neural = a.neural && b.neural).perform(leftGroove,rightGroove,advice)
                    }
                }
            }
            finish -= bar
        }
    }
    // With incompatible grids the envelope planner uses a progressive EQ hand-off.
    return best?.balanced(tail,head)
}

// A lyric answer should follow the last phrase, not play over its first word.
// Search for a short breath after the line begins, and cue the answer on the other side.
internal fun lyricTransition(a: DjScan, b: DjScan, end: Long, duration: Long, lines: Pair<Long, Long>): DjPlan? {
    val (last, first) = lines
    if (last < maxOf(end-23000L, end*2/3) || first !in 0L..minOf(30000L,duration/4)) return null
    val limit = minOf(last+7500,a.audibleEnd.toLong(),end)
    if (last+850 > limit || b.strength(first.toDouble(),800.0) < .09) return null
    val point = (last+850..limit step 25).minByOrNull { t ->
        a.mid(t-90.0,210.0)*1.4 + a.strength(t-100.0,200.0) + abs(t-last-3150)/6400.0
    } ?: return null
    val fade = if (a.strength(point-90.0,175.0)<.35) 430L else 720L
    val lead = minOf(fade*3/4,first)
    val finish = min(limit,point + fade-lead)
    val start = finish-fade
    if (start < a.origin || a.strength(start.toDouble(),fade.toDouble()) < .055 || first + fade > duration) return null
    return DjPlan(start,finish,first-lead,1f,0.0,effect="gentle").balanced(a,b)
}

private val highlights = java.util.concurrent.ConcurrentHashMap<String,Long>()

internal suspend fun wrappedHighlight(context: Context, path: String): Long = withContext(Dispatchers.IO) {
    highlights[path]?.let { return@withContext it }
    val levels = mutableListOf<Double>()
    var count = 0
    var sum = 0.0
    var duration = 0L
    try {
        val meta = android.media.MediaMetadataRetriever()
        try {
            meta.setDataSource(path)
            duration = meta.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        } finally { meta.release() }
        if (duration < 30000) return@withContext 0L
        // Sample central passages. Ignore isolated peaks and prefer sustained contrast over the previous phrase.
        val start = (duration / 6).coerceAtMost(45000L)
        val stop = minOf(duration * 4 / 5, start + 165000L)
        var origin = -1L
        withTimeoutOrNull(4000) {
            decodePcm(context, path, AudioDownloadControl(), start * 1000) { samples, rate, channels, pts ->
                if (origin < 0) origin = pts/1000
                val pcm = samples.asShortBuffer()
                while (pcm.remaining() >= channels) {
                    val x = pcm.get().toDouble()
                    repeat(channels - 1) { pcm.get() }
                    sum += x*x
                    if (++count == rate) {
                        levels.add(ln1p(sum / rate))
                        sum = 0.0
                        count = 0
                    }
                }
                pts / 1000 < stop
            }
        }
        val best = (4..levels.size-12).maxByOrNull { i ->
            val part = levels.subList(i,i+12)
            part.average() + 0.35 * part.min() - 0.25 * levels.subList(i-4,i).average()
        }
        val position = (if (best != null) origin + best*1000 - 450 else duration / 3)
            .coerceIn(0L,(duration-25000L).coerceAtLeast(0L))
        if (highlights.size >= 50) highlights.clear()
        highlights[path] = position
        position
    } catch (e: CancellationException) { throw e } catch (_: Exception) { duration / 3 }
}
