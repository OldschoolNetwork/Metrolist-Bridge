package com.metrolist.android.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.LaunchedEffect
import com.metrolist.shared.generated.resources.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.metrolist.android.LocalMiniPlayerBottomInset
import com.metrolist.shared.constants.WideNavigationRailCollapsedWidth
import com.metrolist.shared.constants.WideNavigationRailExpandedWidth
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.device_connect_title
import com.metrolist.shared.generated.resources.now_playing
import com.metrolist.shared.generated.resources.settings
import com.metrolist.shared.generated.resources.sign_in
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.AdaptiveNavigationItem
import com.metrolist.shared.ui.navigation.Screen
import com.metrolist.shared.ui.settings.SettingsPageId
import com.metrolist.shared.ui.tv.tvFocusHighlight
import org.jetbrains.compose.resources.stringResource

private data class TvAction(
    val label: String,
    val icon: ImageVector,
    val screen: Screen? = null,
)

@Composable
internal fun TvNavigationScaffold(
    modifier: Modifier,
    visible: Boolean,
    items: List<AdaptiveNavigationItem<Screen>>,
    selectedScreen: Screen,
    selectedItemFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    bottomExitFocusRequester: FocusRequester,
    showSignIn: Boolean,
    onOpenPlayer: (() -> Unit)?,
    searchModifier: Modifier,
    onSelect: (Screen) -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val actions = buildList {
        items.forEach { item ->
            val icon = if (item.key == selectedScreen) item.selectedIcon else item.icon
            add(TvAction(item.label, icon, item.key))
        }
        if (onOpenPlayer != null) add(TvAction(stringResource(Res.string.now_playing), MetrolistIcons.Filled.Headphones))
        add(
            TvAction(
                stringResource(Res.string.device_connect_title),
                MetrolistIcons.Outlined.Devices,
                Screen.SettingsPage(SettingsPageId.DEVICE_CONNECT),
            ),
        )
        if (showSignIn) add(TvAction(stringResource(Res.string.sign_in), MetrolistIcons.Outlined.AccountCircle, Screen.Login))
        add(TvAction(stringResource(Res.string.settings), MetrolistIcons.Outlined.Settings, Screen.Settings))
    }
    if (com.metrolist.shared.settings.Settings.shared.bridgeTvFloating && (visible || onOpenPlayer != null)) {
        val backdrop = if (visible && android.os.Build.VERSION.SDK_INT >= 31) rememberGraphicsLayer() else null
        Box(modifier) {
            val contentModifier = if (backdrop == null) Modifier else Modifier.drawWithContent {
                backdrop.record { this@drawWithContent.drawContent() }
                drawLayer(backdrop)
            }
            Box(Modifier.fillMaxSize().padding(top = if (visible) 0.dp else 88.dp).background(colors.surface).then(contentModifier)) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
            }
            TvFloatingDock(
                contentFocus = contentFocusRequester,
                playerFocus = bottomExitFocusRequester, expand = onOpenPlayer,
                hasTabs = visible && items.isNotEmpty(), backdrop = backdrop,
            ) {
                if (visible) actions.take(items.size).forEachIndexed { index, item ->
                    val screen = checkNotNull(item.screen)
                    val chosen = screen == selectedScreen || (index == 0 && items.none { it.key == selectedScreen })
                    val pill = RoundedCornerShape(50)
                    var hot by remember { mutableStateOf(false) }
                val fg = if (hot) androidx.compose.ui.graphics.Color.Black else if (chosen) colors.onPrimary else colors.onSurface
                    Row(
                        Modifier.then(if (chosen) Modifier.focusRequester(selectedItemFocusRequester) else Modifier)
                            .focusProperties { down = contentFocusRequester }
                            .onFocusChanged { hot = it.isFocused }.clip(pill)
                            .background(if (hot) androidx.compose.ui.graphics.Color(0xffe6e6eb) else if (chosen) colors.primary else androidx.compose.ui.graphics.Color.Transparent, pill)
                            .then(if (screen == Screen.Search) searchModifier else Modifier)
                            .clickable(interactionSource = null, indication = null) { onSelect(screen) }.semantics { selected = chosen }
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(item.label, style = MaterialTheme.typography.titleSmall, color = fg, maxLines = 1)
                    }
                }
                if (visible) TvAccountActions(selectedScreen == Screen.Home, contentFocusRequester, onSelect)
            }
        }
        return
    }
    val requesters = actions.map { action -> key(action.screen) { remember { FocusRequester() } } }
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    var expanded by remember(visible) { mutableStateOf(false) }
    val width by animateDpAsState(
        if (expanded) WideNavigationRailExpandedWidth else 0.dp,
        tween(180),
        label = "TV navigation width",
    )
    Box(modifier.clipToBounds()) {
        Box(Modifier.fillMaxSize().padding(top = if (onOpenPlayer != null) 76.dp else 0.dp).offset(x = if (visible) width else 0.dp)) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
        }
        if (onOpenPlayer != null) TvFloatingDock(contentFocusRequester, bottomExitFocusRequester, onOpenPlayer)
        if (!visible) return@Box
        Box(
            Modifier.offset(x = width - WideNavigationRailExpandedWidth).width(WideNavigationRailExpandedWidth).fillMaxHeight()
                .background(colors.surfaceContainer)
                .padding(bottom = LocalMiniPlayerBottomInset.current)
                .onFocusChanged { expanded = it.hasFocus }.focusGroup(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                actions.forEachIndexed { index, action ->
                    if (index == items.size) {
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                    key(action.screen) {
                        val active = selectedScreen == action.screen
                        var focused by remember { mutableStateOf(false) }
                        val foreground = when {
                            focused -> androidx.compose.ui.graphics.Color.Black
                            active -> colors.primary
                            else -> colors.onSurfaceVariant
                        }
                        val background = when {
                            focused -> androidx.compose.ui.graphics.Color(0xffe6e6eb)
                            active -> colors.primary.copy(alpha = .14f)
                            else -> Color.Transparent
                        }
                        val label = action.label
                        Row(
                            Modifier.fillMaxWidth().height(48.dp)
                                .then(if (active) Modifier.focusRequester(selectedItemFocusRequester) else Modifier)
                                .focusRequester(requesters[index])
                                .onFocusChanged { focused = it.isFocused }
                                .focusProperties {
                                    up = requesters.getOrNull(index - 1) ?: FocusRequester.Cancel
                                    down = requesters.getOrNull(index + 1) ?: bottomExitFocusRequester
                                    left = if (ltr) FocusRequester.Cancel else contentFocusRequester
                                    right = if (ltr) contentFocusRequester else FocusRequester.Cancel
                                }
                                .tvFocusHighlight(shape = RoundedCornerShape(20.dp))
                                .background(background)
                                .semantics { selected = active }
                                .then(if (action.screen == Screen.Search) searchModifier else Modifier)
                                .clickable {
                                    if (action.screen == null) onOpenPlayer?.invoke() else onSelect(action.screen)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(WideNavigationRailCollapsedWidth - 32.dp), contentAlignment = Alignment.Center) {
                                Icon(action.icon, label, Modifier.size(26.dp), tint = foreground)
                            }
                            Text(
                                    label,
                                    modifier = Modifier.padding(end = 10.dp).clearAndSetSemantics { },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal object TvHomeRefresh {
    val requests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    var refreshing by mutableStateOf(false)
}

@Composable
private fun TvAccountActions(home: Boolean, content: FocusRequester, select: (Screen) -> Unit) {
    val auth = remember { com.metrolist.shared.auth.AuthManager() }
    var open by remember { mutableStateOf(false) }
    val avatar = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    if (home) {
        var hot by remember { mutableStateOf(false) }
        val tint = if (hot) Color.Black else colors.onSurface
        Box(Modifier.size(42.dp).focusProperties { down = content }
            .onFocusChanged { hot = it.isFocused }.clip(CircleShape)
            .background(if (hot) Color(0xffe6e6eb) else Color.Transparent)
            .clickable(interactionSource = null, indication = null) {
                if (!TvHomeRefresh.refreshing) TvHomeRefresh.requests.tryEmit(Unit)
            }, contentAlignment = Alignment.Center) {
            if (TvHomeRefresh.refreshing) CircularProgressIndicator(Modifier.size(18.dp), color = tint, strokeWidth = 2.dp)
            else Icon(MetrolistIcons.Outlined.Refresh, stringResource(Res.string.refresh), Modifier.size(22.dp), tint = tint)
        }
    }
    Box {
        @Composable fun picture(size: Int) {
            val image = auth.accountThumbnail
            if (!auth.isLoggedIn || image.isBlank()) {
                Icon(MetrolistIcons.Outlined.AccountCircle, stringResource(Res.string.account), Modifier.size(size.dp), tint = colors.primary)
            } else {
                coil3.compose.AsyncImage(model = image, contentDescription = stringResource(Res.string.account),
                    modifier = Modifier.size(size.dp).clip(CircleShape),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
        }
        IconButton(onClick = { open = true }, modifier = Modifier.size(44.dp).focusRequester(avatar)
            .focusProperties { down = content }.tvFocusHighlight(CircleShape)) { picture(34) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false },
            modifier = Modifier.width(264.dp), offset = androidx.compose.ui.unit.DpOffset(0.dp, 10.dp),
            shape = RoundedCornerShape(24.dp), containerColor = colors.surfaceContainerHigh, shadowElevation = 3.dp) {
            LaunchedEffect(Unit) {
                androidx.compose.runtime.withFrameNanos { }
                runCatching { first.requestFocus() }
            }
            Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                picture(42)
                Column {
                    Text(auth.accountName.ifBlank { "Metrolist" }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (auth.accountChannelHandle.isNotBlank()) Text(auth.accountChannelHandle,
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            @Composable fun entry(label: String, icon: ImageVector, screen: Screen, initial: Boolean = false) {
                var focused by remember { mutableStateOf(false) }
                    val ink = if (focused) Color.Black else colors.onSurface
                    DropdownMenuItem(text = { Text(label, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(icon, null, Modifier.size(22.dp), tint = ink) },
                    onClick = { open = false; select(screen) },
                    modifier = Modifier.padding(horizontal = 9.dp).then(if (initial) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(14.dp))
                            .background(if (focused) Color(0xffe6e6eb) else Color.Transparent))
            }
            entry(stringResource(Res.string.device_connect_title), MetrolistIcons.Outlined.Devices,
                Screen.SettingsPage(SettingsPageId.DEVICE_CONNECT), true)
            entry(stringResource(Res.string.settings), MetrolistIcons.Outlined.Settings, Screen.Settings)

            if (auth.isLoggedIn) entry(stringResource(Res.string.switch_youtube_channel), MetrolistIcons.Outlined.AccountCircle, Screen.SwitchChannel)
            else entry(stringResource(Res.string.sign_in), MetrolistIcons.Outlined.AccountCircle, Screen.Login)
        }
    }
}
