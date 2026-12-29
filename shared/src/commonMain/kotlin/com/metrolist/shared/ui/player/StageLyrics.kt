package com.metrolist.shared.ui.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.local
import com.metrolist.shared.generated.resources.lyrics_auto_scroll_btn
import com.metrolist.shared.generated.resources.lyrics_not_found
import com.metrolist.shared.generated.resources.lyrics_provided_by
import com.metrolist.shared.repository.isLocalLyricsProvider
import com.metrolist.shared.ui.components.lyrics.LyricsView
import com.metrolist.shared.viewmodels.PlayerViewModel
import org.jetbrains.compose.resources.stringResource

/** Share the existing lyrics request, timing and translated document with the presentation. */
object StageLyrics {
    var displayUsers by mutableStateOf(0)
    var player by mutableStateOf<PlayerViewModel?>(null)
        private set

    @Composable
    internal fun Bind(viewModel: PlayerViewModel) {
        DisposableEffect(viewModel) {
            player = viewModel
            onDispose {
                if (player === viewModel) player = null
            }
        }
    }

    @Composable
    fun Document(
        viewModel: PlayerViewModel,
        state: PlayerViewModel.PlayerUiState,
        modifier: Modifier = Modifier,
    ) {
        // The phone's sheet can be collapsed while the television still follows the song.
        val song = state.currentSong
        LaunchedEffect(viewModel, song?.id, state.isLyricsVisible) {
            if (song != null && state.isLyricsVisible && state.lyrics.isEmpty() && !state.isLyricsLoading) {
                viewModel.loadLyrics(song)
            }
        }
        val provider = if (isLocalLyricsProvider(state.lyricsProvider)) stringResource(Res.string.local) else state.lyricsProvider
        val credit = provider?.let { stringResource(Res.string.lyrics_provided_by, it) }
        LyricsView(
            noLyricsText = stringResource(Res.string.lyrics_not_found),
            translationProgress = state.lyricsTranslationProgress,
            autoScrollText = stringResource(Res.string.lyrics_auto_scroll_btn),
            lyricsProvidedBy = { credit ?: it },
            lyrics = state.lyrics,
            songwriters = state.lyricsSongwriters,
            agents = state.lyricsAgents,
            provider = provider,
            lyricsMeta = state.lyricsMeta,
            currentPositionFlow = viewModel.currentPosition,
            positionReader = viewModel::currentPositionMs,
            playbackSpeed = viewModel.playbackSpeed.collectWhilePlayerActive().value,
            timingOffsetMs = state.lyricsOffsetMs,
            lyricsRetimed = state.mvLyricsRetimed,
            isPlaying = state.isPlaying,
            onSeek = { _, _ -> },
            isLoading = state.isLyricsLoading,
            textColor = Color.White,
            songId = song?.id,
            modifier = modifier,
            interactive = false,
        )
    }

    @Composable
    fun Progress(viewModel: PlayerViewModel, state: PlayerViewModel.PlayerUiState) {
        // Both audio and video are rendered on the phone and transmitted as one stream.
        // Use the local playback clock, including tempo correction and DJ status.
        PlayerProgressSlider(
            viewModel = viewModel,
            duration = state.duration.takeIf { it > 0 } ?: state.currentSong?.duration ?: 0L,
            isPlaying = state.isPlaying,
            textBackgroundColor = Color.White,
            canSeek = false,
            isCasting = false,
            songId = state.currentSong?.id,
            progressColor = MaterialTheme.colorScheme.primary,
            timerTextStyle = MaterialTheme.typography.titleMedium,
            isLive = state.isLive,
            stageOutput = true,
        )
    }
}
