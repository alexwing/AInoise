package com.ainoise.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.app.data.soundTypeLabelRes
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.ParamRange

/**
 * Tarjeta de una capa. [effective] es la capa tal como suena ahora (la que ha movido el modo adaptativo);
 * solo se pasa cuando el modo adaptativo está en marcha y la capa participa.
 */
@Composable
fun LayerCard(
    layer: LayerConfig,
    effective: LayerConfig?,
    onChange: ((LayerConfig) -> LayerConfig) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(layer.id) { mutableStateOf(false) }
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(soundTypeLabelRes(layer.type)), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { onChange { it.copy(muted = !it.muted) } }) {
                    Icon(
                        if (layer.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = stringResource(if (layer.muted) R.string.layer_unmute else R.string.layer_mute),
                        tint = if (layer.muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.layer_remove)) }
            }
            ParamSlider(stringResource(R.string.param_volume), layer.volume, { v -> onChange { it.copy(volume = v) } }, effective = effective?.volume)
            ParamSlider(stringResource(R.string.param_intensity), layer.intensity, { v -> onChange { it.copy(intensity = v) } }, effective = effective?.intensity)
            ParamSlider(stringResource(R.string.param_frequency), layer.tone, { v -> onChange { it.copy(tone = v) } }, effective = effective?.tone)

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = layer.adaptive, onCheckedChange = { on -> onChange { it.copy(adaptive = on) } })
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.layer_adaptive), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = stringResource(if (expanded) R.string.layer_hide_ranges else R.string.layer_show_ranges),
                    )
                }
            }
            AnimatedVisibility(expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RangeParam(stringResource(R.string.range_volume), layer.volumeRange) { r -> onChange { it.copy(volumeRange = r) } }
                    RangeParam(stringResource(R.string.range_intensity), layer.intensityRange) { r -> onChange { it.copy(intensityRange = r) } }
                    RangeParam(stringResource(R.string.range_frequency), layer.toneRange) { r -> onChange { it.copy(toneRange = r) } }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangeParam(label: String, range: ParamRange, onChange: (ParamRange) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(
                stringResource(R.string.range_format, pct(range.min), pct(range.max)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RangeSlider(
            value = range.min..range.max,
            onValueChange = { r -> onChange(ParamRange(r.start.coerceIn(0f, 1f), r.endInclusive.coerceIn(0f, 1f))) },
            valueRange = 0f..1f,
        )
    }
}
