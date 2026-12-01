package io.github.pdftts.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.pdftts.PdfTtsApplication
import io.github.pdftts.data.DocumentState
import io.github.pdftts.playback.PlaybackService
import io.github.pdftts.playback.PlayerState
import io.github.pdftts.tts.PackState
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoicePack
import io.github.pdftts.tts.VoiceRef
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Thin adapter between the Compose UI and the app-scoped components. Holds no
 * important state of its own: document, playback and voice state live in
 * [io.github.pdftts.AppContainer] so they survive Activity recreation and are
 * shared with [PlaybackService].
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as PdfTtsApplication).container
    private val player = container.player
    private val voices = container.voices
    private val documents = container.documents
    private val settings = container.settings

    val documentState: StateFlow<DocumentState> = documents.state
    val playerState: StateFlow<PlayerState> = player.state
    val packStates: StateFlow<Map<String, PackState>> = voices.states

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** One-off messages shown as snackbars. */
    val messages: SharedFlow<String> = _messages

    init {
        // When the selected voice is missing (first launch, or it was deleted), pick an installed one.
        viewModelScope.launch {
            voices.states.collect { ensureUsableVoiceSelected() }
        }
    }

    // --- Documents ---------------------------------------------------------

    fun openDocument(uri: Uri) {
        // Keep read access across app restarts so "Continue reading" works.
        runCatching {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        documents.open(uri)
    }

    /** Last document, if we still have permission to read it. */
    fun lastDocument(): Pair<Uri, String>? {
        val (uriString, title) = settings.lastDocument ?: return null
        val uri = Uri.parse(uriString)
        val granted = getApplication<Application>().contentResolver.persistedUriPermissions
            .any { it.uri == uri && it.isReadPermission }
        return if (granted) uri to title else null
    }

    fun dismissDocumentError() = documents.dismissError()

    // --- Playback ----------------------------------------------------------

    fun togglePlayPause() {
        val wasActive = player.state.value.isActive
        player.togglePlayPause()
        if (!wasActive && player.state.value.hasSession) PlaybackService.start(getApplication())
    }

    fun stop() = player.stop()
    fun next() = player.next()
    fun previous() = player.previous()
    fun seekTo(index: Int) = player.seekTo(index)
    fun setSpeed(speed: Float) = player.setSpeed(speed)
    fun setVoice(voice: VoiceRef) = player.setVoice(voice)

    // --- Voices ------------------------------------------------------------

    fun installedVoices(): List<VoiceRef> = voices.installedVoices()

    fun download(pack: VoicePack) = voices.download(pack)

    fun cancelDownload(pack: VoicePack) = voices.cancel(pack.id)

    fun deleteVoice(pack: VoicePack) {
        player.onVoiceDeleted(pack.id)
        voices.delete(pack.id)
    }

    fun importVoice(uri: Uri) {
        viewModelScope.launch {
            try {
                _messages.emit("Importing voice… this can take a minute")
                val pack = voices.importArchive(uri)
                _messages.emit("Installed ${pack.title}")
            } catch (e: Exception) {
                _messages.emit("Import failed: ${e.message}")
            }
        }
    }

    private fun ensureUsableVoiceSelected() {
        val installed = voices.installedVoices()
        val current = player.state.value.voice
        if (current != null && current in installed) return
        val replacement = installed.firstOrNull { it == VoiceCatalog.DEFAULT } ?: installed.firstOrNull() ?: return
        player.setVoice(replacement)
    }
}
