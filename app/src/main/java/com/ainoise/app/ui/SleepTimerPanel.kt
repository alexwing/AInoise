package com.ainoise.app.ui

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.app.audio.SleepTimer
import kotlinx.coroutines.delay

/** Tiempo que falta (ms) para [endsAt]; el reloj de 1 s solo corre con temporizador activo y la interfaz visible. */
@Composable
fun rememberRemainingMs(endsAt: Long, visible: Boolean): Long {
    var remaining by remember { mutableLongStateOf(0L) }
    LaunchedEffect(endsAt, visible) {
        if (endsAt == 0L || !visible) return@LaunchedEffect
        while (true) {
            remaining = SleepTimer.remainingMs(endsAt, SystemClock.elapsedRealtime())
            delay(1000L)
        }
    }
    return remaining
}

/**
 * Temporizador de apagado. El que cuenta es el controlador; aquí solo se elige y se muestra el tiempo restante,
 * y el reloj de la pantalla solo corre mientras la interfaz es visible. Con [showTitle] = false (dentro de una
 * sección plegable que ya tiene título) solo queda el estado.
 */
@Composable
fun SleepTimerPanel(
    minutes: Int,
    endsAt: Long,
    enabled: Boolean,
    visible: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
    val remaining = rememberRemainingMs(endsAt, visible)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (showTitle) Text(stringResource(R.string.timer_title), style = MaterialTheme.typography.labelLarge)
            val state = when {
                endsAt != 0L -> stringResource(R.string.status_timer_remaining, SleepTimer.format(remaining))
                !enabled -> stringResource(R.string.timer_available_while_playing)
                else -> ""
            }
            Text(state, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SleepTimer.OPTIONS_MIN.forEach { option ->
                FilterChip(
                    selected = option == minutes,
                    onClick = { onSelect(option) },
                    enabled = enabled,
                    label = { Text(timerOptionLabel(option)) },
                )
            }
        }
    }
}
