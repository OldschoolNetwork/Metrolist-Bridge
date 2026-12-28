package com.metrolist.desktop.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.sin
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.playback.DesktopWave
import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource
import java.time.LocalDate
import kotlin.math.roundToInt

@Composable
internal fun DesktopWaveCard() {
    val s = Settings.shared
    val palette = MaterialTheme.colorScheme
    val title = stringResource(if (s.bridgeWaveEnabled) Res.string.bridge_wave else Res.string.bridge_personal)
    var dialog by remember { mutableStateOf(false) }
    val fromWave = PlayerState.currentQueueTitle()?.startsWith("♫ ") == true
    val playing = (DesktopWave.active || fromWave) && PlayerState.isPlaying
    val phase = if (playing) rememberInfiniteTransition().animateFloat(0f, 6.283185f,
        infiniteRepeatable(tween(4200, easing = LinearEasing))) else null
    Surface(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        color = palette.primaryContainer,
        contentColor = palette.onPrimaryContainer,
    ) {
        Row(
            Modifier.background(Brush.horizontalGradient(listOf(palette.primaryContainer,
                palette.tertiaryContainer.copy(alpha = .36f)))).drawBehind {
                    val step = 10.dp.toPx()
                    val t = phase?.value ?: 0f
                    for (i in 1 until (size.width / step).toInt()) {
                        val x = i * step
                        val y = size.height * (.5f + .15f * sin(i * .115f + t))
                        val h = size.height * (.045f + .1f * (1 + sin(i * .32f - t)))
                        drawLine(palette.onPrimaryContainer.copy(alpha = if (playing) .13f else .085f),
                            Offset(x, y - h), Offset(x, y + h), 5.dp.toPx(), StrokeCap.Round)
                    }
                }.padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledIconButton(onClick = { if (fromWave) PlayerState.togglePlay() else DesktopWave.toggle() }, enabled = !DesktopWave.loading,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = palette.primary, contentColor = palette.onPrimary),
                shape = CircleShape, modifier = Modifier.size(62.dp)) {
                if (DesktopWave.loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                else Icon(if (playing) MetrolistIcons.Filled.Pause else MetrolistIcons.Filled.PlayArrow,
                    stringResource(if (playing) Res.string.pause else Res.string.play), Modifier.size(32.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Text(
                    when {
                        DesktopWave.failed && s.bridgeWaveMode == "ai" -> stringResource(Res.string.bridge_ai_error)
                        DesktopWave.failed -> stringResource(Res.string.bridge_wave_empty)
                        !s.bridgeWaveEnabled -> stringResource(Res.string.bridge_personal_summary)
                        s.bridgeWaveMode.isNotEmpty() -> s.bridgeWaveValue
                        else -> stringResource(Res.string.bridge_wave_summary)
                    },
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(onClick = { dialog = true }, colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = palette.secondaryContainer, contentColor = palette.onSecondaryContainer)) {
                Icon(MetrolistIcons.Outlined.Tune, stringResource(Res.string.settings))
            }
        }
    }
    if (dialog) WaveDialog { dialog = false }
}

@Composable
private fun WaveDialog(close: () -> Unit) {
    val s = Settings.shared
    var mode by remember { mutableStateOf(if (s.bridgeWaveEnabled) s.bridgeWaveMode else "") }
    var query by remember { mutableStateOf(s.bridgeWaveValue) }
    var amount by remember { mutableIntStateOf(s.bridgeWaveCount.coerceIn(5, 50)) }
    var novelty by remember { mutableIntStateOf(s.bridgeWaveNovelty) }
    var max by remember { mutableIntStateOf(s.bridgeWaveMaxMinutes) }
    val season = stringResource(when (LocalDate.now().monthValue) {
        10 -> Res.string.bridge_halloween
        6,7,8 -> Res.string.bridge_summer
        else -> Res.string.bridge_winter
    })
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(Res.string.bridge_wave)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val modes = listOf("" to Res.string.bridge_wave, "theme" to Res.string.bridge_mood,
                    "artist" to Res.string.artist, "ai" to Res.string.bridge_ai)
                modes.chunked(2).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        line.forEach { (key, res) ->
                            FilterChip(mode == key, onClick = { if (mode != key) query = ""; mode = key },
                                label = { Text(stringResource(res)) })
                        }
                    }
                }
                if (mode.isNotBlank()) {
                    OutlinedTextField(query, { query = it.take(400) }, Modifier.fillMaxWidth(),
                        label = { Text(stringResource(when (mode) {
                            "artist" -> Res.string.bridge_find_artist
                            "ai" -> Res.string.bridge_prompt
                            else -> Res.string.bridge_activity
                        })) })
                }
                if (mode == "theme" && LocalDate.now().monthValue in listOf(1,6,7,8,10,12)) {
                    SuggestionChip({ query = season }, { Text(season) })
                }
                if (mode == "ai") {
                    Text(stringResource(Res.string.bridge_amount) + " · " + amount)
                    Slider(amount.toFloat(), { amount = it.roundToInt() }, valueRange = 5f..50f)
                    Text(stringResource(Res.string.bridge_ai_info), style = MaterialTheme.typography.bodySmall)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(Res.string.bridge_familiar, Res.string.bridge_balance, Res.string.bridge_discover)
                            .forEachIndexed { index, label ->
                                FilterChip(novelty == index, { novelty = index }, { Text(stringResource(label)) })
                            }
                    }
                }
                Text(stringResource(Res.string.bridge_limit) + " · " +
                    if (max == 0) stringResource(Res.string.unlimited) else max.toString())
                Slider(if (max == 0) 31f else max.toFloat(),
                    { max = it.roundToInt().let { x -> if (x == 31) 0 else x } }, valueRange = 3f..31f, steps = 27)
            }
        },
        confirmButton = {
            Button(onClick = {
                s.bridgeWaveEnabled = true
                s.bridgeWaveMode = mode
                s.bridgeWaveValue = if (mode.isEmpty()) "" else query.trim()
                s.bridgeWaveCount = amount
                s.bridgeWaveMaxMinutes = max
                s.bridgeWaveNovelty = novelty
                close()
                DesktopWave.start()
            }, enabled = mode.isEmpty() || query.isNotBlank()) { Text(stringResource(Res.string.play)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(Res.string.cancel)) } },
    )
}
