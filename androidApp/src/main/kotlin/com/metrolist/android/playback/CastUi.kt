package com.metrolist.android.playback

import android.content.Intent
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import com.metrolist.android.MainActivity
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.shared.deviceconnect.DcSyncState
import com.metrolist.shared.deviceconnect.DcVisuals
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.player.DjMixStatus
import com.metrolist.shared.ui.player.StageLyrics
import com.metrolist.shared.ui.player.TvMixState
import com.metrolist.shared.viewmodels.PlayerViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun DcSyncState.tvReceivingSession(local: String): String? =
    sessionId?.takeIf { audioSinkId == local || (audioSinkId == null && targetId == local && controllerIds.isNotEmpty()) }

private fun PlayerViewModel.visualState(session: String): DcVisuals {
    val prefs = Settings.shared
    val ui = uiState.value
    return DcVisuals(session, ui.currentSong?.id.orEmpty(),
        lyrics = ui.isLyricsVisible.takeIf { prefs.syncCastLyrics },
        translation = prefs.lyricsShowTranslations.takeIf { prefs.syncCastTranslation },
        romanization = prefs.lyricsRomanizationEnabled.takeIf { prefs.syncCastTranslation },
        manual = ui.manualAiTranslationEnabled.takeIf { prefs.syncCastTranslation && ui.lyrics.isNotEmpty() })
}

internal object TvVolume {
    val level = MutableStateFlow<Float?>(null)
    var change: ((Float) -> Unit)? = null
}

internal fun CoroutineScope.watchCastUi(service: MusicService) = launch(Dispatchers.Main.immediate) {
    val manager = AndroidDeviceConnect.manager
    val remote = manager.remote
    val prefs = Settings.shared
    if (prefs.tvMemoryProfile) launch {
        remote.state.map { it.tvReceivingSession(manager.state.value.localDeviceId) }.distinctUntilChanged().collect { id ->
            if (id != null) runCatching {
                Log.i("BridgeScreen", "Requesting player for incoming session")
                service.startActivity(Intent(service, MainActivity::class.java).apply {
                    action = MusicService.ACTION_OPEN_PLAYER
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                })
            }.onFailure { Log.w("BridgeScreen", "Cannot bring player to foreground", it) }
        }
    }
    val incoming = (service.player as? ExoPlaybackPlayer)?.mixingInto ?: MutableStateFlow(null)
    launch {
        incoming.collect {
            val session = remote.state.value
            if (session.sessionId == null || session.targetId == manager.state.value.localDeviceId)
                TvMixState.nextId = it?.id
        }
    }
    remote.state.map { Triple(it.sessionId, it.targetId, it.audioSinkId) }.distinctUntilChanged()
        .collectLatest session@{ (id, target, sink) ->
            TvVolume.level.value = null
            TvVolume.change = null
            TvMixState.incoming = false
            TvMixState.transitionMs = 0
            TvMixState.nextId = if (id == null || target == manager.state.value.localDeviceId) incoming.value?.id else null
            if (id == null || target == null) return@session
            coroutineScope {
            val local = manager.state.value.localDeviceId
            val engine = local == target
            val source = if (sink != null) engine else !engine
            suspend fun send(value: DcVisuals) {
                try { withContext(Dispatchers.IO) { manager.sendVisuals(value) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { Log.w("BridgeScreen", "Display update unavailable") }
            }
            val receiver = (sink ?: target) == local && prefs.tvMemoryProfile
            if (receiver) launch {
                val audio = service.getSystemService(android.media.AudioManager::class.java) ?: return@launch
                val stream = android.media.AudioManager.STREAM_MUSIC
                val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                launch {
                    manager.visuals.filter { it.sessionId == id && !it.levelReport }.collect { msg ->
                        val level = msg.tvLevel?.takeIf { it in 0f..1f } ?: return@collect
                        runCatching { audio.setStreamVolume(stream, (level * max + .5f).toInt(), android.media.AudioManager.FLAG_SHOW_UI) }
                    }
                }
                var last = -1
                while (isActive) {
                    val level = audio.getStreamVolume(stream)
                    if (last != level) {
                        send(DcVisuals(id, "", tvLevel = level.toFloat() / max, levelReport = true))
                        last = level
                    }
                    delay(600)
                }
            } else if ((sink ?: target) != local) launch {
                manager.visuals.filter { it.sessionId == id && it.levelReport }.collect { msg ->
                    TvVolume.change = { value -> launch { send(DcVisuals(id, "", tvLevel = value)) } }
                    TvVolume.level.value = msg.tvLevel
                }
            }
            if (engine) launch {
                combine(incoming, snapshotFlow { DjMixStatus.overlap.value to DjMixStatus.durationMs.value }) { song, mix ->
                    Triple(mix.first, mix.second, song?.id)
                }.collect { (on, duration, nextId) ->
                    send(DcVisuals(id, "", mixing = on || nextId != null, nextId = nextId,
                        durationMs = duration.coerceIn(0L, 60000L).toInt()))
                }
            }
            launch {
                manager.visuals.filter { !engine && it.sessionId == id && it.mixing != null }.collect {
                    TvMixState.transitionMs = it.durationMs
                    TvMixState.incoming = it.mixing == true
                    TvMixState.nextId = it.nextId
                }
            }
            snapshotFlow { StageLyrics.player }.collectLatest player@{ vm ->
                if (vm == null) return@player
                var last = vm.visualState(id)
                var pending: DcVisuals? = null
                fun apply(value: DcVisuals) {
                    val ui = vm.uiState.value
                    if (ui.currentSong?.id != value.songId) return
                    if (prefs.syncCastLyrics) value.lyrics?.let {
                        if (it != ui.isLyricsVisible) vm.setLyricsVisible(it)
                    }
                    if (prefs.syncCastTranslation) {
                        value.translation?.let { if (it != prefs.lyricsShowTranslations) prefs.lyricsShowTranslations = it }
                        value.romanization?.let { if (it != prefs.lyricsRomanizationEnabled) prefs.lyricsRomanizationEnabled = it }
                        value.manual?.let {
                            if (ui.lyrics.isEmpty()) return@let
                            if (it != ui.manualAiTranslationEnabled) vm.setManualLyricsTranslation(it)
                        }
                    }
                    last = vm.visualState(id)
                    pending = if (value.manual == true && ui.lyrics.isEmpty() && prefs.syncCastTranslation)
                        value.copy(lyrics = null, translation = null, romanization = null)
                    else null
                }
                coroutineScope {
                    launch {
                        manager.visuals.filter { it.sessionId == id && it.mixing == null && it.tvLevel == null }.collect { value ->
                            if (value.songId.isEmpty()) {
                                if (source) send(vm.visualState(id))
                            } else {
                                pending = value
                                apply(value)
                            }
                        }
                    }
                    // The TV may mount the player after the initial transfer has already arrived.
                    if (source && last.songId.isNotEmpty()) send(last)
                    if (!source) send(DcVisuals(id, ""))
                    combine(vm.uiState.map { Triple(it.currentSong?.id, it.isLyricsVisible,
                        it.manualAiTranslationEnabled.takeIf { _ -> it.lyrics.isNotEmpty() }) }.distinctUntilChanged(),
                        snapshotFlow { listOf(prefs.lyricsShowTranslations, prefs.lyricsRomanizationEnabled,
                            prefs.syncCastLyrics, prefs.syncCastTranslation) }) { _, _ -> Unit }
                        .collect {
                            pending?.let { value ->
                                if (value.songId == vm.uiState.value.currentSong?.id) {
                                    // Apply the visibility immediately and defer manual translation until lyrics arrive.
                                    if (vm.uiState.value.lyrics.isNotEmpty()) apply(value)
                                    else if (value.lyrics != null && prefs.syncCastLyrics &&
                                        vm.uiState.value.isLyricsVisible != value.lyrics && last.songId != value.songId) {
                                        vm.setLyricsVisible(value.lyrics == true)
                                        last = vm.visualState(id)
                                    }
                                }
                            }
                            val next = vm.visualState(id)
                            if (next.songId.isEmpty() || next == last) return@collect
                            val previous = last
                            last = next
                            if (source || (previous.songId == next.songId &&
                                    (next.lyrics != previous.lyrics || next.translation != previous.translation ||
                                        next.romanization != previous.romanization ||
                                        (previous.manual != null && next.manual != previous.manual)))) send(next)
                        }
                }
            }
            }
        }
}
