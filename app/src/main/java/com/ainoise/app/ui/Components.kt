package com.ainoise.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.app.data.mixDisplayName
import com.ainoise.dsp.AdaptationSettings
import kotlin.math.roundToInt

@Composable
fun pct(v: Float): String = stringResource(R.string.percent_format, (v * 100).roundToInt())

/** Nombre visible de una mezcla: el localizado si es de fábrica; si es del usuario, el que le puso. */
@Composable
fun mixTitle(name: String): String = LocalContext.current.mixDisplayName(name)

/** Resumen de una línea del modo adaptativo. */
@Composable
fun adaptiveSummary(settings: AdaptationSettings): String =
    if (settings.enabled) stringResource(R.string.adaptive_summary_on, pct(settings.sensitivity)) else stringResource(R.string.summary_off)

/** "Apagado" o "30 min": opción del temporizador de apagado. */
@Composable
fun timerOptionLabel(minutes: Int): String =
    if (minutes <= 0) stringResource(R.string.summary_off) else stringResource(R.string.unit_minutes_short, minutes)

/**
 * Slider con etiqueta y valor manual. Si [effective] no es null (modo adaptativo activo en esa capa) se
 * muestra además el valor que está sonando, como texto y como barra fina bajo el slider.
 */
@Composable
fun ParamSlider(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    effective: Float? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(
                if (effective != null) stringResource(R.string.param_value_playing, pct(value), pct(effective)) else pct(value),
                style = MaterialTheme.typography.labelMedium,
                color = if (effective != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(value = value, onValueChange = onChange, valueRange = 0f..1f)
        if (effective != null) {
            LinearProgressIndicator(
                progress = { effective.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = MaterialTheme.colorScheme.tertiary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}
