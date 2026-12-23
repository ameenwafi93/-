package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import kotlin.math.sin

@Composable
fun LiveWaveformVisualizer(
    isRunning: Boolean,
    isPaused: Boolean,
    audioLevel: Float,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val muted = MaterialTheme.colorScheme.outline

    val smoothedLevel by animateFloatAsState(
        targetValue = if (isRunning && !isPaused) audioLevel.coerceIn(0.08f, 1f) else 0.06f,
        animationSpec = tween(durationMillis = 120),
        label = "rmsLevel"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "wavePhase")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
    ) {
        val barCount = 28
        val totalW = size.width
        val totalH = size.height
        val slotW = totalW / barCount
        val barW = (slotW * 0.52f).coerceAtLeast(3.dp.toPx())
        val centerY = totalH / 2f

        val activeBrush = Brush.verticalGradient(
            colors = listOf(primary, tertiary, secondary)
        )

        for (i in 0 until barCount) {
            val normPos = i.toFloat() / (barCount - 1)
            val envelope = sin(normPos * Math.PI).toFloat().coerceIn(0.25f, 1f)
            val waveOsc = if (isRunning && !isPaused) {
                (0.55f + 0.45f * sin(phase + i * 0.55f)).coerceIn(0.15f, 1f)
            } else {
                0.22f
            }
            val barH = (totalH * 0.88f * envelope * waveOsc * (0.3f + 0.7f * smoothedLevel))
                .coerceAtLeast(4.dp.toPx())
            val x = i * slotW + (slotW - barW) / 2f
            val y = centerY - barH / 2f

            if (isRunning && !isPaused) {
                drawRoundRect(
                    brush = activeBrush,
                    topLeft = Offset(x, y),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                )
            } else {
                drawRoundRect(
                    color = muted.copy(alpha = 0.55f),
                    topLeft = Offset(x, y),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                )
            }
        }
    }
}
