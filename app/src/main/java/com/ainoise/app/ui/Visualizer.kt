package com.ainoise.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

private const val BANDS = 48

/**
 * Espectro en tiempo real de la mezcla: ~48 bandas, una lectura por frame mientras suena, con suavizado temporal.
 * [visible] es el estado de la Activity (onStart/onStop), no el de la composición, que sigue viva con la pantalla apagada:
 * sin ella no se piden frames ni se lee el espectro.
 */
@Composable
fun SpectrumVisualizer(playing: Boolean, visible: Boolean, readSpectrum: (FloatArray) -> Unit, modifier: Modifier = Modifier) {
    val raw = remember { FloatArray(BANDS) }
    val smooth = remember { FloatArray(BANDS) }
    var frame by remember { mutableIntStateOf(0) }

    LaunchedEffect(playing, visible) {
        if (!visible) return@LaunchedEffect
        while (true) {
            androidx.compose.runtime.withFrameNanos { }
            if (playing) readSpectrum(raw) else raw.fill(0f)
            var active = false
            for (i in 0 until BANDS) {
                val s = smooth[i]
                val t = raw[i].coerceIn(0f, 1f)
                // sube rápido, baja despacio: así no parpadea
                smooth[i] = s + (t - s) * (if (t > s) 0.45f else 0.10f)
                if (smooth[i] > 0.003f) active = true
            }
            frame++
            if (!playing && !active) break // en pausa y ya a cero: deja de pedir frames
        }
    }

    val top = MaterialTheme.colorScheme.primary
    val bottom = MaterialTheme.colorScheme.primaryContainer
    val gap = with(LocalDensity.current) { 2.dp.toPx() }
    Canvas(modifier.fillMaxWidth().height(120.dp)) {
        @Suppress("UNUSED_VARIABLE") val invalidate = frame // lee el estado para redibujar en cada frame
        val barW = (size.width - gap * (BANDS - 1)) / BANDS
        val brush = Brush.verticalGradient(listOf(top, bottom), startY = 0f, endY = size.height)
        for (i in 0 until BANDS) {
            val h = (smooth[i] * size.height).coerceAtLeast(2f)
            drawRoundRect(
                brush = brush,
                topLeft = Offset(i * (barW + gap), size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2),
            )
        }
    }
}
