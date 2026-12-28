package com.metrolist.android.playback

import android.content.Context
import android.icu.util.ULocale
import android.media.AudioAttributes
import android.os.Bundle
import android.os.LocaleList
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isLive
import com.metrolist.shared.playback.playbackCrossfadeDurationMs
import com.metrolist.shared.playback.songsShareAlbum
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.SongMetadataState
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One announcement per outgoing playback instance. All player access stays on its main looper. */
internal class DjVoice(
    context: Context,
    private val scope: CoroutineScope,
    private val player: ExoPlaybackPlayer,
    private val repeatMode: StateFlow<Int>,
    private val hasMore: () -> Boolean,
    private val stopAtEnd: () -> Boolean,
) {
    private val app = context.applicationContext
    private var announced = 0L
    private var sequence = 0L
    private data class Cue(val instance: Long, val key: Long, val next: SongItem)

    fun start(): Job = scope.launch(Dispatchers.Main.immediate) {
        snapshotFlow { Settings.shared.bridgeDjVoice }.collectLatest { enabled ->
            if (!enabled) return@collectLatest
            val initialized = CompletableDeferred<Boolean>()
            val tts = runCatching {
                TextToSpeech(app) { initialized.complete(it == TextToSpeech.SUCCESS) }
            }.getOrNull() ?: return@collectLatest
            try {
                if (withTimeoutOrNull(8000L) { initialized.await() } != true) return@collectLatest
                // Use the media route, but distinguish speech from another app starting music.
                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                if (tts.setAudioAttributes(attributes) != TextToSpeech.SUCCESS) return@collectLatest
                val installed = withContext(Dispatchers.IO) {
                    tts.voices.orEmpty().filter {
                        !it.isNetworkConnectionRequired &&
                            it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
                    }
                }
                if (installed.isEmpty()) return@collectLatest
                observe(tts, installed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A missing or shutting-down engine must never interrupt the music service.
            } finally {
                runCatching { tts.stop() }
                runCatching { tts.shutdown() }
                restore()
            }
        }
    }

    private fun cue(): Cue? {
        val queue = player.queueState.value
        val mode = repeatMode.value
        val instance = player.currentPlaybackInstanceId
        if (instance <= 0L || !player.isPlaying.value || !player.supportsDjVoice ||
            mode == Player.REPEAT_MODE_ONE || stopAtEnd() || player.volume.value <= 0f
        ) return null
        val current = player.currentSong.value ?: return null
        if (current.isLive || current.podcastId != null || queue.entries.getOrNull(queue.currentIndex)?.song?.id != current.id) return null
        val index = nextQueuedIndex(queue.entries.size, queue.currentIndex, mode, hasMore()) ?: return null
        val entry = queue.entries[index]
        if (entry.song.id == current.id || entry.song.isLive || entry.song.isUnavailable || entry.song.podcastId != null) return null
        return Cue(instance, entry.key, entry.song)
    }

    private suspend fun observe(tts: TextToSpeech, installed: List<Voice>) {
        combine(
            player.isPlaying,
            player.currentSong,
            player.queueState,
            repeatMode,
            player.currentPosition,
        ) { _, _, _, _, _ -> cue() }
            .distinctUntilChanged()
            .collectLatest { target ->
                if (target == null || target.instance == announced) return@collectLatest
                val song = SongMetadataState.apply(target.next)
                val words = announcement(song)
                if (words.isBlank()) return@collectLatest
                val lead = (1900L + 78L * words.length).coerceIn(3400L, 7400L)
                while (currentCoroutineContext().isActive && cue() == target) {
                    val remaining = timeToChange(song)
                    if (remaining != null && remaining <= lead) {
                        // Skip a last-second seek instead of reading stale metadata across a cut.
                        if (remaining < 1900L) return@collectLatest
                        announced = target.instance
                        val voice = selectVoice(words, installed) ?: return@collectLatest
                        if (tts.setVoice(voice) != TextToSpeech.SUCCESS) return@collectLatest
                        if (tts.voice?.isNetworkConnectionRequired != false || cue() != target) return@collectLatest
                        speak(tts, target, words)
                        return@collectLatest
                    }
                    delay(if (remaining == null) 800L else (remaining - lead).coerceIn(80L, 1500L))
                }
            }
    }

    private fun timeToChange(next: SongItem): Long? {
        val duration = player.duration.value.takeIf { it > 0L } ?: return null
        val settings = Settings.shared
        val plan = if (settings.crossfadeEnabled && settings.bridgeDjFade) player.djVoicePlan else null
        val boundary = if (plan != null) {
            plan.start + ((plan.finish - plan.start) * plan.swap).toLong()
        } else {
            val overlap = playbackCrossfadeDurationMs(
                settings.crossfadeEnabled && !settings.bridgeDjFade,
                settings.crossfadeGapless,
                songsShareAlbum(player.currentSong.value, next),
                (settings.crossfadeDuration * 1000).toLong(),
                duration,
                next.duration?.times(1000L) ?: duration,
            )
            duration - overlap / 2L
        }
        return ((boundary - player.getRealtimePositionMs()) / player.playbackSpeed.value.coerceAtLeast(.1f)).toLong()
    }

    private suspend fun speak(tts: TextToSpeech, target: Cue, words: String) = coroutineScope {
        val id = "dj-" + ++sequence
        val done = CompletableDeferred<Unit>()
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(Unit) }
            @Deprecated("Legacy TTS callback")
            override fun onError(utteranceId: String?) = onDone(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = onDone(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = onDone(utteranceId)
        }
        if (tts.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) return@coroutineScope
        val anchor = player.getRealtimePositionMs()
        val guard = launch {
            var previous = anchor
            while (isActive) {
                delay(80L)
                val position = player.getRealtimePositionMs()
                if (cue() != target || position - previous !in -300L..1600L || !Settings.shared.bridgeDjVoice) {
                    done.complete(Unit)
                    break
                }
                previous = position
            }
        }
        try {
            ramp(.29f, 210L)
            if (!done.isCompleted && cue() == target) {
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, player.volume.value.coerceIn(0f, 1f)) }
                if (tts.speak(words, TextToSpeech.QUEUE_FLUSH, params, id) == TextToSpeech.SUCCESS) {
                    withTimeoutOrNull(8200L) { done.await() }
                }
            }
        } finally {
            guard.cancel()
            runCatching { tts.stop() }
            try {
                if (isActive && player.isPlaying.value) ramp(1f, 540L)
            } finally {
                restore()
            }
        }
    }

    private suspend fun ramp(to: Float, duration: Long) {
        val from = player.djVoiceGain
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val x = ((SystemClock.elapsedRealtime() - start).toFloat() / duration).coerceIn(0f, 1f)
            player.djVoiceGain = from + (to - from) * x * x * (3f - 2f * x)
            if (x >= 1f) return
            delay(16L)
        }
    }

    private fun restore() {
        if (scope.isActive && player.djVoiceGain != 1f) player.djVoiceGain = 1f
    }

    private fun announcement(song: SongItem): String {
        val artist = song.artists.take(2).joinToString(", ") { it.name.trim() }.take(54)
        val title = song.title.replace(Regex("""\s*[\[(](?:official |lyric )?(?:music )?(?:audio|video|lyrics|visualizer)[\])]""", RegexOption.IGNORE_CASE), "")
            .trim().take(80)
        return if (artist.isBlank() || title.contains(artist, ignoreCase = true)) title else "$title. $artist"
    }

    private fun selectVoice(words: String, installed: List<Voice>): Voice? {
        val preferredLanguages = LocaleList.getDefault()
        val script = words.filter(Char::isLetter).groupingBy { Character.UnicodeScript.of(it.code) }
            .eachCount().maxByOrNull { it.value }?.key
        fun matches(locale: Locale): Boolean {
            val code = ULocale.addLikelySubtags(ULocale.forLocale(locale)).script
            return when (script) {
                Character.UnicodeScript.HAN -> code in listOf("Hans", "Hant", "Jpan", "Kore")
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> code == "Jpan"
                Character.UnicodeScript.HANGUL -> code == "Kore"
                else -> script == null || runCatching { Character.UnicodeScript.forName(code) == script }.getOrDefault(false)
            }
        }
        return installed.filter { matches(it.locale) }.maxByOrNull {
            val preferred = (0 until preferredLanguages.size()).firstOrNull { index ->
                preferredLanguages[index].language == it.locale.language
            }
            val rank = if (preferred == null) 0 else (preferredLanguages.size() - preferred) * 2 +
                if (preferredLanguages[preferred] == it.locale) 1 else 0
            rank * 10000 + it.quality - it.latency / 10
        }
    }
}


