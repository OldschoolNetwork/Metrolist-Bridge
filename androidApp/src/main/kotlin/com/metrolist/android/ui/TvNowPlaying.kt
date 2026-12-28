package com.metrolist.android.ui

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
                    coil3.compose.AsyncImage(model = image, contentDescription = null,
                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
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
