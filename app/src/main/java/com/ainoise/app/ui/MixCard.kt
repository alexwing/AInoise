package com.ainoise.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.app.data.soundTypeLabel
import com.ainoise.dsp.Mix
import com.ainoise.dsp.SoundType
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

private val CardShape = RoundedCornerShape(20.dp)
private val CardMinHeight = 156.dp

/** Una vuelta completa de la animación de la tarjeta que suena: muy lenta, nada que llame la atención. */
private const val PHASE_PERIOD_MS = 90_000f

/** Se repinta unas 20 veces por segundo: a este ritmo de movimiento no se nota y se gasta menos batería. */
private const val PHASE_STEP_MS = 50L

/**
 * Fase [0, 1) de la animación lenta. Solo avanza (y pide frames) mientras [running]; si no, no hay ninguna
 * corrutina de fotogramas y quien la lea no se redibuja.
 */
@Composable
private fun rememberSlowPhase(running: Boolean): FloatState {
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var prev = -1L
        while (true) {
            withFrameNanos { now ->
                if (prev >= 0L) phase.floatValue = (phase.floatValue + (now - prev) / 1_000_000f / PHASE_PERIOD_MS) % 1f
                prev = now
            }
            delay(PHASE_STEP_MS)
        }
    }
    return phase
}

/**
 * Tarjeta de una mezcla. [current] la marca como la seleccionada; [playing] y [visible] (Activity en pantalla)
 * deciden si se anima: solo lo hace la que suena y mientras se ve.
 * [menu] es un hueco (esquina superior derecha) para las acciones de las mezclas propias.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MixCard(
    mix: Mix,
    current: Boolean,
    playing: Boolean,
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    menu: (@Composable () -> Unit)? = null,
) {
    val base = remember(mix) { blendMixColor(mix) }
    val type = remember(mix) { dominantType(mix) }
    val context = LocalContext.current
    val emptyText = stringResource(R.string.mix_empty)
    val summary = remember(mix, LocalConfiguration.current) { mixSoundsSummary(mix, emptyText) { context.soundTypeLabel(it) } }
    val animating = current && playing && visible
    val phase = rememberSlowPhase(animating)

    val top = remember(base) { Color(shiftColor(base, 0xFFFFFFFF.toInt(), 0.12f)) }
    val bottom = remember(base) { Color(shiftColor(base, 0xFF000000.toInt(), 0.35f)) }
    val textColor = Color(CARD_TEXT_COLOR)
    val border = if (current) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
    val status = when {
        current && playing -> stringResource(R.string.status_playing)
        current -> stringResource(R.string.mix_card_selected)
        else -> null
    }

    Box(modifier.fillMaxWidth().heightIn(min = CardMinHeight).clip(CardShape).border(border, CardShape)) {
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.verticalGradient(listOf(top, bottom)))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .semantics { if (status != null) stateDescription = status },
        ) {
            if (type != null) {
                Canvas(Modifier.fillMaxSize()) { drawMotif(type, phase.floatValue, Color.White) }
            }
            // Velo oscuro bajo el texto: da el contraste mínimo sobre cualquier color de la paleta.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.4f to Color.Black.copy(alpha = TEXT_SCRIM_ALPHA),
                        1f to Color.Black.copy(alpha = TEXT_SCRIM_ALPHA),
                    ),
                ),
            )
        }
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 12.dp, top = 56.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                mixTitle(mix.name),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                summary,
                style = MaterialTheme.typography.labelMedium,
                color = textColor.copy(alpha = 0.85f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (status != null) {
            Row(
                Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black.copy(alpha = 0.35f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PlayingBars(phase, textColor)
                Text(status, style = MaterialTheme.typography.labelSmall, color = textColor)
            }
        }
        if (menu != null) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { menu() }
    }
}

/** Vueltas por ciclo de fase de cada barra (7 a 10 en 90 s: un movimiento cada 9-13 s). */
private val BAR_LAPS = intArrayOf(7, 10, 8)

/** Tres barras pequeñas; se mueven con la fase lenta y quedan quietas si no hay animación. */
@Composable
private fun PlayingBars(phase: FloatState, color: Color) {
    Canvas(Modifier.size(width = 12.dp, height = 12.dp)) {
        val p = phase.floatValue
        val barW = size.width / 5f
        for (i in 0 until 3) {
            val h = size.height * (0.4f + 0.6f * (0.5f + 0.5f * sin((p * BAR_LAPS[i] + i * 0.3f) * 2f * PI.toFloat())))
            drawRoundRect(
                color = color,
                topLeft = Offset(i * barW * 2f, size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f),
            )
        }
    }
}

/** Menú de tres puntos de las mezclas propias. */
@Composable
fun MixCardMenu(name: String, onRename: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = 0.3f), contentColor = Color(CARD_TEXT_COLOR)),
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.mix_card_more_options, name))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { open = false; onRename() })
            DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) }, onClick = { open = false; onDelete() })
        }
    }
}

/** La tarjeta «Crear mezcla»: borde discontinuo y sin degradado, para que no se confunda con una mezcla. */
@Composable
fun CreateMixCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val line = MaterialTheme.colorScheme.outline
    Box(
        modifier.fillMaxWidth().heightIn(min = CardMinHeight).clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                color = line,
                cornerRadius = CornerRadius(20.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14.dp.toPx(), 10.dp.toPx()))),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(12.dp)) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Text(stringResource(R.string.create_mix_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(R.string.create_mix_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// --- Motivos ---
// Dibujos de poco contraste (alfa bajo) y deterministas: la misma mezcla se ve siempre igual.
// [phase] solo desplaza los trazos, en múltiplos enteros de vuelta, así que el bucle no da saltos.

/** Número pseudoaleatorio estable en [0, 1) para el elemento [i] y la "semilla" [salt]. */
private fun unit(i: Int, salt: Int): Float {
    var h = (i + 1) * 73856093 xor (salt * 19349663)
    h = h xor (h ushr 15)
    h *= -2048144789
    h = h xor (h ushr 13)
    return (h and 0xFFFF) / 65536f
}

private fun DrawScope.drawMotif(type: SoundType, phase: Float, ink: Color) {
    when (type) {
        SoundType.RAIN -> drawRain(phase, ink)
        SoundType.WAVES -> drawWaves(phase, ink)
        SoundType.WIND -> drawWind(phase, ink)
        SoundType.UNDERWATER -> drawBubbles(phase, ink)
        SoundType.WHITE -> drawGrain(phase, ink, count = 90, radius = 1.0f)
        SoundType.PINK -> drawGrain(phase, ink, count = 60, radius = 1.5f)
        SoundType.BROWN -> drawGrain(phase, ink, count = 36, radius = 2.4f)
        SoundType.CITY -> drawCity(phase, ink)
        SoundType.CARS -> drawCars(phase, ink)
        SoundType.CROWD -> drawCrowd(phase, ink)
        SoundType.FOOTSTEPS -> drawFootsteps(phase, ink)
        SoundType.ENGINE -> drawEngine(phase, ink)
        SoundType.BRIDGE -> drawBridge(phase, ink)
        SoundType.CRICKETS -> drawCrickets(phase, ink)
        SoundType.BIRDS -> drawBirds(phase, ink)
        SoundType.FROGS -> drawFrogs(phase, ink)
        SoundType.BOWLS -> drawBowls(phase, ink)
        SoundType.CHIMES -> drawChimes(phase, ink)
        SoundType.PAD -> drawAurora(phase, ink)
    }
}

private fun DrawScope.drawRain(phase: Float, ink: Color) {
    val len = size.minDimension * 0.14f
    for (i in 0 until 26) {
        val x = unit(i, 1) * size.width
        val y = ((unit(i, 2) + phase * (1 + i % 3)) % 1f) * (size.height + len) - len
        drawLine(
            color = ink.copy(alpha = 0.10f + 0.08f * unit(i, 3)),
            start = Offset(x, y),
            end = Offset(x - len * 0.3f, y + len),
            strokeWidth = 1.5f * density,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawWaves(phase: Float, ink: Color) {
    val steps = 28
    for (j in 0 until 4) {
        val baseY = size.height * (0.22f + 0.17f * j)
        val amp = size.height * 0.035f
        val path = Path()
        for (s in 0..steps) {
            val x = size.width * s / steps
            val y = baseY + amp * sin((x / size.width * 1.5f + phase * (1 + j % 2) + j * 0.17f) * 2f * PI.toFloat())
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink.copy(alpha = 0.10f + 0.03f * j), style = Stroke(width = 1.8f * density, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawWind(phase: Float, ink: Color) {
    val segment = size.width * 0.55f
    for (j in 0 until 5) {
        val baseY = size.height * (0.16f + 0.14f * j)
        val x0 = ((unit(j, 4) + phase * (1 + j % 2)) % 1f) * (size.width + segment) - segment
        val path = Path()
        for (s in 0..16) {
            val x = x0 + segment * s / 16
            val y = baseY + size.height * 0.03f * sin((x / size.width * 1.2f + j * 0.3f) * 2f * PI.toFloat())
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink.copy(alpha = 0.10f + 0.02f * j), style = Stroke(width = 1.6f * density, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawBubbles(phase: Float, ink: Color) {
    for (i in 0 until 12) {
        val r = (3f + 7f * unit(i, 5)) * density
        val rise = (unit(i, 6) + phase * (1 + i % 2)) % 1f
        val y = size.height * (1f - rise) + r
        val x = unit(i, 7) * size.width + sin((phase * (1 + i % 3) + unit(i, 8)) * 2f * PI.toFloat()) * size.width * 0.02f
        drawCircle(ink.copy(alpha = 0.10f + 0.06f * unit(i, 9)), radius = r, center = Offset(x, y), style = Stroke(width = 1.2f * density))
    }
}

private fun DrawScope.drawGrain(phase: Float, ink: Color, count: Int, radius: Float) {
    for (i in 0 until count) {
        drawCircle(
            color = ink.copy(alpha = 0.06f + 0.10f * unit(i, 12)),
            radius = radius * density,
            center = Offset(((unit(i, 10) + phase) % 1f) * size.width, ((unit(i, 11) + phase) % 1f) * size.height),
        )
    }
}

/** Skyline bajo con líneas de luces horizontales que se desplazan. */
private fun DrawScope.drawCity(phase: Float, ink: Color) {
    val n = 10
    val bw = size.width / n
    for (i in 0 until n) {
        val top = size.height * (0.35f + 0.25f * unit(i, 20))
        drawRect(
            color = ink.copy(alpha = 0.12f),
            topLeft = Offset(i * bw, top),
            size = Size(bw, size.height - top),
            style = Stroke(width = 1f * density),
        )
    }
    val seg = size.width * 0.07f
    for (j in 0 until 3) {
        val y = size.height * (0.70f + 0.10f * j)
        val x0 = ((unit(j, 22) + phase * (1 + j % 2)) % 1f) * (size.width + seg) - seg
        drawLine(
            color = ink.copy(alpha = 0.14f),
            start = Offset(x0, y),
            end = Offset(x0 + seg, y),
            strokeWidth = 2f * density,
            cap = StrokeCap.Round,
        )
    }
}

/** Briznas de hierba con puntos que parpadean. */
private fun DrawScope.drawCrickets(phase: Float, ink: Color) {
    for (i in 0 until 14) {
        val x = unit(i, 40) * size.width
        val tipY = size.height * (0.55f + 0.4f * unit(i, 41))
        val tipX = x + (unit(i, 42) - 0.5f) * size.width * 0.04f
        drawLine(
            color = ink.copy(alpha = 0.10f + 0.05f * unit(i, 43)),
            start = Offset(x, size.height),
            end = Offset(tipX, tipY),
            strokeWidth = 1.5f * density,
            cap = StrokeCap.Round,
        )
    }
    for (k in 0 until 8) {
        val wave = 0.5f + 0.5f * sin((phase * (2 + k % 3) + unit(k, 45)) * 2f * PI.toFloat())
        drawCircle(
            color = ink.copy(alpha = 0.08f + 0.16f * wave),
            radius = 1.8f * density,
            center = Offset(unit(k, 44) * size.width, size.height * (0.1f + 0.5f * unit(k, 46))),
        )
    }
}

/** Pequeñas «v» de pájaros en vuelo que aletean. */
private fun DrawScope.drawBirds(phase: Float, ink: Color) {
    for (i in 0 until 5) {
        val x = ((unit(i, 50) + phase * (1 + i % 2)) % 1f) * size.width
        val y = size.height * (0.12f + 0.5f * unit(i, 51))
        val span = size.width * (0.035f + 0.02f * unit(i, 52))
        val flap = span * 0.6f * (0.5f + 0.5f * sin((phase * (2 + i % 2) + unit(i, 53)) * 2f * PI.toFloat()))
        val path = Path().apply {
            moveTo(x - span, y - flap)
            lineTo(x, y)
            lineTo(x + span, y - flap)
        }
        drawPath(path, ink.copy(alpha = 0.14f), style = Stroke(width = 1.6f * density, cap = StrokeCap.Round))
    }
}

/** Nenúfares (elipses) con ondas que se expanden desde cada uno. */
private fun DrawScope.drawFrogs(phase: Float, ink: Color) {
    for (i in 0 until 4) {
        val cx = unit(i, 60) * size.width
        val cy = size.height * (0.25f + 0.6f * unit(i, 61))
        val rx = size.width * (0.06f + 0.04f * unit(i, 62))
        val ry = rx * 0.45f
        val rip = (unit(i, 63) + phase) % 1f
        val k = 1f + 2f * rip
        drawOval(
            color = ink.copy(alpha = 0.14f * (1f - rip)),
            topLeft = Offset(cx - rx * k, cy - ry * k),
            size = Size(2f * rx * k, 2f * ry * k),
            style = Stroke(width = 1.2f * density),
        )
        drawOval(
            color = ink.copy(alpha = 0.14f),
            topLeft = Offset(cx - rx, cy - ry),
            size = Size(2f * rx, 2f * ry),
            style = Stroke(width = 1.4f * density),
        )
    }
}

/** Círculos concéntricos que se expanden desde dos puntos, como un cuenco al sonar. */
private fun DrawScope.drawBowls(phase: Float, ink: Color) {
    val maxR = size.minDimension * 0.5f
    for (i in 0 until 2) {
        val cx = size.width * (0.3f + 0.4f * unit(i, 70))
        val cy = size.height * (0.3f + 0.4f * unit(i, 71))
        for (k in 0 until 3) {
            val rip = (k / 3f + unit(i, 72) + phase) % 1f
            drawCircle(
                color = ink.copy(alpha = 0.16f * (1f - rip)),
                radius = maxR * rip + 1f,
                center = Offset(cx, cy),
                style = Stroke(width = 1.2f * density),
            )
        }
    }
}

/** Líneas colgantes de distinta longitud que oscilan como campanillas de viento. */
private fun DrawScope.drawChimes(phase: Float, ink: Color) {
    val n = 7
    for (i in 0 until n) {
        val x = size.width * (i + 0.5f) / n
        val len = size.height * (0.35f + 0.4f * unit(i, 80))
        val sway = sin((phase * (1 + i % 3) + unit(i, 81)) * 2f * PI.toFloat()) * size.width * 0.012f
        drawLine(
            color = ink.copy(alpha = 0.16f),
            start = Offset(x, size.height * 0.05f),
            end = Offset(x + sway, size.height * 0.05f + len),
            strokeWidth = 1.2f * density,
            cap = StrokeCap.Round,
        )
    }
}

/** Bandas anchas y lentas tipo aurora. */
private fun DrawScope.drawAurora(phase: Float, ink: Color) {
    val steps = 24
    for (j in 0 until 3) {
        val baseY = size.height * (0.2f + 0.2f * j)
        val amp = size.height * 0.08f
        val path = Path()
        for (s in 0..steps) {
            val x = size.width * s / steps
            val y = baseY + amp * sin((x / size.width + phase * (1 + j % 2) + j * 0.25f) * 2f * PI.toFloat())
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink.copy(alpha = 0.06f + 0.02f * j), style = Stroke(width = size.height * 0.10f, cap = StrokeCap.Round))
    }
}

/** Dos faros con su estela, pasando de izquierda a derecha por tres carriles. */
private fun DrawScope.drawCars(phase: Float, ink: Color) {
    val trail = size.width * 0.12f
    val gap = size.height * 0.06f
    for (i in 0 until 3) {
        val x = ((unit(i, 90) + phase * (1 + i % 2)) % 1f) * (size.width + trail) - trail
        val y = size.height * (0.3f + 0.22f * i)
        drawLine(
            color = ink.copy(alpha = 0.10f),
            start = Offset(x - trail, y),
            end = Offset(x, y),
            strokeWidth = 2f * density,
            cap = StrokeCap.Round,
        )
        drawCircle(ink.copy(alpha = 0.22f), radius = 2.2f * density, center = Offset(x, y - gap / 2))
        drawCircle(ink.copy(alpha = 0.22f), radius = 2.2f * density, center = Offset(x, y + gap / 2))
    }
}

/** Cuatro siluetas (cabeza y hombros) que se balancean ligeramente, a distinta altura de vuelta. */
private fun DrawScope.drawCrowd(phase: Float, ink: Color) {
    val r = size.minDimension * 0.11f
    val headR = r * 0.45f
    for (k in 0 until 4) {
        val cx = size.width * (0.14f + 0.24f * k) + (unit(k, 91) - 0.5f) * size.width * 0.05f
        val bob = sin((phase * (1 + k % 2) + unit(k, 92)) * 2f * PI.toFloat()) * size.height * 0.02f
        val shoulderY = size.height * 0.92f + bob
        val alpha = 0.14f + 0.06f * unit(k, 93)
        drawArc(
            color = ink.copy(alpha = alpha),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx - r, shoulderY - r),
            size = Size(2f * r, 2f * r),
        )
        drawCircle(ink.copy(alpha = alpha), radius = headR, center = Offset(cx, shoulderY - r - headR * 1.2f))
    }
}

/** Dos huellas alternas que avanzan por el suelo; el patrón se repite cada vuelta. */
private fun DrawScope.drawFootsteps(phase: Float, ink: Color) {
    val n = 6
    val step = size.width * 0.16f
    val span = n * step
    val origin = (size.width - span) / 2f
    val fw = size.minDimension * 0.10f
    val fh = size.minDimension * 0.22f
    for (i in 0 until n) {
        val x = origin + ((i * step - phase * 2f * step) % span + span) % span
        val y = size.height * (if (i % 2 == 0) 0.38f else 0.62f)
        drawOval(
            color = ink.copy(alpha = 0.16f),
            topLeft = Offset(x - fw / 2f, y - fh / 2f),
            size = Size(fw, fh),
        )
    }
}

/** Núcleo que pulsa, un anillo fijo y ondas concéntricas que salen de él. */
private fun DrawScope.drawEngine(phase: Float, ink: Color) {
    val c = Offset(size.width * 0.5f, size.height * 0.5f)
    val r0 = size.minDimension * 0.07f
    val r1 = size.minDimension * 0.2f
    val pulse = 0.5f + 0.5f * sin(phase * 2f * PI.toFloat())
    drawCircle(ink.copy(alpha = 0.16f + 0.10f * pulse), radius = r0 * (0.9f + 0.2f * pulse), center = c)
    drawCircle(ink.copy(alpha = 0.16f), radius = r1, center = c, style = Stroke(width = 1.6f * density))
    for (k in 0 until 3) {
        val rip = (k / 3f + phase) % 1f
        drawCircle(
            color = ink.copy(alpha = 0.14f * (1f - rip)),
            radius = r1 + (size.minDimension * 0.5f - r1) * rip,
            center = c,
            style = Stroke(width = 1.2f * density),
        )
    }
}

/** Pantalla de consola con tres barras que suben y bajan, como indicadores de un puente de mando. */
private fun DrawScope.drawBridge(phase: Float, ink: Color) {
    val left = size.width * 0.2f
    val top = size.height * 0.22f
    val w = size.width * 0.6f
    val h = size.height * 0.56f
    drawRoundRect(
        color = ink.copy(alpha = 0.16f),
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(6f * density),
        style = Stroke(width = 1.4f * density),
    )
    val barW = w * 0.14f
    val bottom = top + h * 0.88f
    for (j in 0 until 3) {
        val x = left + w * (2 * j + 1) / 6f - barW / 2f
        val level = 0.5f + 0.5f * sin((phase * (1 + j % 2) + unit(j, 96)) * 2f * PI.toFloat())
        val barH = h * (0.25f + 0.55f * level)
        drawRoundRect(
            color = ink.copy(alpha = 0.18f),
            topLeft = Offset(x, bottom - barH),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(2f * density),
        )
    }
}
