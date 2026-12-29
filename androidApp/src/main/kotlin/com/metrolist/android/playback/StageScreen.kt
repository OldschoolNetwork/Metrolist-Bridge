package com.metrolist.android.playback

import com.metrolist.shared.ui.player.ListeningStage
import com.metrolist.shared.ui.player.StageTrack
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.media3.common.Player
import com.metrolist.android.ui.theme.MetrolistTheme
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.model.previewThumbnailUrl
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.shared.ui.player.DjMixStatus
import com.metrolist.shared.ui.player.StageLyrics
import com.metrolist.shared.ui.theme.DefaultThemeColor
import com.metrolist.shared.utils.formatDuration
import org.jetbrains.compose.resources.stringResource

/** Render into the encoder's own display, without showing the rest of the phone. */
@Composable
internal fun StageScreen(service: MusicService) {
    androidx.compose.runtime.DisposableEffect(service) {
        StageLyrics.displayUsers++
        onDispose { StageLyrics.displayUsers-- }
    }
    val player = service.player
    val song by player.currentSong.collectAsState()
    val playing by player.isPlaying.collectAsState()
    val queueTitle by service.queueTitle.collectAsState()
    val repeat by service.repeatMode.collectAsState()
    val shuffle by player.shuffleEnabled.collectAsState()
    val incoming = (player as? ExoPlaybackPlayer)?.mixingInto?.collectAsState()?.value
    val vm = StageLyrics.player
    val state = vm?.uiState?.collectAsState()?.value?.takeIf { it.currentSong?.id == song?.id }
    val showLyrics = state?.isLyricsVisible == true
    val seed = state?.dominantColor ?: DefaultThemeColor
    val from = com.metrolist.android.deviceconnect.AndroidDeviceConnect.manager.state.value.localDeviceName
        .removePrefix("♫ ").ifBlank { android.os.Build.MODEL }
    MetrolistTheme(darkTheme = true, themeColor = seed, themeColorFromArtwork = state != null, dynamicColor = false) {
        val next = incoming?.let { SongMetadataState.apply(it) }
        ListeningStage(
            seed, song?.title ?: stringResource(Res.string.app_name), song?.artists?.joinToString { it.name }.orEmpty(),
            state?.currentSong?.displayThumbnail ?: song?.previewThumbnailUrl, state?.isLiked == true,
            queueTitle?.removePrefix("♫ ")?.replace("\n", "  ·  "), playing, showLyrics,
            com.metrolist.shared.ui.player.playbackRouteLabel(null, from),
            next?.let { StageTrack(it.id, it.title, it.artists.joinToString { a -> a.name }, it.previewThumbnailUrl) },
            shuffle, repeat,
            lyrics = { if (vm != null && state != null) StageLyrics.Document(vm, state, Modifier.fillMaxSize()) },
            progress = { if (vm != null && state != null) StageLyrics.Progress(vm, state) else StageClock(player) },
        )
    }
}

@Composable
private fun StageClock(player: AndroidPlaybackPlayer) {
    val position by player.currentPosition.collectAsState()
    val duration by player.duration.collectAsState()
    val tint = MaterialTheme.colorScheme.primary
    Slider(
        (position.toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f,1f), {},
        modifier = Modifier.fillMaxWidth(), enabled = false,
        colors = SliderDefaults.colors(disabledActiveTrackColor = tint, disabledThumbColor = tint),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatDuration(position), color = Color.White, style = MaterialTheme.typography.titleMedium)
        if (DjMixStatus.overlap.value) Text(stringResource(Res.string.bridge_mixing), color = tint, style = MaterialTheme.typography.titleMedium)
        Text(formatDuration(duration), color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

