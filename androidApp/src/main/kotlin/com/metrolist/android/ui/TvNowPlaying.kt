package com.metrolist.android.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import com.metrolist.shared.ui.components.currentSongArtworkShape
import com.metrolist.shared.ui.components.rememberArtworkShapeRotation
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.tv.tvFocusHighlight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import org.jetbrains.compose.resources.stringResource

internal val tvKeys = linkedMapOf(82 to "Menu ☰", 165 to "Info ⓘ", 183 to "🔴", 184 to "🟢", 185 to "🟡", 186 to "🔵")

@Composable
private fun TvDisc(image: String?, playing: Boolean) {
    val rotation = rememberArtworkShapeRotation(playing, Settings.shared.expressiveMiniPlayerShapeMotion)
    Box(Modifier.size(40.dp).graphicsLayer { rotationZ = rotation.value }.clip(currentSongArtworkShape())) {
        coil3.compose.AsyncImage(model = image, contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = -rotation.value })
    }
}

@Composable
internal fun TvFloatingDock(
    contentFocus: FocusRequester,
    playerFocus: FocusRequester,
    expand: (() -> Unit)?,
    hasTabs: Boolean = false,
    backdrop: GraphicsLayer? = null,
    tabs: @Composable RowScope.() -> Unit = {},
) {
    val connection = com.metrolist.android.playback.LocalPlayerConnection.current
    val track = connection?.currentSong?.collectAsState(initial = null)?.value
    val playing = connection?.isPlaying?.collectAsState()?.value == true
    val settings = Settings.shared
    val visible = expand != null && track != null
    val hint = visible && !settings.bridgeTvHintSeen
    LaunchedEffect(hint) {
        if (hint) {
            kotlinx.coroutines.delay(8000)
            settings.bridgeTvHintSeen = true
        }
    }
    val colors = MaterialTheme.colorScheme
    val pill = RoundedCornerShape(50)
    Column(
        Modifier.fillMaxWidth().then(if (hint) Modifier.fillMaxHeight().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .7f)) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.animateContentSize(),
            shape = pill, color = Color.Transparent, shadowElevation = 7.dp,
        ) {
            Box(Modifier.clip(pill)) {
                // Sample only the 60dp behind the dock. Keep icons, text and the cover sharp.
                if (backdrop != null) {
                    Box(Modifier.matchParentSize().blur(12.dp).drawBehind {
                        translate(left = (size.width - backdrop.size.width) / 2f, top = -8.dp.toPx()) {
                            drawLayer(backdrop)
                        }
                    })
                }
                Box(Modifier.matchParentSize().background(
                    colors.surfaceContainerHigh.copy(alpha = if (backdrop != null) .76f else .94f)
                ))
                Row(
                    Modifier.height(60.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (expand != null && track != null) {
                        var focused by remember { mutableStateOf(false) }
                        Row(
                            Modifier.focusRequester(playerFocus).focusProperties { down = contentFocus }
                                .onFocusChanged { focused = it.isFocused }.clip(pill)
                            .background(if (focused) androidx.compose.ui.graphics.Color(0xffececf0) else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable(interactionSource = null, indication = null) { settings.bridgeTvHintSeen = true; expand() }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TvDisc(track.thumbnail, playing)
                            Text(track.title, Modifier.padding(start = 10.dp).widthIn(max = 146.dp),
                                style = MaterialTheme.typography.titleSmall, color = if (focused) androidx.compose.ui.graphics.Color.Black else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        var playFocused by remember { mutableStateOf(false) }
                    IconButton(
                            onClick = { connection?.togglePlayPause() },
                            modifier = Modifier.focusProperties { down = contentFocus }
                            .onFocusChanged { playFocused = it.isFocused }
                            .background(if (playFocused) Color(0xffe6e6eb) else Color.Transparent, pill),
                        ) {
                            Icon(if (playing) MetrolistIcons.Rounded.Pause else MetrolistIcons.Rounded.PlayArrow,
                                stringResource(if (playing) Res.string.pause else Res.string.play), tint = if (playFocused) Color.Black else colors.onSurface)
                        }
                        if (hasTabs) VerticalDivider(Modifier.padding(horizontal = 10.dp).height(26.dp))
                    }
                    tabs()
                }
            }
        }
        if (hint) {
            Text("↑", style = MaterialTheme.typography.headlineLarge, color = androidx.compose.ui.graphics.Color.White)
            Text(stringResource(Res.string.bridge_tv_shortcut, tvKeys[settings.bridgeTvKey].orEmpty()),
                color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleMedium)
        }
    }
}

internal object TvPlayerKey {
    var open: (() -> Unit)? = null
    private var consumed: Int? = null

    fun handle(event: android.view.KeyEvent): Boolean {
        if (consumed == event.keyCode && event.action == android.view.KeyEvent.ACTION_UP) {
            consumed = null
            return true
        }
        if (event.action != android.view.KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount > 0) return consumed == event.keyCode
        val opener = open ?: return false
        val prefs = com.metrolist.shared.settings.Settings.shared
        val wake = com.metrolist.shared.ui.player.TvPlayerActivity.wake()
        if (event.keyCode != prefs.bridgeTvKey) {
            if (wake) consumed = event.keyCode
            return wake
        }
        consumed = event.keyCode
        prefs.bridgeTvHintSeen = true
        opener()
        return true
    }
}
