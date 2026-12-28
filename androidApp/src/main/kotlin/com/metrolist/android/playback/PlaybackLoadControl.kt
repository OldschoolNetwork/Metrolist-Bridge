package com.metrolist.android.playback

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator

internal fun playbackTargetBufferBytes(hasVideo: Boolean): Int =
    if (hasVideo) {
        DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE_FOR_LOCAL_PLAYBACK + DefaultLoadControl.DEFAULT_AUDIO_BUFFER_SIZE
    } else {
        2 * 1024 * 1024
    }

internal fun createPlaybackLoadControl(bufferForPlaybackMs: Int = 2_000, tv: Boolean = false): DefaultLoadControl =
    PlaybackLoadControl(bufferForPlaybackMs, tv)

private class PlaybackLoadControl(
    bufferForPlaybackMs: Int,
    private val tv: Boolean,
) : DefaultLoadControl(
        DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        if (tv) 6_000 else 10_000,
        if (tv) 6_000 else 10_000,
        if (tv) 12_000 else 20_000,
        if (tv) 12_000 else 20_000,
        bufferForPlaybackMs,
        bufferForPlaybackMs,
        5_000,
        5_000,
        C.LENGTH_UNSET,
        false,
        false,
        0,
        false,
        emptyMap(),
    ) {
    private var audioOnly = false
    private var usesAudioBursts = false
    private var loadingAudioBurst = false

    override fun onPrepared(playerId: PlayerId) {
        audioOnly = false
        usesAudioBursts = false
        loadingAudioBurst = false
        super.onPrepared(playerId)
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>,
    ) {
        val windowIndex = parameters.timeline.getPeriodByUid(parameters.mediaPeriodId.periodUid, Timeline.Period()).windowIndex
        val scheme =
            parameters.timeline
                .getWindow(windowIndex, Timeline.Window())
                .mediaItem.localConfiguration
                ?.uri
                ?.scheme
        audioOnly =
            trackSelections.any { it?.trackGroup?.type == C.TRACK_TYPE_AUDIO } &&
                trackSelections.none { it?.trackGroup?.type == C.TRACK_TYPE_VIDEO }
        usesAudioBursts = audioOnly && scheme in listOf("http", "https")
        loadingAudioBurst = false
        super.onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        // The same Wi-Fi link supplies the track and sends the TV video. Keep
        // enough audio ahead for radio power-saving and transient HLS traffic.
        if (tv) return super.shouldContinueLoading(parameters)
        if (audioOnly && StageAudio.active) {
            val capReached = getAllocator(parameters.playerId).totalBytesAllocated >= 4 * 1024 * 1024
            val refillUntilUs = if (loadingAudioBurst) 90_000_000L else 55_000_000L
            loadingAudioBurst = !capReached && parameters.bufferedDurationUs < refillUntilUs
            return loadingAudioBurst
        }
        if (!usesAudioBursts) return super.shouldContinueLoading(parameters)
        val byteBudgetReached = getAllocator(parameters.playerId).totalBytesAllocated >= playbackTargetBufferBytes(false)
        val refillDurationUs =
            Util
                .getMediaDurationForPlayoutDuration(20_000_000L, parameters.playbackSpeed.coerceAtLeast(1f))
                .coerceAtMost(90_000_000L)
        loadingAudioBurst =
            when {
                byteBudgetReached || parameters.bufferedDurationUs >= 90_000_000L -> false
                parameters.bufferedDurationUs < refillDurationUs -> true
                else -> loadingAudioBurst
            }
        return loadingAudioBurst
    }

    override fun calculateTargetBufferBytes(
        parameters: LoadControl.Parameters,
        trackSelectionArray: Array<out ExoTrackSelection?>,
    ): Int {
        val video = trackSelectionArray.any { it?.trackGroup?.type == C.TRACK_TYPE_VIDEO }
        return if (tv) (if (video) 12 else 1) * 1024 * 1024 else playbackTargetBufferBytes(video)
    }
}
