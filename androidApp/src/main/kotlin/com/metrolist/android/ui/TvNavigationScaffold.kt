package com.metrolist.android.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clipToBounds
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
    if (visible && com.metrolist.shared.settings.Settings.shared.bridgeTvFloating) {
        Box(modifier) {
            Box(Modifier.fillMaxSize().padding(top = 76.dp)) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
            }
            TvFloatingDock(
                contentFocus = contentFocusRequester,
                playerFocus = bottomExitFocusRequester, expand = onOpenPlayer,
            ) {
                actions.filter { it.screen != null }.forEachIndexed { index, item ->
                    val screen = checkNotNull(item.screen)
                    val chosen = screen == selectedScreen || (index == 0 && items.none { it.key == selectedScreen })
                    val pill = RoundedCornerShape(50)
                    val fg = if (chosen) colors.onPrimary else colors.onSurface
                    Row(
                        Modifier.then(if (chosen) Modifier.focusRequester(selectedItemFocusRequester) else Modifier)
                            .focusProperties { down = contentFocusRequester }
                            .tvFocusHighlight(shape = pill, scale = 1.03f)
                            .background(if (chosen) colors.primary else androidx.compose.ui.graphics.Color.Transparent, pill)
                            .then(if (screen == Screen.Search) searchModifier else Modifier)
                            .clickable { onSelect(screen) }.semantics { selected = chosen }
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (index < items.size) {
                            Text(item.label, style = MaterialTheme.typography.titleSmall, color = fg, maxLines = 1)
                        } else {
                            Icon(item.icon, item.label, Modifier.size(21.dp), tint = fg)
                        }
                    }
                }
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
        Box(Modifier.fillMaxSize().offset(x = if (visible) width else 0.dp)) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
        }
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
                            focused -> colors.onPrimary
                            active -> colors.primary
                            else -> colors.onSurfaceVariant
                        }
                        val background = when {
                            focused -> colors.primary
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
