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

private val tvKeys = linkedMapOf(82 to "Menu ☰", 165 to "Info ⓘ", 183 to "🔴", 184 to "🟢", 185 to "🟡", 186 to "🔵")

@Composable
internal fun TvPlayerShortcut() {
    val settings = Settings.shared
    val keys = tvKeys.keys.toList()
    FilledTonalButton(onClick = {
        settings.bridgeTvKey = keys[(keys.indexOf(settings.bridgeTvKey) + 1) % keys.size]
    }) { Text(stringResource(Res.string.shortcut_toggle_expanded) + " · " + tvKeys[settings.bridgeTvKey].orEmpty()) }
}

@Composable
internal fun TvNowPlaying(title: String, image: String?, playing: Boolean, focus: FocusRequester, expand: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val settings = Settings.shared
    val hint = !settings.bridgeTvHintSeen
    LaunchedEffect(hint) {
        if (hint) {
            kotlinx.coroutines.delay(8000)
            settings.bridgeTvHintSeen = true
        }
    }
    Box(Modifier.fillMaxWidth().zIndex(3f).then(if (hint) Modifier.fillMaxHeight().background(Color.Black.copy(alpha = .72f)) else Modifier)) {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                modifier = Modifier.fillMaxWidth(.34f).height(56.dp).focusRequester(focus).onFocusChanged { focused = it.isFocused }
                    .clip(RoundedCornerShape(16.dp)).clickable { settings.bridgeTvHintSeen = true; expand() },
                color = if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvDisc(image, playing)
                    Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (playing) "Ⅱ" else "▶", Modifier.padding(end = 8.dp))
                }
            }
            if (hint) {
                Text("↑", style = MaterialTheme.typography.headlineLarge, color = Color.White)
                Text(stringResource(Res.string.bridge_tv_shortcut, tvKeys[settings.bridgeTvKey].orEmpty()),
                    modifier = Modifier.fillMaxWidth(.7f), color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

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
    tabs: @Composable RowScope.() -> Unit,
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
            shape = pill, color = colors.surfaceContainerHigh, shadowElevation = 0.dp,
        ) {
            Row(
                Modifier.height(60.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (expand != null && track != null) {
                    Row(
                        Modifier.focusRequester(playerFocus).focusProperties { down = contentFocus }
                            .tvFocusHighlight(pill).clickable { settings.bridgeTvHintSeen = true; expand() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvDisc(track.thumbnail, playing)
                        Text(track.title, Modifier.padding(start = 10.dp).widthIn(max = 146.dp),
                            style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(
                        onClick = { connection?.togglePlayPause() },
                        modifier = Modifier.focusProperties { down = contentFocus }.tvFocusHighlight(pill),
                    ) {
                        Icon(if (playing) MetrolistIcons.Rounded.Pause else MetrolistIcons.Rounded.PlayArrow,
                            stringResource(if (playing) Res.string.pause else Res.string.play), tint = colors.primary)
                    }
                    VerticalDivider(Modifier.height(26.dp))
                }
                tabs()
            }
        }
        if (hint) {
            Text("↑", style = MaterialTheme.typography.headlineLarge, color = androidx.compose.ui.graphics.Color.White)
            Text(stringResource(Res.string.bridge_tv_shortcut, tvKeys[settings.bridgeTvKey].orEmpty()),
                color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleMedium)
        }
    }
}
