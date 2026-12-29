package com.metrolist.shared.ui.player

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.viewmodels.PlayerViewModel
import org.jetbrains.compose.resources.stringResource

internal enum class TvLyricsAction { EDIT, REFRESH, SOURCES, COPY, OFFSET, TRANSLATE }
internal object TvLyricsRequest { var pending: TvLyricsAction? = null }

private object AboveButton : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize) = IntOffset(
        (anchorBounds.right - popupContentSize.width).coerceAtLeast(0),
        (anchorBounds.top - popupContentSize.height - 12).coerceAtLeast(0))
}

private class TvOption(val label: String, val icon: ImageVector, val action: () -> Unit)

@Composable
internal fun TvPlayerMenu(vm: PlayerViewModel, state: PlayerViewModel.PlayerUiState, liked: Boolean,
    close: () -> Unit, like: () -> Unit, artist: (String) -> Unit, album: (String) -> Unit,
    timer: () -> Unit, cast: () -> Unit, share: () -> Unit, lyricsOptions: () -> Unit, songOptions: () -> Unit) {
    val settings = Settings.shared
    var lyricsTab by remember { mutableStateOf(false) }
    var row by remember { mutableIntStateOf(0) }
    var opened by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val song = state.currentSong
    val artistId = song?.artists?.firstNotNullOfOrNull { it.id }
    val albumId = song?.albumId
    val textVisible = state.isLyricsVisible
    val modes = listOf("Apple", "Braccato", "Expressive", "Simple", "None")
    val style = when (settings.lyricsAnimationStyle) {
        "Simple" -> stringResource(Res.string.tv_simple)
        "None" -> stringResource(Res.string.tv_no_animation)
        else -> settings.lyricsAnimationStyle
    }
    val songItems = listOfNotNull(
        TvOption(stringResource(if (liked) Res.string.unlike else Res.string.action_like),
            if (liked) MetrolistIcons.Filled.Favorite else MetrolistIcons.Filled.FavoriteBorder, like),
        if (artistId != null) TvOption(stringResource(Res.string.view_artist), MetrolistIcons.Filled.Person) { close(); artist(artistId) } else null,
        if (albumId != null) TvOption(stringResource(Res.string.view_album), MetrolistIcons.Filled.Album) { close(); album(albumId) } else null,
        TvOption(stringResource(Res.string.sleep_timer), MetrolistIcons.Outlined.Bedtime) { close(); timer() },
        TvOption(stringResource(Res.string.share), MetrolistIcons.Filled.Share) { close(); share() },
        TvOption(stringResource(Res.string.more_options), MetrolistIcons.Filled.Settings) { close(); songOptions() },
    )
    fun runAction(action: TvLyricsAction) {
        TvLyricsRequest.pending = action
        close()
        lyricsOptions()
    }
    val lyricItems = listOf(
        TvOption(stringResource(if (textVisible) Res.string.tv_hide_lyrics else Res.string.show_lyrics),
            MetrolistIcons.Filled.Lyrics) { vm.setLyricsVisible(!textVisible) },
        TvOption(stringResource(Res.string.ai_translation_enable),
            if (settings.lyricsShowTranslations) MetrolistIcons.Filled.Check else MetrolistIcons.Outlined.Translate) {
            settings.lyricsShowTranslations = !settings.lyricsShowTranslations
            if (settings.lyricsShowTranslations) vm.setLyricsVisible(true)
        },
        TvOption(stringResource(Res.string.lyrics_romanization_enable),
            if (settings.lyricsRomanizationEnabled) MetrolistIcons.Filled.Check else MetrolistIcons.Outlined.Language) {
            settings.lyricsRomanizationEnabled = !settings.lyricsRomanizationEnabled
        },
        TvOption(style, MetrolistIcons.Outlined.AutoAwesome) {
            settings.lyricsAnimationStyle = modes[(modes.indexOf(settings.lyricsAnimationStyle) + 1) % modes.size]
        },
        TvOption(stringResource(Res.string.ai_translation_for_track),
            if (state.manualAiTranslationEnabled) MetrolistIcons.Filled.Check else MetrolistIcons.Outlined.Translate) {
            vm.setManualLyricsTranslation(!state.manualAiTranslationEnabled)
        },
        TvOption(stringResource(Res.string.ai_translation_new_title), MetrolistIcons.Outlined.AutoAwesome) { runAction(TvLyricsAction.TRANSLATE) },
        TvOption(stringResource(Res.string.lyrics_offset), MetrolistIcons.Outlined.FastForward) { runAction(TvLyricsAction.OFFSET) },
        TvOption(stringResource(Res.string.edit), MetrolistIcons.Outlined.Edit) { runAction(TvLyricsAction.EDIT) },
        TvOption(stringResource(Res.string.refetch), MetrolistIcons.Outlined.Cached) { runAction(TvLyricsAction.REFRESH) },
        TvOption(stringResource(Res.string.sources), MetrolistIcons.Outlined.Search) { runAction(TvLyricsAction.SOURCES) },
        TvOption(stringResource(Res.string.copy), MetrolistIcons.Outlined.ContentCopy) { runAction(TvLyricsAction.COPY) },
        TvOption(stringResource(Res.string.cast), MetrolistIcons.Outlined.Cast) { close(); cast() },
    )
    val items = if (lyricsTab) lyricItems else songItems
    val selected = row.coerceAtMost(items.lastIndex)
    Popup(popupPositionProvider = AboveButton, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        LaunchedEffect(Unit) { opened = true; withFrameNanos { }; runCatching { focus.requestFocus() } }
        val panel = Color(0xff24252c)
        Box(Modifier.width(310.dp).focusRequester(focus).onPreviewKeyEvent { e ->
            when (e.key) {
                Key.DirectionLeft, Key.DirectionRight -> {
                    if (e.type == KeyEventType.KeyDown) {
                        lyricsTab = e.key == Key.DirectionRight
                        row = selected.coerceAtMost(if (lyricsTab) lyricItems.lastIndex else songItems.lastIndex)
                    }
                }
                Key.DirectionDown, Key.DirectionUp -> if (e.type == KeyEventType.KeyDown)
                    row = (selected + if (e.key == Key.DirectionDown) 1 else -1).coerceIn(0, items.lastIndex)
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (e.type == KeyEventType.KeyUp) items[selected].action()
                else -> return@onPreviewKeyEvent false
            }
            true
        }.focusable()) {
            AnimatedVisibility(opened, enter = fadeIn(tween(150)) + slideInVertically(tween(185)) { it / 10 }) {
                Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(24.dp)).padding(10.dp)) {
                    Row(Modifier.fillMaxWidth().background(Color.Black.copy(.28f), RoundedCornerShape(16.dp)).padding(4.dp)) {
                        listOf(Res.string.song, Res.string.tv_text).forEachIndexed { index, text ->
                            val on = lyricsTab == (index == 1)
                            val tint by animateColorAsState(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, tween(170))
                            Box(Modifier.weight(1f).height(36.dp).background(tint, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                                Text(stringResource(text), fontWeight = FontWeight.Bold, fontSize = 15.sp,
                                    color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else Color.White.copy(.72f))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    AnimatedContent(targetState = lyricsTab, transitionSpec = {
                        val direction = if (targetState) 1 else -1
                        (slideInHorizontally(tween(180)) { direction * it / 4 } + fadeIn(tween(160)))
                            .togetherWith(slideOutHorizontally(tween(150)) { -direction * it / 4 } + fadeOut(tween(110)))
                    }, label = "TV actions") { tab ->
                        Column {
                            val choices = if (tab) lyricItems else songItems
                        val start = (selected - 3).coerceIn(0, (choices.size - 6).coerceAtLeast(0))
                        choices.drop(start).take(6).forEachIndexed { offset, item ->
                            val i = start + offset
                                val active = selected == i
                                val ink = if (active) Color.Black else Color.White
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                    .background(if (active) Color(0xffe6e6eb) else Color.Transparent)
                                    .heightIn(min = 43.dp).padding(horizontal = 13.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Icon(item.icon, null, Modifier.size(21.dp), tint = ink)
                                    Text(item.label, color = ink, fontSize = 15.sp, lineHeight = 18.sp,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TvNextTrack(next: PlayerViewModel.QueueItemUiModel) {
    Row(Modifier.widthIn(max = 354.dp).background(Color.White.copy(.13f), RoundedCornerShape(18.dp))
        .padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        coil3.compose.AsyncImage(next.thumbnail, null, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
        Column(Modifier.weight(1f, fill = false)) {
            Text(stringResource(Res.string.up_next), color = Color.White.copy(.7f), fontSize = 12.sp, lineHeight = 14.sp)
            Text(next.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(next.artists, color = Color.White.copy(.8f), fontSize = 12.sp, lineHeight = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
