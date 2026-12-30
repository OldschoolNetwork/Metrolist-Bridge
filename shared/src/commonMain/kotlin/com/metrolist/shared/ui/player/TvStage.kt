package com.metrolist.shared.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.SliderDefaults
import com.metrolist.shared.settings.SliderStyle
import com.metrolist.shared.ui.components.sliders.PlaybackProgressSlider
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.rememberTextMeasurer
import com.metrolist.shared.ui.components.lyrics.words.LyricsAnimationStyle
import com.metrolist.shared.ui.components.lyrics.words.WordLevelLyrics
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.utils.formatDuration
import com.metrolist.shared.viewmodels.PlayerViewModel
import org.jetbrains.compose.resources.stringResource

object TvMixState {
    var nextId by mutableStateOf<String?>(null)
    var incoming by mutableStateOf(false)
    var transitionMs by mutableStateOf(0)
}

@Composable
fun Modifier.stageWash(seed: Color): Modifier {
    val duration = (TvMixState.transitionMs.takeIf { it > 0 } ?: DjMixStatus.durationMs.value.toInt().takeIf { it > 0 }
        ?: if (Settings.shared.crossfadeEnabled) (1000 * Settings.shared.crossfadeDuration).toInt() else 900).coerceIn(450, 18000)
    val tint = animateColorAsState(seed, tween(duration), label = "Sleeve")
    return drawBehind {
        val accent = tint.value
        drawRect(Color(0xff0b0c12))
        drawRect(Brush.linearGradient(listOf(accent.copy(alpha = .34f), accent.copy(alpha = .08f), Color.Transparent)))
        drawRect(Brush.radialGradient(listOf(accent.copy(alpha = .54f), Color.Transparent),
            center = Offset(size.width * .21f, size.height * .43f), radius = size.height * .86f))
    }
}

@Composable
internal fun TvTimeline(vm: PlayerViewModel, song: String?, duration: Long, live: Boolean, idle: Boolean) {
    val clock = vm.currentPosition.collectWhilePlayerActive(LocalPlayerPositionActive.current)
    var focused by remember { mutableStateOf(false) }
    var preview by remember(song) { mutableStateOf<Long?>(null) }
    val second by remember(clock, song) { derivedStateOf { (preview ?: clock.value).coerceAtLeast(0L) / 1000L } }
    val enabled = !live && duration > 0 && !idle
    val ink = if (focused) Color.White else Color.White.copy(alpha = .87f)
    Column(Modifier.fillMaxWidth().onFocusChanged {
        focused = it.isFocused
        if (!it.isFocused) preview = null
    }.onPreviewKeyEvent { event ->
        val delta = when (event.key) {
            Key.DirectionLeft -> -1
            Key.DirectionRight -> 1
            else -> return@onPreviewKeyEvent false
        }
        if (!enabled) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) {
            preview = ((preview ?: clock.value) + delta * Settings.shared.seekDurationSeconds.coerceAtLeast(1) * 1000L)
                .coerceIn(0L, duration)
        } else if (event.type == KeyEventType.KeyUp) {
            preview?.let { vm.seekTo(it.toFloat() / duration, duration, song) }
            preview = null
        }
        true
    }.focusable(enabled)) {
        val accent = if (focused) Color.White else MaterialTheme.colorScheme.primary
        val fraction = {
            if (live || duration <= 0) 1f
            else ((preview ?: clock.value).toFloat() / duration).coerceIn(0f, 1f)
        }
        // The parent owns the D-pad gesture. A disabled slider cannot also consume the release.
        PlaybackProgressSlider(
            modifier = Modifier.height(30.dp).drawBehind {
                if (focused) {
                    drawLine(Color.White.copy(.08f), Offset(0f, center.y), Offset(size.width, center.y),
                        18.dp.toPx(), StrokeCap.Round)
                }
            },
            value = remember(song, live) { fraction() },
            valueProvider = fraction,
            onValueChange = {},
            onValueChangeFinished = {},
            enabled = false,
            isPlaying = false,
            showThumb = !live,
            style = SliderStyle.DEFAULT,
            colors = SliderDefaults.colors(
                disabledActiveTrackColor = accent,
                disabledInactiveTrackColor = Color.White.copy(if (focused) .42f else .24f),
                disabledThumbColor = accent,
            ),
        )
        Box(Modifier.fillMaxWidth().height(22.dp), contentAlignment = Alignment.Center) {
            val style = MaterialTheme.typography.labelLarge
            Text(formatDuration(second * 1000L), Modifier.align(Alignment.CenterStart), color = ink, style = style)
            if (DjMixStatus.overlap.value || TvMixState.incoming || TvMixState.nextId != null) MixingLabel(Color.White, MaterialTheme.colorScheme.primary, style)
            Text(if (live) stringResource(Res.string.live) else formatDuration(duration.coerceAtLeast(0L)),
                Modifier.align(Alignment.CenterEnd), color = ink, style = style)
        }
    }
}

// Keep the timed window small. Only the active row needs the word renderer.
internal fun tvLyricIndex(lines: List<com.metrolist.shared.model.LyricsEntry>, time: Long): Int {
    var lo = 0
    var hi = lines.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].time <= time) lo = mid + 1 else hi = mid
    }
    return lo - 1
}

@Composable
internal fun TvLyricWindow(vm: PlayerViewModel, state: PlayerViewModel.PlayerUiState, modifier: Modifier) {
    // Use the same timeline, voice alignment and per-syllable renderer as the phone and Presentation.
    StageLyrics.Document(vm, state, modifier.padding(horizontal = 5.dp))
}

/** A wake-up press must not also activate the previously selected control. */
object TvPlayerActivity {
    var hidden by mutableStateOf(false)
    var interaction by mutableLongStateOf(0L)
        private set
    fun wake(): Boolean {
        val wasHidden = hidden
        hidden = false
        interaction++
        return wasHidden
    }
}
