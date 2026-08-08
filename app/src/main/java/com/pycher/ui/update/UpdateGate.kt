package com.pycher.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.di.AppViewModelProvider

/**
 * Top-level self-update prompt. Mounted once in `PycherApp`; renders nothing until GitHub offers a newer
 * build, then walks the user through download (with a progress bar) and install. Dismissible.
 */
@Composable
fun UpdateGate(viewModel: UpdateViewModel = viewModel(factory = AppViewModelProvider.Factory)) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Re-check on every app foreground (not just first launch) — so the prompt appears without a restart.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.recheck() }
    val scheme = MaterialTheme.colorScheme
    when (val s = state) {
        UpdateState.Idle -> Unit

        is UpdateState.Available -> AlertDialog(
            onDismissRequest = viewModel::dismiss,
            containerColor = scheme.surfaceVariant,
            title = { Text("Update available", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
            text = {
                Column(modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    Text("Version ${s.update.versionName} is ready to install.", color = scheme.onSurface)
                    if (s.update.notes.isNotBlank()) {
                        Text(s.update.notes, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = viewModel::download) { Text("Update", color = scheme.onSurface, fontWeight = FontWeight.SemiBold) } },
            dismissButton = { TextButton(onClick = viewModel::dismiss) { Text("Later", color = scheme.onSurfaceVariant) } },
        )

        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = viewModel::cancelDownload,
            containerColor = scheme.surfaceVariant,
            title = { Text("Downloading update", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
            text = {
                Column {
                    val p = s.progress
                    if (p == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) // size unknown -> indeterminate
                    } else {
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        Text("${(p * 100).toInt()}%", color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = viewModel::cancelDownload) { Text("Cancel", color = scheme.onSurfaceVariant) } },
        )

        is UpdateState.NeedsPermission -> AlertDialog(
            onDismissRequest = viewModel::dismiss,
            containerColor = scheme.surfaceVariant,
            title = { Text("Allow updates", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
            text = {
                Text(
                    "Enable \"Install unknown apps\" for Pycher in the settings screen that just opened, then tap Update.",
                    color = scheme.onSurface,
                )
            },
            confirmButton = { TextButton(onClick = viewModel::download) { Text("Update", color = scheme.onSurface, fontWeight = FontWeight.SemiBold) } },
            dismissButton = { TextButton(onClick = viewModel::dismiss) { Text("Later", color = scheme.onSurfaceVariant) } },
        )

        is UpdateState.Failed -> AlertDialog(
            onDismissRequest = viewModel::dismiss,
            containerColor = scheme.surfaceVariant,
            title = { Text("Update failed", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.error) },
            text = { Text(s.message, color = scheme.onSurface) },
            confirmButton = { TextButton(onClick = viewModel::download) { Text("Retry", color = scheme.onSurface, fontWeight = FontWeight.SemiBold) } },
            dismissButton = { TextButton(onClick = viewModel::dismiss) { Text("Dismiss", color = scheme.onSurfaceVariant) } },
        )
    }
}
