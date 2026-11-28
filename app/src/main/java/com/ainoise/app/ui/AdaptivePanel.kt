package com.ainoise.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.dsp.AdaptationSettings
import com.ainoise.dsp.AmbientSnapshot
import kotlin.math.roundToInt

private const val MIN_GAP_DB = 5f

@Composable
fun AdaptivePanel(
    settings: AdaptationSettings,
    ambient: AmbientSnapshot,
    drive: Float,
    micActive: Boolean,
    @StringRes micMessage: Int?,
    playing: Boolean,
    onToggle: (Boolean) -> Unit,
    onChange: ((AdaptationSettings) -> AdaptationSettings) -> Unit,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
) {
    if (embedded) {
        AdaptiveContent(settings, ambient, drive, micActive, micMessage, playing, onToggle, onChange, Modifier.fillMaxWidth().then(modifier), showTitle = false)
        return
    }
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        AdaptiveContent(settings, ambient, drive, micActive, micMessage, playing, onToggle, onChange, Modifier.padding(16.dp), showTitle = true)
    }
}

@Composable
private fun AdaptiveContent(
    settings: AdaptationSettings,
    ambient: AmbientSnapshot,
    drive: Float,
    micActive: Boolean,
    @StringRes micMessage: Int?,
    playing: Boolean,
    onToggle: (Boolean) -> Unit,
    onChange: ((AdaptationSettings) -> AdaptationSettings) -> Unit,
    modifier: Modifier,
    showTitle: Boolean,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (showTitle) Text(stringResource(R.string.adaptive_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.adaptive_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = settings.enabled, onCheckedChange = onToggle, modifier = Modifier.padding(start = 12.dp))
        }
        if (micMessage != null && settings.enabled) {
            Text(stringResource(micMessage), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        if (settings.enabled) {
            Meter(ambient, drive, micActive, playing)

            SettingSlider(stringResource(R.string.adaptive_sensitivity), settings.sensitivity, 0f..1f, pct(settings.sensitivity)) { v ->
                onChange { it.copy(sensitivity = v) }
            }
            SettingSlider(stringResource(R.string.adaptive_quiet_level), settings.quietDb, -90f..-30f, stringResource(R.string.unit_db, settings.quietDb.roundToInt())) { v ->
                onChange { it.copy(quietDb = v, loudDb = maxOf(it.loudDb, v + MIN_GAP_DB)) }
            }
            SettingSlider(stringResource(R.string.adaptive_loud_level), settings.loudDb, -60f..0f, stringResource(R.string.unit_db, settings.loudDb.roundToInt())) { v ->
                onChange { it.copy(loudDb = v, quietDb = minOf(it.quietDb, v - MIN_GAP_DB)) }
            }
            SettingSlider(stringResource(R.string.adaptive_attack), settings.attackSeconds, 0.5f..20f, stringResource(R.string.unit_seconds_decimal, settings.attackSeconds)) { v ->
                onChange { it.copy(attackSeconds = v) }
            }
            SettingSlider(stringResource(R.string.adaptive_release), settings.releaseSeconds, 2f..60f, stringResource(R.string.unit_seconds_whole, settings.releaseSeconds)) { v ->
                onChange { it.copy(releaseSeconds = v) }
            }
        }
    }
}

@Composable
private fun SettingSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    text: String,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range)
    }
}

/** Medidor en vivo: nivel ambiente, reparto grave/medio/agudo y drive. */
@Composable
private fun Meter(ambient: AmbientSnapshot, drive: Float, micActive: Boolean, playing: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!micActive) {
            Text(
                stringResource(if (playing) R.string.adaptive_mic_idle else R.string.adaptive_press_play),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            MeterRow(stringResource(R.string.meter_ambient), stringResource(R.string.unit_db, ambient.levelDb.roundToInt()), (ambient.levelDb + 90f) / 90f)
            MeterRow(stringResource(R.string.meter_low), pct(ambient.lowShare), ambient.lowShare)
            MeterRow(stringResource(R.string.meter_mid), pct(ambient.midShare), ambient.midShare)
            MeterRow(stringResource(R.string.meter_high), pct(ambient.highShare), ambient.highShare)
            MeterRow(stringResource(R.string.meter_drive), pct(drive), drive, accent = true)
        }
    }
}

@Composable
private fun MeterRow(label: String, text: String, fraction: Float, accent: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = Modifier.weight(1.5f),
            color = if (accent) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(60.dp).padding(start = 8.dp),
        )
    }
}
