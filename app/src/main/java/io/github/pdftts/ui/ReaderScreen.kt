package io.github.pdftts.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pdftts.R
import io.github.pdftts.data.DocumentState
import io.github.pdftts.data.LoadedDocument
import io.github.pdftts.playback.PlaybackStatus
import io.github.pdftts.playback.PlayerState
import io.github.pdftts.playback.ReaderPlayer
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoiceRef
import kotlin.math.roundToInt

/** Main screen: open a PDF, see its text with the current sentence highlighted, control playback. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(viewModel: MainViewModel, onOpenVoices: () -> Unit) {
    val documentState by viewModel.documentState.collectAsStateWithLifecycle()
    val player by viewModel.playerState.collectAsStateWithLifecycle()
    val packStates by viewModel.packStates.collectAsStateWithLifecycle()
    val installedVoices = remember(packStates) { viewModel.installedVoices() }
    val snackbar = remember { SnackbarHostState() }

    val openPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.openDocument(uri)
    }
    // Android 13+: the playback notification (with its controls) needs permission. Reading works without it.
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val onPlayPause = {
        if (MainActivity.needsNotificationPermission && !askedNotifications) {
            askedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        viewModel.togglePlayPause()
    }

    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = (documentState as? DocumentState.Ready)?.document?.title
                            ?: stringResource(R.string.app_name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = { openPdf.launch(arrayOf("application/pdf")) }) {
                        Icon(painterResource(R.drawable.ic_folder_open), stringResource(R.string.open_pdf))
                    }
                    IconButton(onClick = onOpenVoices) {
                        Icon(painterResource(R.drawable.ic_voice), stringResource(R.string.voices))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (installedVoices.isEmpty()) NoVoiceBanner(onOpenVoices)

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (val state = documentState) {
                    DocumentState.None -> EmptyState(
                        lastDocument = remember { viewModel.lastDocument() },
                        onOpen = { openPdf.launch(arrayOf("application/pdf")) },
                        onResume = { viewModel.openDocument(it) },
                    )
                    is DocumentState.Loading -> LoadingState(state)
                    is DocumentState.Error -> ErrorState(
                        message = state.message,
                        onOpen = { openPdf.launch(arrayOf("application/pdf")) },
                        onDismiss = viewModel::dismissDocumentError,
                    )
                    is DocumentState.Ready -> DocumentText(state.document, player, onSeek = viewModel::seekTo)
                }
            }

            val ready = documentState as? DocumentState.Ready
            if (ready != null) {
                ControlPanel(
                    document = ready.document,
                    player = player,
                    installedVoices = installedVoices,
                    onPlayPause = onPlayPause,
                    onStop = viewModel::stop,
                    onNext = viewModel::next,
                    onPrevious = viewModel::previous,
                    onSeek = viewModel::seekTo,
                    onSpeed = viewModel::setSpeed,
                    onVoice = viewModel::setVoice,
                    onManageVoices = onOpenVoices,
                )
            }
        }
    }
}

@Composable
private fun NoVoiceBanner(onOpenVoices: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.no_voice_installed), Modifier.weight(1f))
            Button(onClick = onOpenVoices) { Text(stringResource(R.string.get_voices)) }
        }
    }
}

@Composable
private fun EmptyState(
    lastDocument: Pair<android.net.Uri, String>?,
    onOpen: () -> Unit,
    onResume: (android.net.Uri) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.ic_folder_open), null,
            Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.empty_hint),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpen) { Text(stringResource(R.string.open_pdf)) }
        if (lastDocument != null) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { onResume(lastDocument.first) }) {
                Text(
                    stringResource(R.string.continue_reading, lastDocument.second),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun LoadingState(state: DocumentState.Loading) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.pageCount > 0) {
            LinearProgressIndicator(
                progress = { state.pagesDone.toFloat() / state.pageCount },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.extracting_pages, state.pagesDone, state.pageCount))
        } else {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.opening))
        }
    }
}

@Composable
private fun ErrorState(message: String, onOpen: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
            Button(onClick = onOpen) { Text(stringResource(R.string.open_another)) }
        }
    }
}

/** The document as a list of sentences; the audible one is highlighted and kept on screen. Tap to jump. */
@Composable
private fun DocumentText(document: LoadedDocument, player: PlayerState, onSeek: (Int) -> Unit) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (player.index - 2).coerceAtLeast(0))
    val current = player.index

    // Follow the reading position, unless the user is scrolling around.
    LaunchedEffect(current) {
        if (listState.isScrollInProgress) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: 0
        val last = visible.lastOrNull()?.index ?: 0
        if (current < first || current > last - 1) listState.animateScrollToItem((current - 2).coerceAtLeast(0))
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (document.pagesWithoutText > 0) {
            item(key = "warning") {
                Text(
                    stringResource(R.string.pages_without_text, document.pagesWithoutText, document.pageCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }
        itemsIndexed(document.segments, key = { _, s -> s.index }) { _, segment ->
            val isCurrent = segment.index == current
            val pageBreak = segment.index > 0 && document.segments[segment.index - 1].page != segment.page
            if (pageBreak) PageDivider(segment.page)
            Text(
                text = segment.text,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isCurrent) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                        RoundedCornerShape(6.dp),
                    )
                    .clickable { onSeek(segment.index) }
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .padding(bottom = if (segment.endsParagraph) 10.dp else 0.dp),
            )
        }
    }
}

@Composable
private fun PageDivider(page: Int) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f))
        Text(
            stringResource(R.string.page_n, page + 1),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        HorizontalDivider(Modifier.weight(1f))
    }
}

@Composable
private fun ControlPanel(
    document: LoadedDocument,
    player: PlayerState,
    installedVoices: List<VoiceRef>,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Int) -> Unit,
    onSpeed: (Float) -> Unit,
    onVoice: (VoiceRef) -> Unit,
    onManageVoices: () -> Unit,
) {
    val segments = document.segments
    // Cumulative character counts for a time-remaining estimate (~15 chars/s at 1x for these voices).
    val charsBefore = remember(document) {
        val acc = IntArray(segments.size + 1)
        segments.forEachIndexed { i, s -> acc[i + 1] = acc[i] + s.text.length }
        acc
    }

    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            StatusLine(player)

            // --- progress / seek ---
            var dragging by remember { mutableStateOf<Float?>(null) }
            val lastIndex = (segments.size - 1).coerceAtLeast(1)
            Slider(
                value = dragging ?: player.index.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { onSeek(it.roundToInt()) }
                    dragging = null
                },
                valueRange = 0f..lastIndex.toFloat(),
                modifier = Modifier.semantics { contentDescription = "Reading position" },
            )
            val shownIndex = (dragging?.roundToInt() ?: player.index).coerceIn(0, segments.lastIndex)
            val remainingSeconds =
                (charsBefore.last() - charsBefore[shownIndex]) / (CHARS_PER_SECOND * player.speed)
            Row(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.page_of, segments[shownIndex].page + 1, document.pageCount),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${(shownIndex + 1) * 100 / segments.size}% · ${formatDuration(remainingSeconds.toInt())} left",
                    style = MaterialTheme.typography.labelMedium,
                )
            }

            // --- transport ---
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onStop) { Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.stop)) }
                IconButton(onClick = onPrevious) {
                    Icon(painterResource(R.drawable.ic_skip_previous), stringResource(R.string.previous))
                }
                val busy = player.status == PlaybackStatus.LOADING_VOICE
                FilledIconButton(
                    onClick = onPlayPause,
                    modifier = Modifier.size(64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(),
                ) {
                    when {
                        busy -> CircularProgressIndicator(
                            Modifier.size(28.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp,
                        )
                        player.isActive -> Icon(
                            painterResource(R.drawable.ic_pause), stringResource(R.string.pause), Modifier.size(36.dp),
                        )
                        else -> Icon(
                            painterResource(R.drawable.ic_play), stringResource(R.string.play), Modifier.size(36.dp),
                        )
                    }
                }
                IconButton(onClick = onNext) {
                    Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next))
                }
                Spacer(Modifier.width(48.dp)) // balances the stop button
            }

            // --- voice + speed ---
            Row(verticalAlignment = Alignment.CenterVertically) {
                VoicePicker(player.voice, installedVoices, onVoice, onManageVoices, Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                SpeedControl(player.speed, onSpeed, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatusLine(player: PlayerState) {
    val text = when (player.status) {
        PlaybackStatus.LOADING_VOICE -> stringResource(R.string.status_loading_voice)
        PlaybackStatus.BUFFERING -> stringResource(R.string.status_buffering)
        PlaybackStatus.FINISHED -> stringResource(R.string.status_finished)
        PlaybackStatus.ERROR -> player.errorMessage ?: stringResource(R.string.status_error)
        else -> null
    } ?: return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (player.status == PlaybackStatus.ERROR) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

@Composable
private fun VoicePicker(
    selected: VoiceRef?,
    installed: List<VoiceRef>,
    onVoice: (VoiceRef) -> Unit,
    onManageVoices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(painterResource(R.drawable.ic_voice), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                selected?.let { VoiceCatalog.speaker(it)?.name } ?: stringResource(R.string.choose_voice),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            installed.forEach { ref ->
                val speaker = VoiceCatalog.speaker(ref) ?: return@forEach
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(speaker.name, fontWeight = if (ref == selected) FontWeight.Bold else FontWeight.Normal)
                            Text(speaker.description, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    onClick = {
                        expanded = false
                        onVoice(ref)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.manage_voices)) },
                onClick = {
                    expanded = false
                    onManageVoices()
                },
            )
        }
    }
}

@Composable
private fun SpeedControl(speed: Float, onSpeed: (Float) -> Unit, modifier: Modifier = Modifier) {
    var dragging by remember { mutableFloatStateOf(Float.NaN) }
    val shown = if (dragging.isNaN()) speed else dragging
    Column(modifier) {
        Text(
            stringResource(R.string.speed_value, shown),
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(
            value = shown,
            onValueChange = { dragging = (it * 10).roundToInt() / 10f },
            onValueChangeFinished = {
                if (!dragging.isNaN()) onSpeed(dragging)
                dragging = Float.NaN
            },
            valueRange = ReaderPlayer.MIN_SPEED..ReaderPlayer.MAX_SPEED,
            steps = ((ReaderPlayer.MAX_SPEED - ReaderPlayer.MIN_SPEED) * 10).roundToInt() - 1,
            modifier = Modifier.semantics { contentDescription = "Reading speed" },
        )
    }
}

private const val CHARS_PER_SECOND = 15f

private fun formatDuration(totalSeconds: Int): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m} min"
        else -> "<1 min"
    }
}

/** Shows how a [PackState] reads in the UI; shared with the voices screen. */
internal fun PackState.label(): String = when (this) {
    PackState.NotInstalled -> "Not installed"
    is PackState.Downloading -> fraction?.let { "Downloading… ${(it * 100).roundToInt()}%" } ?: "Downloading…"
    PackState.Installing -> "Installing…"
    PackState.Installed -> "Installed"
    is PackState.Failed -> "Failed: $message"
}
