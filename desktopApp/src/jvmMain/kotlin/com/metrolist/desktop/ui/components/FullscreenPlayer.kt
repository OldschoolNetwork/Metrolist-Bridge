@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.desktop.ui.components

import com.metrolist.desktop.state.playback.LyricsState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import kotlinx.coroutines.launch
import com.metrolist.shared.ui.player.ListeningStage
import com.metrolist.shared.ui.theme.ambientGlow
import com.metrolist.shared.ui.player.StageTrack
import com.metrolist.shared.utils.formatDuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.deviceconnect.DesktopDeviceConnect
import com.metrolist.desktop.state.app.UiState
import com.metrolist.desktop.state.playback.DesktopWave
import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.deviceconnect.localDeviceDisplayName
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.bridge_wave
import com.metrolist.shared.generated.resources.desktop_playing_on
import com.metrolist.shared.generated.resources.exit_expanded_mode
import com.metrolist.shared.generated.resources.lock_queue
import com.metrolist.shared.generated.resources.n_song
import com.metrolist.shared.generated.resources.now_playing
import com.metrolist.shared.generated.resources.playback_reconnecting
import com.metrolist.shared.generated.resources.queue
import com.metrolist.shared.generated.resources.recommended
import com.metrolist.shared.generated.resources.removed_from_queue
import com.metrolist.shared.generated.resources.repeat
import com.metrolist.shared.generated.resources.shuffle
import com.metrolist.shared.generated.resources.sleep_timer
import com.metrolist.shared.generated.resources.undo
import com.metrolist.shared.generated.resources.unlock_queue
import com.metrolist.shared.generated.resources.up_next
import com.metrolist.shared.model.RepeatMode
import com.metrolist.shared.model.previewThumbnailUrl
import com.metrolist.shared.settings.PlayerBackgroundStyle
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.ContainedLoadingIndicator
import com.metrolist.shared.ui.components.LiquidBackground
import com.metrolist.shared.ui.components.lyrics.LyricsContrastScrim
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.AdaptiveWidthBreakpoint
import com.metrolist.shared.ui.navigation.widthBreakpoint
import com.metrolist.shared.ui.player.PlayerGradientBackground
import com.metrolist.shared.ui.theme.getGradientColors
import com.metrolist.shared.ui.utils.ArtworkBlurStyle
import com.metrolist.shared.utils.OsUtil
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.milliseconds

@Composable
private fun PlaybackSourceHeader(color: Color, modifier: Modifier = Modifier) {
    val manager = DesktopDeviceConnect.manager
    val devices by manager.state.collectAsState()
    val outputId by remember(manager) {
        manager.remote.state.map { it.targetId }.distinctUntilChanged()
    }.collectAsState(manager.remote.state.value.targetId)
    val castName by remember {
        PlayerState.castManager.state.map { state -> state.device?.name.takeIf { state.isConnected } }.distinctUntilChanged()
    }.collectAsState(PlayerState.castManager.state.value.let { if (it.isConnected) it.device?.name else null })
    val peerName = devices.peers.firstOrNull {
        it.id == outputId && it.id != devices.localDeviceId && it.state == DeviceConnectManager.PeerState.CONNECTED
    }?.name
    val localName = remember(Settings.shared.deviceConnectDeviceName) { localDeviceDisplayName() }
    val output = castName ?: peerName ?: localName
    val session by manager.remote.state.collectAsState()
    val sender = session.controllerIds.firstNotNullOfOrNull { id ->
        devices.peers.firstOrNull { it.id == id }?.name
    }?.takeIf { outputId == devices.localDeviceId }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(if (DesktopWave.active) Res.string.bridge_wave else Res.string.now_playing),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = color,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                if (castName != null) MetrolistIcons.Outlined.Cast else MetrolistIcons.Outlined.Devices,
                contentDescription = null,
                tint = color.copy(alpha = 0.8f),
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = com.metrolist.shared.ui.player.playbackRouteLabel(output, sender).orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = color.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
fun FullscreenPlayerView(
    seedColor: Color,
    toggleFullscreen: () -> Unit,
    onFocus: (() -> Unit)? = null,
    onBackgroundFocusChanged: (Boolean) -> Unit = {},
) {
    val playerBackgroundStyle = Settings.shared.playerBackgroundStyle
    val currentTrack = PlayerState.currentTrack
    val isPlaying = PlayerState.isPlaying
    val fullscreenFocusRequester = remember { FocusRequester() }
    LaunchedEffect(PlayerState.isExpanded) {
        if (PlayerState.isExpanded) fullscreenFocusRequester.requestFocus()
    }

    val colorScheme = MaterialTheme.colorScheme

    fun closeExpandedPlayer() {
        PlayerState.exitExpanded()
    }
    val isSolid = playerBackgroundStyle == PlayerBackgroundStyle.SOLID
    val baseBackgroundColor = if (isSolid) colorScheme.surfaceContainer else Color.Black
    val iconTint =
        when {
            isSolid -> {
                colorScheme.onSurface.copy(alpha = 0.8f)
            }

            playerBackgroundStyle == PlayerBackgroundStyle.LIQUID && colorScheme.surface.luminance() >= 0.5f -> {
                Color.Black.copy(alpha = 0.8f)
            }

            else -> {
                Color.White.copy(alpha = 0.8f)
            }
        }
    val captionInsets =
        when {
            PlayerState.isFullscreen || UiState.isNativeFullscreen -> WindowInsets(0)
            OsUtil.isWindows -> LocalCaptionBarInsets.current.only(WindowInsetsSides.Top)
            !Settings.shared.enableSystemWindowFrame -> WindowInsets(top = 32.dp)
            else -> WindowInsets(0)
        }

    val allowStage = (PlayerState.isFullscreen || UiState.isNativeFullscreen) &&
        currentTrack != null && PlayerState.isExpanded && !UiState.videoFullscreenObscuresPlayer &&
        !UiState.showPersistentPlayerDrawer && !LyricsState.showLyricsOffsetEditor
    var stage by remember(allowStage) { mutableStateOf(false) }
    val activity = remember { kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST) }
    LaunchedEffect(allowStage) {
        if (!allowStage) return@LaunchedEffect
        kotlinx.coroutines.coroutineScope {
            var timer: kotlinx.coroutines.Job? = null
            fun reset() {
                stage = false
                timer?.cancel()
                timer = launch { kotlinx.coroutines.delay(4200); stage = true }
            }
            reset()
            activity.collect { reset() }
        }
    }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(baseBackgroundColor)
                .ambientGlow(
                    if (playerBackgroundStyle == PlayerBackgroundStyle.AMBIENT)
                        com.metrolist.shared.ui.theme.ambientSeed(seedColor, colorScheme.primary)
                    else null,
                )
                .onPreviewKeyEvent {
                    val consume = stage
                    if (allowStage) activity.tryEmit(Unit)
                    consume
                }
                .pointerInput(allowStage) {
                    if (allowStage) awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (stage) event.changes.forEach { it.consume() }
                            activity.tryEmit(Unit)
                        }
                    }
                }
                .focusRequester(fullscreenFocusRequester)
                .onFocusChanged { onBackgroundFocusChanged(it.isFocused) }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
    ) {
        if (stage && currentTrack != null) {
            val song = currentTrack
            val next = if (PlayerState.isCrossfading) PlayerState.queue.peekNext() else null
            val desktop = DesktopDeviceConnect.manager
            val session by desktop.remote.state.collectAsState()
            val devices by desktop.state.collectAsState()
            val output = (session.audioSinkId ?: session.targetId)?.takeIf { it != devices.localDeviceId }
            val controller = session.controllerIds.firstOrNull { it != devices.localDeviceId }
            val cast by PlayerState.castManager.state.collectAsState()
            val target = cast.device?.name?.takeIf { cast.isConnected } ?: devices.peers.firstOrNull { it.id == output }?.name
            val from = devices.peers.firstOrNull { it.id == controller }?.name
            ListeningStage(
                seedColor, song.title, song.artists.joinToString { it.name }, PlayerState.currentArtworkUrl,
                com.metrolist.shared.state.SongLikeState.isLiked(song.id),
                if (DesktopWave.active) stringResource(Res.string.bridge_wave) else song.queueSourceTitle,
                isPlaying, UiState.showLyricsDrawer,
                com.metrolist.shared.ui.player.playbackRouteLabel(target, from),
                next?.let { StageTrack(it.id, it.title, it.artists.joinToString { artist -> artist.name }, it.previewThumbnailUrl) },
                PlayerState.shuffleEnabled, when (PlayerState.repeatMode.name) { "ONE" -> 1; "ALL" -> 2; else -> 0 },
                lyrics = { DesktopLyricsContent(textColor = Color.White) },
                progress = { StageProgress() },
            )
            return@Box
        }
        when (playerBackgroundStyle) {
            PlayerBackgroundStyle.GRADIENT,
            PlayerBackgroundStyle.ANIMATED_GRADIENT,
            -> {
                PlayerGradientBackground(
                    getGradientColors(seedColor),
                    animate = playerBackgroundStyle == PlayerBackgroundStyle.ANIMATED_GRADIENT,
                    active = PlayerState.isPlaying && !UiState.videoFullscreenObscuresPlayer,
                )
            }

            PlayerBackgroundStyle.BLURRED_ARTWORK -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    AsyncImage(
                        url = PlayerState.currentArtworkUrl ?: "",
                        artworkPreview = PlayerState.artworkPreview,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        saturation = 1.25f,
                        blur =
                            ArtworkBlurStyle(
                                radius = 64.dp,
                                backgroundColor = Color.Black,
                                scale = 1.6f,
                                edgeTreatment = BlurredEdgeTreatment.Unbounded,
                                scrimColor = Color.Black.copy(alpha = 0.5f),
                            ),
                    )
                }
            }

            PlayerBackgroundStyle.LIQUID -> {
                LiquidBackground(
                    artworkUrl = PlayerState.currentArtworkUrl,
                    animate = PlayerState.isPlaying && !UiState.videoFullscreenObscuresPlayer,
                )
            }

            PlayerBackgroundStyle.AMBIENT, PlayerBackgroundStyle.SOLID -> {
            }
        }
        if (!isSolid) {
            val hasArtwork =
                playerBackgroundStyle == PlayerBackgroundStyle.BLURRED_ARTWORK ||
                    playerBackgroundStyle == PlayerBackgroundStyle.LIQUID
            LyricsContrastScrim(
                backgroundColors =
                    when (playerBackgroundStyle) {
                        PlayerBackgroundStyle.BLURRED_ARTWORK -> listOf(colorScheme.surfaceContainerHigh)
                        PlayerBackgroundStyle.LIQUID -> listOf(baseBackgroundColor)
                        else -> getGradientColors(seedColor)
                    },
                artworkUrl = PlayerState.currentArtworkUrl.takeIf { hasArtwork },
                artworkScrimAlpha = 0.5f,
                artworkSaturation = 1.25f,
                isLiquid = playerBackgroundStyle == PlayerBackgroundStyle.LIQUID,
                visible = UiState.showLyricsDrawer,
                foregroundColor = iconTint.copy(alpha = 1f),
            )
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().windowInsetsPadding(captionInsets),
        ) {
            val availableWidth = maxWidth
            val preferredWidth =
                when (AdaptiveWidthBreakpoint.of(currentWindowAdaptiveInfoV2().windowSizeClass.minWidthDp.dp)) {
                    AdaptiveWidthBreakpoint.COMPACT -> 320.dp
                    AdaptiveWidthBreakpoint.MEDIUM -> 360.dp
                    else -> 420.dp
                }
            val queueDrawerOpen = UiState.showPersistentPlayerDrawer
            SideEffect {
                if (PlayerState.isExpanded) {
                    UiState.playerPanels.canShowBoth = availableWidth - preferredWidth > 900.dp
                }
            }
            val dockQueue = availableWidth.widthBreakpoint >= AdaptiveWidthBreakpoint.EXPANDED
            val queueDrawerWidth =
                if (queueDrawerOpen) {
                    minOf(preferredWidth, if (dockQueue) availableWidth - 480.dp else availableWidth)
                } else {
                    0.dp
                }
            val animatedQueueWidth by animateDpAsState(
                targetValue = queueDrawerWidth,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
                label = "queueWidth",
            )
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().padding(end = if (dockQueue) animatedQueueWidth.coerceAtLeast(0.dp) else 0.dp),
            ) {
                val isWide = maxWidth >= 760.dp

                val content = @Composable {
                    val headerHeight = 64.dp
                    val contentHeight = (maxHeight - headerHeight).coerceAtLeast(0.dp)
                    PlaybackSourceHeader(
                        color = iconTint.copy(alpha = 1f),
                        modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 64.dp).height(headerHeight),
                    )
                    Box(Modifier.fillMaxSize().padding(top = headerHeight)) {
                        FullscreenContentLayout(
                            currentTrack = currentTrack,
                            isPlaying = isPlaying,
                            availableHeight = contentHeight,
                            isWide = isWide,
                            toggleWindowFullscreen = toggleFullscreen,
                        )
                    }
                }

                content()
                if (!OsUtil.isWindows || PlayerState.isFullscreen) {
                    IconButton(
                        onClick = ::closeExpandedPlayer,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp).size(48.dp),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = MetrolistIcons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.exit_expanded_mode),
                            tint = iconTint,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
            if (queueDrawerOpen && !dockQueue) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(colorScheme.scrim.copy(alpha = 0.4f))
                        .clickable { UiState.showPersistentPlayerDrawer = false },
                )
            }
            Row(
                modifier = Modifier.fillMaxHeight().align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(
                    visible = queueDrawerOpen,
                    modifier = Modifier.fillMaxHeight(),
                    enter =
                        expandHorizontally(
                            expandFrom = Alignment.End,
                            animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
                        ) +
                            slideInHorizontally(
                                initialOffsetX = { it },
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
                            ) + fadeIn(),
                    exit =
                        shrinkHorizontally(
                            shrinkTowards = Alignment.End,
                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 450f),
                        ) +
                            slideOutHorizontally(
                                targetOffsetX = { it },
                                animationSpec = spring(dampingRatio = 0.88f, stiffness = 450f),
                            ) + fadeOut(),
                ) {
                    DesktopQueueContent(
                        onDismiss = { UiState.showPersistentPlayerDrawer = false },
                        colorScheme = MaterialTheme.colorScheme,
                        modifier = Modifier.width(animatedQueueWidth.coerceAtLeast(0.dp)).padding(top = 8.dp, end = 8.dp, bottom = 8.dp),
                    )
                }
            }
        }
        if (PlayerState.isReconnecting) {
            Text(
                stringResource(Res.string.playback_reconnecting),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.align(Alignment.TopCenter).padding(8.dp),
            )
        }
    }
}

@Composable
private fun StageProgress() {
    val elapsed by PlayerState.playbackPosition.collectAsState()
    val total by PlayerState.playbackDuration.collectAsState()
    androidx.compose.material3.LinearProgressIndicator(
        progress = { (elapsed.toFloat() / total.coerceAtLeast(1L)).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(5.dp),
        color = Color.White, trackColor = Color.White.copy(.25f),
    )
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
        Text(formatDuration(elapsed), color = Color.White)
        DesktopMixingLabel(Color.White)
        Text(formatDuration(total), color = Color.White)
    }
}
