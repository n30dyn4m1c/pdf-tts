package io.github.pdftts.data

import android.net.Uri
import android.util.Log
import io.github.pdftts.pdf.PdfLoadException
import io.github.pdftts.pdf.PdfTextExtractor
import io.github.pdftts.playback.ReaderPlayer
import io.github.pdftts.text.Segment
import io.github.pdftts.text.SentenceSegmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A PDF ready to be read aloud. */
data class LoadedDocument(
    /** Stable key for saving the reading position (the content URI). */
    val key: String,
    val title: String,
    val pageCount: Int,
    val segments: List<Segment>,
    /** Pages with no extractable text (scanned images, blank pages). */
    val pagesWithoutText: Int,
)

sealed interface DocumentState {
    data object None : DocumentState
    data class Loading(val pagesDone: Int, val pageCount: Int) : DocumentState
    data class Ready(val document: LoadedDocument) : DocumentState
    data class Error(val message: String) : DocumentState
}

/**
 * Owns the currently open document. Lives in the application scope (not a
 * ViewModel) so that the text shown in the UI and the text being read by the
 * background service always agree, even after the Activity is recreated.
 */
class DocumentRepository(
    private val extractor: PdfTextExtractor,
    private val player: ReaderPlayer,
    private val settings: Settings,
    private val scope: CoroutineScope, // main-thread scope
) {
    private val _state = MutableStateFlow<DocumentState>(DocumentState.None)
    val state: StateFlow<DocumentState> = _state.asStateFlow()
    private var loadJob: Job? = null

    val currentTitle: String?
        get() = (_state.value as? DocumentState.Ready)?.document?.title

    fun open(uri: Uri) {
        loadJob?.cancel()
        player.stop()
        _state.value = DocumentState.Loading(0, 0)
        loadJob = scope.launch {
            try {
                val pdf = extractor.extract(uri) { done, total ->
                    _state.value = DocumentState.Loading(done, total)
                }
                val segments = withContext(Dispatchers.Default) {
                    SentenceSegmenter.segmentDocument(pdf.paragraphs)
                }
                if (segments.isEmpty()) throw PdfLoadException("No readable text found in this PDF.")
                val key = uri.toString()
                val doc = LoadedDocument(key, pdf.title, pdf.pageCount, segments, pdf.pagesWithoutText)
                player.setDocument(key, segments, settings.position(key))
                settings.lastDocument = key to pdf.title
                _state.value = DocumentState.Ready(doc)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PdfLoadException) {
                _state.value = DocumentState.Error(e.message ?: "Could not open this PDF.")
            } catch (e: OutOfMemoryError) {
                _state.value = DocumentState.Error("This PDF is too large to process on this device.")
            } catch (e: Exception) {
                Log.e("DocumentRepository", "Failed to open $uri", e)
                _state.value = DocumentState.Error("Could not open this PDF: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun dismissError() {
        if (_state.value is DocumentState.Error) _state.value = DocumentState.None
    }
}
