package com.metrolist.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.shared.playback.normalizationBoostPcm16
import com.metrolist.shared.youtube.playback.PlaybackResource
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
internal class NormalizationAudioProcessor(
    private val gain: (PlaybackResource?) -> Float,
) : BaseAudioProcessor() {
    var resource: PlaybackResource? = null
        @Synchronized set(value) {
            if (field === value) return
            field = value
            refreshGain()
        }

    @Volatile
    var normalizationGain: Float = 1f
        private set

    @Volatile var transition = 1f
    @Volatile var pcm16 = false
    private var applied = 1f
    val meter = MixMeter()
    @Volatile private var fx: AutoMixFx? = null
    @Volatile private var hz = 0
    @Volatile private var channelCount = 0

    fun mix(plan: DjPlan?, incoming: Boolean) {
        val rate = hz
        val channels = channelCount
        fx = if (plan != null && pcm16 && rate in 8000..192000 && channels in 1..2)
            AutoMixFx(rate, channels, incoming, plan) else null
    }

    val hasMix: Boolean
        get() = pcm16 && fx?.let { it.rate == hz && it.channels == channelCount } == true

    private var streamResource: PlaybackResource? = null

    @Volatile private var streamGain = 1f

    @Synchronized
    fun refreshGain() {
        normalizationGain = gain(resource)
        streamGain = if (streamResource == null || streamResource === resource) normalizationGain else gain(streamResource)
    }

    @Synchronized
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        meter.clear()
        applied = transition
        // The next item's PCM can reach the sink before the playlist transition reaches the app.
        val nextStreamResource =
            streamMetadata.periodUid?.takeUnless { streamMetadata.timeline.isEmpty }?.let { uid ->
                val windowIndex = streamMetadata.timeline.getPeriodByUid(uid, Timeline.Period()).windowIndex
                streamMetadata.timeline
                    .getWindow(windowIndex, Timeline.Window())
                    .mediaItem.localConfiguration
                    ?.tag as? PlaybackResource
            }
        if (streamResource !== nextStreamResource) {
            streamResource = nextStreamResource
            refreshGain()
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Bypass non-PCM16 output instead of failing sink configuration.
        hz = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        pcm16 = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        if (!pcm16) return AudioProcessor.AudioFormat.NOT_SET
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // An empty replaceOutputBuffer() can return the shared EMPTY_BUFFER that is also our input.
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val gain = streamGain
        val target = transition
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val rate = inputAudioFormat.sampleRate
        val mix = fx?.takeIf { it.channels == channels && it.rate == rate }
        if (rate > 0 && mix == null) meter.measure(inputBuffer, channels, rate)
        if (mix == null && target == 1f && applied == 1f && gain == 1f) {
            output.put(inputBuffer)
        } else {
            // Ramp at frame boundaries, independent of the UI refresh rate. Both stereo channels use the same gain.
            val frames = inputBuffer.remaining() / (channels * 2)
            val step = (target - applied) / frames.coerceAtLeast(1)
            mix?.begin(target, frames)
            repeat(frames) {
                mix?.frame()
                applied = (applied + step).coerceIn(0f, 1f)
                repeat(channels) { channel ->
                    val sample = inputBuffer.short
                    val normalized = if (gain <= 1f) sample * gain else normalizationBoostPcm16(sample, gain).toFloat()
                    output.putShort((mix?.sample(normalized, channel) ?: (normalized * applied)).toInt().coerceIn(-32768, 32767).toShort())
                }
            }
            applied = target
            if (inputBuffer.hasRemaining()) output.put(inputBuffer)
        }
        output.flip()
    }
}
