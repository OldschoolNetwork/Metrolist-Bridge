package com.metrolist.shared.ui.player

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
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.ui.components.images.AsyncImage
import com.metrolist.shared.ui.icons.MetrolistIcons
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.metrolist.shared.ui.theme.DefaultThemeColor
import com.metrolist.shared.utils.formatDuration
import com.metrolist.shared.utils.highResolutionArtworkUrl
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.sin

data class StageTrack(val id: String, val title: String, val artist: String, val cover: String?)

@Composable
fun ListeningStage(
    seed: Color, title: String, artist: String, cover: String?, liked: Boolean,
    source: String?, playing: Boolean, showLyrics: Boolean, route: String?,
    incoming: StageTrack?, shuffle: Boolean, repeat: Int,
    lyrics: @Composable () -> Unit, progress: @Composable () -> Unit,
    idle: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
    controls: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = minOf(constraints.maxWidth / 1184f, constraints.maxHeight / 666f).coerceAtLeast(.5f)
        CompositionLocalProvider(LocalDensity provides Density(scale)) {
        val palette = MaterialTheme.colorScheme
        val textColor = Color.White
        val type = MaterialTheme.typography
        val movement by animateFloatAsState(
            if (showLyrics) 1f else 0f, tween(620, easing = FastOutSlowInEasing), label = "stage layout"
        )

        val stage by animateFloatAsState(
            targetValue = if (idle) 1f else 0f,
            animationSpec = tween(if (idle) 420 else 280, easing = FastOutSlowInEasing),
            label = "TV control deck",
        )
        BoxWithConstraints(
            Modifier.fillMaxSize().stageWash(seed).padding(horizontal = 56.dp, vertical = 28.dp)
        ) {
            val footer = if (controls == null) 0.dp else 132.dp * (1f - stage)
            val headerTravel = maxWidth * .74f
            Box(Modifier.fillMaxWidth().height(78.dp), contentAlignment = Alignment.Center) {
                if (stage > 0f) Row(Modifier.align(Alignment.CenterStart).graphicsLayer {
                    alpha = ((stage - .6f) * 2.5f).coerceIn(0f, 1f)
                }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(painterResource(Res.drawable.logo), null, Modifier.size(36.dp))
                    Text(stringResource(Res.string.app_name), color = textColor, style = type.headlineSmall, fontWeight = FontWeight.Bold)
                }
                if (actions != null && (!idle || stage < 1f)) {
                    Box(Modifier.align(Alignment.CenterEnd).graphicsLayer {
                        alpha = (1f - stage * 3).coerceAtLeast(0f)
                        translationY = -size.height * stage
                    }) { actions() }
                }
                Row(Modifier.align(Alignment.CenterStart).offset(x = headerTravel * stage)
                    .fillMaxWidth(.26f).graphicsLayer { alpha = kotlin.math.abs(stage * 2f - 1f) }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp, if (stage > .5f) Alignment.End else Alignment.Start)) {
                    StageSource(source, playing, Modifier.weight(1f, fill = false))
                    if (stage > .5f && shuffle) Status(MetrolistIcons.Filled.Shuffle, stringResource(Res.string.shuffle))
                    if (stage > .5f && repeat == 1) Status(MetrolistIcons.Filled.RepeatOne, stringResource(Res.string.repeat_mode_one))
                    else if (stage > .5f && repeat == 2) Status(MetrolistIcons.Filled.Repeat, stringResource(Res.string.repeat_mode_all))
                }
                StageNext(incoming.takeIf { controls == null || showLyrics || idle }, Modifier.fillMaxWidth(.44f), route)
            }
            if (controls != null && (!idle || stage < 1f)) {
                Box(Modifier.align(Alignment.BottomCenter).graphicsLayer {
                    translationY = size.height * stage * 1.6f
                    alpha = 1f - stage
                }) { controls() }
            }
            BoxWithConstraints(Modifier.padding(top = 92.dp, bottom = footer).fillMaxSize()) {
                val side = minOf(maxHeight * .79f, maxWidth * .413f)
                val small = minOf(maxHeight * .57f, maxWidth * .31f)
                val size = side + (small-side)*movement
                val column = maxWidth * .35f
                val left = side + 76.dp
                val rest = maxWidth-left
                val boxLeft = 20.dp + ((column-small)/2 - 20.dp)*movement
                val timelineClearance = if (controls == null) 0.dp else 26.dp * stage
                val boxTop = ((maxHeight-side)/2 - timelineClearance) * (1f-movement) + 6.dp*movement
                val shape = RoundedCornerShape((28 + 12*movement).dp)
                Box(
                    Modifier.offset(x = boxLeft, y = boxTop).size(size).shadow(if (com.metrolist.shared.settings.Settings.shared.tvMemoryProfile) 0.dp else 20.dp, shape)
                        .background(palette.surfaceContainerHigh, shape)
                        .border(1.dp, Color.White.copy(alpha = .12f), shape).clip(shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Crossfade(cover, modifier = Modifier.fillMaxSize(), animationSpec = tween(600), label = "stage cover") { url ->
                        if (url != null) {
                            AsyncImage(
                                url = remember(url) { if (com.metrolist.shared.settings.Settings.shared.tvMemoryProfile) url else highResolutionArtworkUrl(url) },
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
                    Box(Modifier.fillMaxSize()) {
                    lyrics()
                    }
                }

                // Keep one progress clock and the same slider alive while the sleeve moves.
                val infoWidth = rest + (column-rest)*movement
                val infoX = left * (1f-movement)
                val infoY = maxHeight*.135f * (1f-movement) + (small + 24.dp)*movement
                Column(
                    Modifier.offset(x = infoX, y = infoY).width(infoWidth),
                    horizontalAlignment = if (movement >= .5f) Alignment.CenterHorizontally else Alignment.Start,
                ) {
                    if (movement < .5f) {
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
                        targetState = Triple(title, artist, liked),
                        contentKey = { it.first to it.second },
                        label = "stage credits",
                    ) { (name, byline, liked) ->
                        Column(horizontalAlignment = if (movement >= .5f) Alignment.CenterHorizontally else Alignment.Start) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    name, modifier = Modifier.weight(1f, fill = false),
                                    style = if (movement >= .5f) type.headlineSmall else type.displayMedium,
                                    fontWeight = FontWeight.Bold, color = textColor,
                                    maxLines = if (movement >= .5f) 1 else 2, overflow = TextOverflow.Ellipsis,
                                )
                                if (liked) {
                                    Icon(MetrolistIcons.Filled.Favorite, null, Modifier.size(if (movement >= .5f) 24.dp else 36.dp), tint = palette.primary)
                                }
                            }
                            Spacer(Modifier.height(if (movement >= .5f) 4.dp else 10.dp))
                            Text(byline, style = if (movement >= .5f) type.titleMedium else type.headlineSmall,
                                color = textColor.copy(alpha = .78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(if (movement >= .5f) 16.dp else 28.dp))
                    if (controls == null) progress()
                    if (controls != null && !showLyrics && !idle && incoming != null) {
                        StageNext(incoming, Modifier.fillMaxWidth(), null)
                    }
                }
            }
            if (controls != null) {
                // Keep the focused seek target mounted while its width and position change.
                val dockWidth = maxWidth * (.413f - .063f * movement)
                Box(Modifier.align(Alignment.BottomStart)
                    .width(maxWidth + (dockWidth - maxWidth) * stage)
                    .offset(y = (-68).dp * (1f - stage))) {
                    progress()
                }
            }
    }
    }
    }
}

@Composable
fun StageSource(source: String?, playing: Boolean, modifier: Modifier = Modifier) {
    if (source.isNullOrBlank()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pulse(playing, MaterialTheme.colorScheme.primary)
        Text(source, Modifier.weight(1f, fill = false), color = Color.White,
            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
private fun StageNext(incoming: StageTrack?, modifier: Modifier, route: String?) {
    AnimatedContent(
        targetState = incoming,
        contentKey = { it?.id },
        contentAlignment = Alignment.Center,
        modifier = modifier,
        transitionSpec = {
            val enter = fadeIn(tween(300)) + slideInVertically(tween(380)) { it / 2 }
            val exit = fadeOut(tween(220)) + slideOutVertically(tween(260)) { it / 3 }
            (enter togetherWith exit) using null
        },
        label = "stage up next",
    ) { song ->
        if (song == null) {
            if (route.isNullOrBlank()) return@AnimatedContent
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(MetrolistIcons.Filled.Cast, null, tint = Color.White, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Text(route,
                    color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            return@AnimatedContent
        }
        val next = song
        val palette = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(24.dp)
        Row(
            Modifier.wrapContentWidth().background(palette.surfaceContainerHigh, shape)
                .border(1.dp, palette.primary.copy(alpha = .25f), shape).padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            AsyncImage(
                next.cover, Modifier.size(58.dp).clip(RoundedCornerShape(14.dp)),
                error = painterResource(Res.drawable.logo),
            )
            Column(Modifier.weight(1f, fill = false)) {
                Text(stringResource(Res.string.up_next), color = palette.primary, style = MaterialTheme.typography.labelLarge)
                Text(next.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(next.artist, color = Color.White.copy(alpha = .76f),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
