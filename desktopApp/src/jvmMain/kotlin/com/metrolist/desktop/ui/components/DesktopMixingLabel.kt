package com.metrolist.desktop.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.shared.ui.player.MixingLabel

@Composable
internal fun DesktopMixingLabel(color: Color) {
    if (PlayerState.isCrossfading) {
        MixingLabel(color, MaterialTheme.colorScheme.primary, MaterialTheme.typography.labelMedium)
    }
}
