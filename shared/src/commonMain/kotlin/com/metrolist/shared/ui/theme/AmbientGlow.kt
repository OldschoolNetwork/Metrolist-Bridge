package com.metrolist.shared.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.metrolist.shared.settings.Settings

val LocalAmbientGlow = compositionLocalOf<Color?> { null }

@Composable
fun ambientSeed(art: Color?, fallback: Color): Color = when (Settings.shared.bridgeGlowColor) {
    "white" -> Color.White
    "pink" -> Color(0xFFFF649E)
    "blue" -> Color(0xFF507FFF)
    "green" -> Color(0xFF36EAB0)
    "amber" -> Color(0xFFFFAB40)
    "custom" -> Settings.shared.bridgeGlowCustom.takeIf { it != 0L }?.let { Color(it.toULong()) } ?: Color.White
    else -> art ?: fallback
}

/** Only the top of the surface glows. The remaining pixels retain the OLED background. */
@Composable
fun Modifier.ambientGlow(target: Color? = LocalAmbientGlow.current): Modifier {
    if (target == null) return this
    val tint = animateColorAsState(target, tween(850), label = "Ambient glow")
    return drawWithCache {
        val color = tint.value
        val depth = minOf(size.height * .86f, 380.dp.toPx())
        if (depth <= 0f || size.width <= 0f) return@drawWithCache onDrawBehind {}
        val shade = lerp(color, Color.Black, .28f)
        val light = lerp(color, Color.White, .18f)
        val wash = Brush.verticalGradient(listOf(color.copy(.19f), shade.copy(.08f), Color.Transparent), endY = depth)
        val left = Brush.radialGradient(listOf(color.copy(.26f), Color.Transparent),
            center = Offset(size.width * .18f, 0f), radius = depth * .81f)
        val right = Brush.radialGradient(listOf(light.copy(.14f), Color.Transparent),
            center = Offset(size.width * .93f, 0f), radius = depth * .65f)
        onDrawBehind {
            drawRect(wash)
            drawRect(left)
            drawRect(right)
        }
    }
}
