package com.ainoise.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ainoise.app.R
import com.ainoise.dsp.Presets

/**
 * Dos niveles: inicio (elegir mezcla) y editor (ajustar la actual). En cuál se está se guarda con
 * [rememberSaveable], así que sobrevive a la rotación y a volver desde segundo plano. Aquí viven lo que
 * comparten los dos: permisos, mensajes de error y el diálogo del micrófono.
 */
@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val playing by vm.isPlaying.collectAsState()
    val mix by vm.baseMix.collectAsState()
    val userMixes by vm.userMixes.collectAsState()
    val error by vm.error.collectAsState()

    val snackbar = remember { SnackbarHostState() }
    var editing by rememberSaveable { mutableStateOf(false) }
    var showMicRationale by remember { mutableStateOf(false) }
    var micDenied by remember { mutableStateOf(false) }
    var askedNotifications by remember { mutableStateOf(false) }

    BackHandler(enabled = editing) { editing = false }

    LaunchedEffect(error) {
        error?.let {
            snackbar.showSnackbar(context.getString(it))
            vm.clearError()
        }
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted) vm.updateSettings { it.copy(enabled = true) }
        vm.onMicPermissionResult()
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun onPlayPause() {
        if (!playing && !askedNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) // para la notificación de control; suena igual sin ella
        }
        vm.togglePlay()
    }

    val status = remember(mix, userMixes) { mixStatus(mix, userMixes, Presets.all) }

    Crossfade(targetState = editing, label = "pantalla") { isEditing ->
        if (isEditing) {
            EditorScreen(
                vm = vm,
                snackbar = snackbar,
                status = status,
                onBack = { editing = false },
                onPlayPause = ::onPlayPause,
                onToggleAdaptive = { on ->
                    micDenied = false
                    when {
                        !on -> vm.updateSettings { it.copy(enabled = false) }
                        vm.hasMicPermission() -> vm.updateSettings { it.copy(enabled = true) }
                        else -> showMicRationale = true
                    }
                },
                micDenied = micDenied,
            )
        } else {
            HomeScreen(
                vm = vm,
                snackbar = snackbar,
                status = status,
                onSelect = { chosen ->
                    // Tocar la que ya está cargada no descarta los cambios sin guardar; solo la pone a sonar.
                    if (chosen.name != mix.name) vm.loadMix(chosen)
                    if (!playing) onPlayPause()
                },
                onCreate = {
                    vm.newMix()
                    editing = true
                },
                onAdjust = { editing = true },
                onPlayPause = ::onPlayPause,
            )
        }
    }

    if (showMicRationale) {
        AlertDialog(
            onDismissRequest = { showMicRationale = false },
            title = { Text(stringResource(R.string.mic_permission_title)) },
            text = { Text(stringResource(R.string.mic_permission_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showMicRationale = false
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text(stringResource(R.string.action_continue)) }
            },
            dismissButton = { TextButton(onClick = { showMicRationale = false }) { Text(stringResource(R.string.action_not_now)) } },
        )
    }
}
