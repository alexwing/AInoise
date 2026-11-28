package com.ainoise.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.app.data.soundTypeLabelRes
import com.ainoise.dsp.SoundType
import kotlinx.coroutines.launch

/** Editor de la mezcla actual: cabecera con atrás y guardado, visualizador, volumen, capas y ajustes plegables. */
@Composable
fun EditorScreen(
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    status: MixStatus,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onToggleAdaptive: (Boolean) -> Unit,
    micDenied: Boolean,
) {
    val playing by vm.isPlaying.collectAsState()
    val mix by vm.baseMix.collectAsState()
    val settings by vm.settings.collectAsState()
    val uiVisible by vm.uiVisible.collectAsState()
    val timerMinutes by vm.timerMinutes.collectAsState()
    val timerEndsAt by vm.timerEndsAt.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saveDialog by rememberSaveable { mutableStateOf(false) }

    fun save() {
        if (status.isUser && status.modified) {
            val name = vm.saveCurrentAs(mix.name)
            scope.launch { snackbar.showSnackbar(context.getString(R.string.mix_saved, name)) }
        } else {
            saveDialog = true
        }
    }

    val frost = rememberFrostState()
    var headerPx by remember { mutableIntStateOf(0) }
    val headerHeight = with(LocalDensity.current) { headerPx.toDp() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
        // La cabecera flota sobre la lista (que se ve difuminada a través de ella): la lista empieza bajo su altura medida.
        LazyColumn(
            Modifier.fillMaxSize().frostSource(frost),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = headerHeight + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "visualizer") {
                SpectrumVisualizer(playing = playing, visible = uiVisible, readSpectrum = vm::readSpectrum)
            }
            item(key = "master") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(onClick = onPlayPause, modifier = Modifier.size(76.dp)) {
                        Icon(
                            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(if (playing) R.string.action_pause else R.string.action_play),
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.editor_master_volume), style = MaterialTheme.typography.labelLarge)
                            Text(pct(mix.masterVolume), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Slider(value = mix.masterVolume, onValueChange = vm::setMasterVolume)
                    }
                }
            }

            if (mix.layers.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.editor_empty_mix),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(mix.layers, key = { it.id }) { layer ->
                // El valor efectivo se lee aquí dentro para que el 5 Hz del modo adaptativo solo recomponga las tarjetas.
                val effective by vm.effectiveMix.collectAsState()
                val micActive by vm.micActive.collectAsState()
                LayerCard(
                    layer = layer,
                    effective = if (settings.enabled && micActive && layer.adaptive) effective.layers.firstOrNull { it.id == layer.id } else null,
                    onChange = { change -> vm.updateLayer(layer.id, change) },
                    onRemove = { vm.removeLayer(layer.id) },
                )
            }

            item(key = "add-title") {
                Text(stringResource(R.string.editor_add_sound), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            item(key = "add-chips") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoundType.entries.forEach { type ->
                        AssistChip(
                            onClick = { vm.addLayer(type) },
                            label = { Text(stringResource(soundTypeLabelRes(type))) },
                            leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        )
                    }
                }
            }

            item(key = "timer") {
                CollapsibleSection(stringResource(R.string.timer_title), timerOptionLabel(timerMinutes)) {
                    SleepTimerPanel(
                        minutes = timerMinutes,
                        endsAt = timerEndsAt,
                        enabled = playing,
                        visible = uiVisible,
                        onSelect = vm::setSleepTimer,
                        showTitle = false,
                    )
                }
            }
            item(key = "adaptive") {
                CollapsibleSection(stringResource(R.string.adaptive_title), adaptiveSummary(settings)) {
                    AdaptiveSection(vm = vm, playing = playing, onToggle = onToggleAdaptive, micDenied = micDenied)
                }
            }
        }
        EditorHeader(
            vm, status, mixTitle(mix.name), onBack, onSave = ::save, onSaveAs = { saveDialog = true },
            frost = frost,
            modifier = Modifier.align(Alignment.TopCenter).onSizeChanged { headerPx = it.height },
        )
        }
    }

    if (saveDialog) {
        NameDialog(
            title = stringResource(R.string.save_dialog_title),
            initial = mixTitle(mix.name),
            onConfirm = { name ->
                val finalName = vm.saveCurrentAs(name)
                saveDialog = false
                scope.launch { snackbar.showSnackbar(context.getString(R.string.mix_saved, finalName)) }
            },
            onDismiss = { saveDialog = false },
        )
    }
}

@Composable
private fun EditorHeader(
    vm: MainViewModel,
    status: MixStatus,
    name: String,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onSaveAs: () -> Unit,
    frost: FrostState,
    modifier: Modifier = Modifier,
) {
    val interrupted by vm.interrupted.collectAsState()
    val note = when {
        interrupted -> stringResource(R.string.status_paused_other_app)
        status.unsaved -> stringResource(R.string.editor_note_unsaved)
        status.modified -> stringResource(R.string.editor_note_modified)
        else -> null
    }
    // El fondo esmerilado cubre también la zona de la barra de estado; solo el contenido respeta su inset.
    Column(
        modifier.fillMaxWidth().frostedBackground(frost, MaterialTheme.colorScheme.background)
            .statusBarsPadding().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.editor_back)) }
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (note != null) {
                    Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        }
        Row(Modifier.padding(start = 12.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(onClick = onSave, enabled = status.dirty, modifier = Modifier.height(40.dp)) {
                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.action_save))
            }
            OutlinedButton(onClick = onSaveAs, modifier = Modifier.height(40.dp)) { Text(stringResource(R.string.action_save_as)) }
        }
    }
}

/** Sección plegada por defecto: el título y un resumen de una línea siempre a la vista. */
@Composable
private fun CollapsibleSection(title: String, summary: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    val expandedState = stringResource(if (expanded) R.string.section_expanded else R.string.section_collapsed)
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = expandedState }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { content() }
        }
    }
}

/** Aislada para que las lecturas de 5 Hz (ambiente, drive) solo recompongan el panel. */
@Composable
private fun AdaptiveSection(vm: MainViewModel, playing: Boolean, onToggle: (Boolean) -> Unit, micDenied: Boolean) {
    val settings by vm.settings.collectAsState()
    val ambient by vm.ambient.collectAsState()
    val drive by vm.drive.collectAsState()
    val micActive by vm.micActive.collectAsState()
    val micMessage by vm.micMessage.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AdaptivePanel(
            settings = settings,
            ambient = ambient,
            drive = drive,
            micActive = micActive,
            micMessage = micMessage,
            playing = playing,
            onToggle = onToggle,
            onChange = vm::updateSettings,
            embedded = true,
        )
        if (micDenied) {
            Text(
                stringResource(R.string.mic_denied_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
