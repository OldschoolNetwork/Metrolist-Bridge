package com.metrolist.android.playback

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.metrolist.android.ui.theme.MetrolistTheme
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.previewThumbnailUrl
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.shared.ui.components.images.AsyncImage
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.player.DjMixStatus
import com.metrolist.shared.ui.player.StageLyrics
import com.metrolist.shared.ui.theme.DefaultThemeColor
import com.metrolist.shared.utils.formatDuration
import com.metrolist.shared.utils.highResolutionArtworkUrl
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.sin

/** Render into the encoder's own display, without showing the rest of the phone. */
@Composable
internal fun StageScreen(service: MusicService) {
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
    MetrolistTheme(darkTheme = true, themeColor = seed, themeColorFromArtwork = state != null, dynamicColor = false) {
        val highlight by animateColorAsState(seed, tween(850), label = "cover colour")
        val palette = MaterialTheme.colorScheme
        val textColor = Color.White
        val type = MaterialTheme.typography
        val wave = queueTitle?.takeIf { it.startsWith("♫ ") }?.removePrefix("♫ ")?.replace("\n", "  ·  ")
        val title = song?.title ?: stringResource(Res.string.app_name)
        val artist = song?.artists?.joinToString { it.name }.orEmpty()
        val cover = state?.currentSong?.displayThumbnail ?: song?.previewThumbnailUrl
        val movement by animateFloatAsState(
            if (showLyrics) 1f else 0f, tween(620, easing = FastOutSlowInEasing), label = "stage layout"
        )

        Box(
            Modifier.fillMaxSize().background(Color(0xff0d0d14)).drawBehind {
                val wash = lerp(highlight, palette.primary, .24f)
                drawRect(Brush.linearGradient(
                    listOf(wash.copy(alpha = .30f), palette.surface.copy(alpha = .90f), Color(0xff0d0d14))
                ))
                drawRect(Brush.radialGradient(
                    listOf(wash.copy(alpha = .52f), Color.Transparent),
                    center = Offset(size.width * .21f, size.height * .52f),
                    radius = size.height * .88f,
                ))
            }.padding(horizontal = 68.dp, vertical = 38.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(painterResource(Res.drawable.logo), null, Modifier.size(38.dp))
                Text(stringResource(Res.string.app_name), color = textColor, style = type.headlineSmall, fontWeight = FontWeight.Bold)
                val localName = com.metrolist.android.deviceconnect.AndroidDeviceConnect.manager.state.value.localDeviceName
                    .removePrefix("♫ ").ifBlank { android.os.Build.MODEL }
                Text(
                    com.metrolist.shared.ui.player.playbackRouteLabel(null, localName).orEmpty(),
                    Modifier.weight(1f), color = textColor.copy(alpha = .82f), style = type.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!wave.isNullOrBlank()) {
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.width(1.dp).height(20.dp).background(Color.White.copy(alpha = .25f)))
                    Pulse(playing, palette.primary)
                    Text(wave, Modifier.weight(1f), color = textColor, style = type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (shuffle) Status(MetrolistIcons.Filled.Shuffle, stringResource(Res.string.shuffle))
                if (repeat == Player.REPEAT_MODE_ONE) {
                    Status(MetrolistIcons.Filled.RepeatOne, stringResource(Res.string.repeat_mode_one))
                } else if (repeat == Player.REPEAT_MODE_ALL) {
                    Status(MetrolistIcons.Filled.Repeat, stringResource(Res.string.repeat_mode_all))
                }
                Icon(MetrolistIcons.Filled.Cast, null, tint = palette.primary, modifier = Modifier.size(26.dp))
            }

            BoxWithConstraints(Modifier.padding(top = 66.dp).fillMaxSize()) {
                val side = minOf(maxHeight * .79f, maxWidth * .413f)
                val small = minOf(maxHeight * .57f, maxWidth * .31f)
                val size = side + (small-side)*movement
                val column = maxWidth * .35f
                val left = side + 76.dp
                val rest = maxWidth-left
                val boxLeft = 20.dp + ((column-small)/2 - 20.dp)*movement
                val boxTop = (maxHeight-side)/2 * (1f-movement) + 6.dp*movement
                val shape = RoundedCornerShape((28 + 12*movement).dp)
                Box(
                    Modifier.offset(x = boxLeft, y = boxTop).size(size).shadow(20.dp, shape)
                        .background(palette.surfaceContainerHigh, shape)
                        .border(1.dp, Color.White.copy(alpha = .12f), shape).clip(shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Crossfade(cover, modifier = Modifier.fillMaxSize(), animationSpec = tween(600), label = "stage cover") { url ->
                        if (url != null) {
                            AsyncImage(
                                url = remember(url) { highResolutionArtworkUrl(url) },
                                previewUrl = url,
                                modifier = Modifier.fillMaxSize(),
                                error = painterResource(Res.drawable.logo),
                            )
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Image(painterResource(Res.drawable.logo), null, Modifier.fillMaxSize(.37f))
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showLyrics,
                    modifier = Modifier.fillMaxHeight().width(maxWidth-column-56.dp).align(Alignment.CenterEnd),
                    enter = fadeIn(tween(440, 170)) + slideInHorizontally(tween(590)) { it/6 },
                    exit = fadeOut(tween(180)) + slideOutHorizontally(tween(300)) { it/7 },
                ) {
                    if (vm != null && state != null) {
                        val fade by animateFloatAsState(if (incoming != null) 1f else 0f, tween(320), label = "lyrics fade")
                        Box(
                            Modifier.fillMaxSize().graphicsLayer {
                                compositingStrategy = if (fade > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                            }.drawWithContent {
                                drawContent()
                                if (fade > 0f) {
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            colors = listOf(Color.Black, Color.Black.copy(alpha = 1f - fade)),
                                            startY = this.size.height - 188.dp.toPx(),
                                            endY = this.size.height - 104.dp.toPx(),
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            },
                        ) {
                            StageLyrics.Document(vm, state, Modifier.fillMaxSize())
                        }
                    }
                }

                // Keep one progress clock and the same slider alive while the sleeve moves.
                val infoWidth = rest + (column-rest)*movement
                val infoX = left * (1f-movement)
                val infoY = maxHeight*.135f * (1f-movement) + (small + 24.dp)*movement
                Column(
                    Modifier.offset(x = infoX, y = infoY).width(infoWidth),
                    horizontalAlignment = if (showLyrics) Alignment.CenterHorizontally else Alignment.Start,
                ) {
                    if (!showLyrics) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Pulse(playing, palette.primary)
                            Text(
                                stringResource(if (playing) Res.string.now_playing else Res.string.queue_current_paused),
                                style = type.titleMedium, color = palette.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(18.dp))
                    }
                    AnimatedContent(
                        targetState = Triple(title, artist, state?.isLiked == true),
                        contentKey = { it.first to it.second },
                        label = "stage credits",
                    ) { (name, byline, liked) ->
                        Column(horizontalAlignment = if (showLyrics) Alignment.CenterHorizontally else Alignment.Start) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    name, modifier = Modifier.weight(1f, fill = false),
                                    style = if (showLyrics) type.headlineSmall else type.displayMedium,
                                    fontWeight = FontWeight.Bold, color = textColor,
                                    maxLines = if (showLyrics) 1 else 2, overflow = TextOverflow.Ellipsis,
                                )
                                if (liked) {
                                    Icon(MetrolistIcons.Filled.Favorite, null, Modifier.size(if (showLyrics) 24.dp else 36.dp), tint = palette.primary)
                                }
                            }
                            Spacer(Modifier.height(if (showLyrics) 4.dp else 10.dp))
                            Text(byline, style = if (showLyrics) type.titleMedium else type.headlineSmall,
                                color = textColor.copy(alpha = .78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(if (showLyrics) 16.dp else 28.dp))
                    if (vm != null && state != null) {
                        StageLyrics.Progress(vm,state)
                    } else {
                        StageClock(player)
                    }
                }
                StageNext(
                    incoming,
                    Modifier.align(Alignment.BottomEnd).width(if (showLyrics) maxWidth - column - 56.dp else rest),
                )
            }
        }
    }
}

@Composable
private fun Status(icon: ImageVector, title: String) {
    Surface(color = Color.White.copy(alpha = .11f), shape = CircleShape) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun Pulse(playing: Boolean, tint: Color) {
    val phase = rememberInfiniteTransition(label = "radio").animateFloat(
        initialValue = 0f, targetValue = 6.28f, animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "pulse"
    )
    Canvas(Modifier.size(28.dp,24.dp)) {
        val w = size.width/10
        for (i in 0..4) {
            val h = size.height * if (playing) .63f + .32f*sin(i*1.8f + phase.value) else .3f
            drawRoundRect(tint, Offset(i*2*w, (size.height-h)*.5f), Size(w,h), CornerRadius(w,w))
        }
    }
}

@Composable
private fun StageNext(incoming: SongItem?, modifier: Modifier) {
    AnimatedContent(
        targetState = incoming,
        contentKey = { it?.id },
        contentAlignment = Alignment.BottomEnd,
        modifier = modifier,
        transitionSpec = {
            val enter = fadeIn(tween(300)) + slideInVertically(tween(380)) { it / 2 }
            val exit = fadeOut(tween(220)) + slideOutVertically(tween(260)) { it / 3 }
            (enter togetherWith exit) using null
        },
        label = "stage up next",
    ) { song ->
        if (song == null) return@AnimatedContent
        val next = SongMetadataState.apply(song)
        val palette = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(24.dp)
        Row(
            Modifier.fillMaxWidth().background(palette.surfaceContainerHigh, shape)
                .border(1.dp, palette.primary.copy(alpha = .25f), shape).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            AsyncImage(
                next.previewThumbnailUrl, Modifier.size(76.dp).clip(RoundedCornerShape(14.dp)),
                error = painterResource(Res.drawable.logo),
            )
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.up_next), color = palette.primary, style = MaterialTheme.typography.labelLarge)
                Text(next.title, color = Color.White, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(next.artists.joinToString { it.name }, color = Color.White.copy(alpha = .76f),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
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

