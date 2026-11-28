package com.ainoise.app.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Efecto esmerilado sin librerías: el contenido desplazable (frostSource) se graba en una GraphicsLayer; la barra
// (frostedBackground) dibuja esa capa desplazada a su sitio, desenfocada con un RenderEffect (API 31+), y encima
// un velo del color de fondo. Todo ocurre en la fase de dibujo: no hay recomposición por frame.

/** Capa del contenido de origen y dónde está en pantalla, para alinear lo que se ve a través de la barra. */
class FrostState internal constructor(internal val layer: GraphicsLayer) {
    internal var sourceX = 0f
    internal var sourceY = 0f
}

@Composable
fun rememberFrostState(): FrostState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { FrostState(layer) }
}

/** Marca el contenido que se verá difuminado a través de la barra. */
fun Modifier.frostSource(state: FrostState): Modifier = this
    .onGloballyPositioned {
        val p = it.positionInRoot()
        state.sourceX = p.x
        state.sourceY = p.y
    }
    .drawWithContent {
        state.layer.record { this@drawWithContent.drawContent() }
        drawLayer(state.layer)
    }

/**
 * Fondo esmerilado de una barra que flota sobre el contenido de [state]. Con API < 31 no hay desenfoque y solo
 * queda el velo, casi opaco para que el texto siga leyéndose. [lineAtTop] pone la línea tenue en el borde superior
 * (barra inferior) en vez de en el inferior (cabecera).
 */
@Composable
fun Modifier.frostedBackground(
    state: FrostState,
    scrim: Color,
    blurRadius: Dp = 14.dp,
    lineAtTop: Boolean = false,
): Modifier {
    val blurLayer = rememberGraphicsLayer()
    val origin = remember { FloatArray(2) }
    val radiusPx = with(LocalDensity.current) { blurRadius.toPx() }
    val lineWidth = with(LocalDensity.current) { 1.dp.toPx() }
    val blur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val veil = scrim.copy(alpha = if (blur) 0.5f else 0.94f)
    val line = Color.White.copy(alpha = 0.08f)
    return this
        .onGloballyPositioned {
            val p = it.positionInRoot()
            origin[0] = p.x
            origin[1] = p.y
        }
        .drawWithContent {
            if (blur) {
                blurLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                blurLayer.record {
                    // Fondo opaco primero: la capa de origen es transparente donde no hay nada, y sin él el
                    // contenido nítido de debajo se seguiría viendo a través del desenfoque.
                    drawRect(scrim.copy(alpha = 1f))
                    clipRect {
                        translate(state.sourceX - origin[0], state.sourceY - origin[1]) { drawLayer(state.layer) }
                    }
                }
                // El desenfoque se sale de los límites de la capa: se recorta a la barra.
                clipRect { drawLayer(blurLayer) }
            }
            drawRect(veil)
            drawRect(line, topLeft = Offset(0f, if (lineAtTop) 0f else size.height - lineWidth), size = Size(size.width, lineWidth))
            drawContent()
        }
}
