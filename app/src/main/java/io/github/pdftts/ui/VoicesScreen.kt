package io.github.pdftts.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pdftts.R
import io.github.pdftts.tts.EngineType
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoicePack
import io.github.pdftts.tts.VoiceRef

/**
 * Lists the voice catalog with download / cancel / delete, plus "Import from
 * file" for installing a pack without internet on the phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicesScreen(viewModel: MainViewModel, onBack: () -> Unit) {
    val packStates by viewModel.packStates.collectAsStateWithLifecycle()
    val player by viewModel.playerState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf<VoicePack?>(null) }

    val importArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importVoice(uri)
    }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.voices)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(stringResource(R.string.voices_intro), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    importArchive.launch(arrayOf("application/x-bzip2", "application/x-bzip", "application/octet-stream", "*/*"))
                }) { Text(stringResource(R.string.import_from_file)) }
            }
            items(VoiceCatalog.packs, key = { it.id }) { pack ->
                VoicePackCard(
                    pack = pack,
                    state = packStates[pack.id] ?: PackState.NotInstalled,
                    selected = player.voice,
                    onDownload = { viewModel.download(pack) },
                    onCancel = { viewModel.cancelDownload(pack) },
                    onDelete = { confirmDelete = pack },
                    onSelect = { viewModel.setVoice(it) },
                )
            }
        }
    }

    confirmDelete?.let { pack ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.delete_voice_title, pack.title)) },
            text = { Text(stringResource(R.string.delete_voice_text, pack.downloadSizeMb)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteVoice(pack)
                    confirmDelete = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun VoicePackCard(
    pack: VoicePack,
    state: PackState,
    selected: VoiceRef?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSelect: (VoiceRef) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pack.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (pack.recommended) {
                    AssistChip(onClick = {}, label = { Text(stringResource(R.string.recommended)) })
                }
            }
            Text(pack.description, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${pack.downloadSizeMb} MB · ${if (pack.engine == EngineType.KOKORO) "Kokoro" else "Piper"} · " +
                    "Licence: ${pack.license}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))

            when (state) {
                is PackState.Downloading -> {
                    val fraction = state.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(state.label(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    }
                }
                PackState.Installing -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(state.label(), style = MaterialTheme.typography.bodySmall)
                }
                PackState.Installed -> {
                    // Multi-speaker packs (Kokoro) list their voices; tap to select.
                    pack.speakers.forEach { speaker ->
                        val ref = VoiceRef(pack.id, speaker.id)
                        val isSelected = ref == selected
                        TextButton(onClick = { onSelect(ref) }) {
                            Text(
                                (if (isSelected) "✓ " else "") + speaker.name +
                                    if (pack.speakers.size > 1) " — ${speaker.description}" else "",
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDelete) {
                            Icon(painterResource(R.drawable.ic_delete), null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.delete))
                        }
                    }
                }
                PackState.NotInstalled, is PackState.Failed -> {
                    if (state is PackState.Failed) {
                        Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                    }
                    Button(onClick = onDownload) {
                        Icon(painterResource(R.drawable.ic_download), null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.download_size, pack.downloadSizeMb))
                    }
                }
            }
        }
    }
}
