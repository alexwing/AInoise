package com.ainoise.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ainoise.app.R
import com.ainoise.app.audio.SleepTimer
import com.ainoise.dsp.Mix
import com.ainoise.dsp.Presets

private val GridGap = 12.dp
private val MinCardWidth = 170.dp

/** Dos columnas como mínimo; más si el ancho da para tarjetas de al menos [MinCardWidth]. */
private fun columnsFor(width: Dp): Int = maxOf(2, ((width - 32.dp + GridGap) / (MinCardWidth + GridGap)).toInt())

/** Pantalla de inicio: elegir mezcla. Tocar una tarjeta la carga y la pone a sonar. */
@Composable
fun HomeScreen(
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    status: MixStatus,
    onSelect: (Mix) -> Unit,
    onCreate: () -> Unit,
    onAdjust: () -> Unit,
    onPlayPause: () -> Unit,
) {
    val userMixes by vm.userMixes.collectAsState()
    val mix by vm.baseMix.collectAsState()
    val playing by vm.isPlaying.collectAsState()
    val uiVisible by vm.uiVisible.collectAsState()
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    val frost = rememberFrostState()
    var barPx by remember { mutableIntStateOf(0) }
    val barHeight = with(LocalDensity.current) { barPx.toDp() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = barHeight)) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // La barra flota sobre la cuadrícula (que se ve difuminada a través de ella): la cuadrícula acaba sobre su altura medida.
            LazyVerticalGrid(
                columns = GridCells.Fixed(columnsFor(maxWidth)),
                modifier = Modifier.fillMaxSize().frostSource(frost),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = barHeight + 16.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(GridGap),
                verticalArrangement = Arrangement.spacedBy(GridGap),
            ) {
                item(key = "title", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(bottom = 4.dp)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.home_title), style = MaterialTheme.typography.headlineSmall)
                    }
                }
                item(key = "h-user", span = { GridItemSpan(maxLineSpan) }) { SectionHeader(stringResource(R.string.section_user_mixes)) }
                items(userMixes, key = { "u:${it.name}" }) { m ->
                    MixCard(
                        mix = m,
                        current = m.name == mix.name,
                        playing = playing,
                        visible = uiVisible,
                        onClick = { onSelect(m) },
                        onLongClick = { renaming = m.name },
                        menu = { MixCardMenu(m.name, onRename = { renaming = m.name }, onDelete = { deleting = m.name }) },
                    )
                }
                item(key = "create") { CreateMixCard(onCreate) }
                item(key = "h-factory", span = { GridItemSpan(maxLineSpan) }) { SectionHeader(stringResource(R.string.section_factory_mixes)) }
                items(Presets.all, key = { "f:${it.name}" }) { m ->
                    MixCard(
                        mix = m,
                        current = m.name == mix.name,
                        playing = playing,
                        visible = uiVisible,
                        onClick = { onSelect(m) },
                    )
                }
            }
            NowPlayingBar(
                vm, mixTitle(mix.name), status.modified, playing, uiVisible, onAdjust, onPlayPause,
                frost = frost,
                modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { barPx = it.height },
            )
        }
    }

    renaming?.let { old ->
        NameDialog(
            title = stringResource(R.string.rename_mix_title),
            initial = old,
            onConfirm = { vm.renameUserMix(old, it); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { name ->
        ConfirmDeleteDialog(
            name = name,
            onConfirm = { vm.deleteUserMix(name); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp),
    )
}

/** Barra fija «sonando ahora»: mezcla actual, estado o tiempo del temporizador, «Ajustar» y play/pausa. */
@Composable
private fun NowPlayingBar(
    vm: MainViewModel,
    name: String,
    modified: Boolean,
    playing: Boolean,
    visible: Boolean,
    onAdjust: () -> Unit,
    onPlayPause: () -> Unit,
    frost: FrostState,
    modifier: Modifier = Modifier,
) {
    val interrupted by vm.interrupted.collectAsState()
    val timerEndsAt by vm.timerEndsAt.collectAsState()
    val remaining = rememberRemainingMs(timerEndsAt, visible)

    val status = when {
        interrupted -> stringResource(R.string.status_paused_other_app)
        timerEndsAt != 0L -> stringResource(R.string.status_timer_remaining, SleepTimer.format(remaining))
        playing -> stringResource(R.string.status_playing)
        else -> stringResource(R.string.status_paused)
    }
    val detail = if (modified && !interrupted) stringResource(R.string.status_modified_suffix, status) else status

    Box(modifier.fillMaxWidth().frostedBackground(frost, MaterialTheme.colorScheme.background, lineAtTop = true)) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    detail,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (interrupted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onAdjust, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.action_adjust))
            }
            FilledIconButton(onClick = onPlayPause, modifier = Modifier.padding(start = 4.dp).size(56.dp)) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (playing) R.string.action_pause else R.string.action_play),
                    modifier = Modifier.size(30.dp),
                )
            }
        }
    }
}
