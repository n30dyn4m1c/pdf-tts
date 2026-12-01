package io.github.pdftts.playback

import android.content.Context
import android.util.Log
import io.github.pdftts.data.Settings
import io.github.pdftts.text.Segment
import io.github.pdftts.text.SpeechNormalizer
import io.github.pdftts.tts.EspeakDataInstaller
import io.github.pdftts.tts.Phonemizer
import io.github.pdftts.tts.SpeechEngine
import io.github.pdftts.tts.VoiceCatalog
import io.github.pdftts.tts.VoicePack
import io.github.pdftts.tts.VoiceRef
import io.github.pdftts.tts.VoiceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class PlaybackStatus { IDLE, LOADING_VOICE, BUFFERING, PLAYING, PAUSED, FINISHED, ERROR }

data class PlayerState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    /** Segment being read (or that will be read next when idle/paused). */
    val index: Int = 0,
    val segmentCount: Int = 0,
    val speed: Float = 1.0f,
    val voice: VoiceRef? = null,
    val errorMessage: String? = null,
) {
    /** True while audio is (about to be) produced. */
    val isActive: Boolean
        get() = status == PlaybackStatus.LOADING_VOICE || status == PlaybackStatus.BUFFERING ||
            status == PlaybackStatus.PLAYING

    /** True while there is a playback session the user can resume (drives the notification). */
    val hasSession: Boolean get() = isActive || status == PlaybackStatus.PAUSED
}

/**
 * Reads a list of [Segment]s aloud. Single source of truth for playback; the
 * UI and [PlaybackService] only observe [state] and call the control methods.
 *
 * Pipeline (one coroutine "session" per play/seek/speed/voice change):
 *
 *   synth thread:  segment i → normalize → phonemize → neural TTS → PCM ─┐
 *                                                    bounded channel (look-ahead)
 *   main thread:   PCM → AudioTrack (non-blocking) ← position ticker ────┘
 *
 * - Synthesis runs up to [PREFETCH_SEGMENTS] sentences ahead of playback, which
 *   hides model latency and absorbs slow sentences.
 * - All model calls happen on ONE dedicated thread (the engine is not thread-safe).
 * - All state changes happen on the main thread, so no locking is needed.
 * - Speed/voice changes restart the session at the current sentence, so they
 *   take effect immediately instead of after the prefetched audio.
 *
 * All public methods must be called on the main thread.
 */
class ReaderPlayer(
    private val context: Context,
    private val voices: VoiceRepository,
    private val settings: Settings,
    private val scope: CoroutineScope, // main-thread scope
) {
    private val synthDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tts-synth").apply { priority = Thread.NORM_PRIORITY + 1 }
    }.asCoroutineDispatcher()

    private val _state = MutableStateFlow(PlayerState(speed = settings.speed, voice = settings.voice))
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var segments: List<Segment> = emptyList()
    private var documentKey: String? = null
    private var session: Job? = null
    private var output: PcmAudioOutput? = null
    private val paused = MutableStateFlow(false)
    private var pausedByFocusLoss = false

    // Owned by the synth thread.
    private var engine: SpeechEngine? = null
    @Volatile private var loadedPackId: String? = null

    private val focus = AudioFocusHelper(context, object : AudioFocusHelper.Listener {
        override fun onFocusLost(transient: Boolean) {
            if (_state.value.isActive) {
                pause()
                pausedByFocusLoss = transient
            }
        }

        override fun onFocusRegained() {
            if (pausedByFocusLoss && _state.value.status == PlaybackStatus.PAUSED) play()
            pausedByFocusLoss = false
        }
    })

    /** Current sentence, for the notification. */
    fun segmentText(index: Int): String? = segments.getOrNull(index)?.text

    /** Loads a new document (stops any current playback). */
    fun setDocument(key: String, newSegments: List<Segment>, startIndex: Int) {
        cancelSession()
        focus.abandon()
        segments = newSegments
        documentKey = key
        _state.update {
            it.copy(
                status = PlaybackStatus.IDLE,
                index = startIndex.coerceIn(0, (newSegments.size - 1).coerceAtLeast(0)),
                segmentCount = newSegments.size,
                errorMessage = null,
            )
        }
    }

    fun play() {
        val s = _state.value
        if (segments.isEmpty()) return
        when {
            s.status == PlaybackStatus.PAUSED && session?.isActive == true -> resume()
            s.status == PlaybackStatus.FINISHED -> startSession(0)
            !s.isActive -> startSession(s.index)
        }
    }

    fun pause() {
        if (!_state.value.isActive) return
        paused.value = true
        output?.pause()
        pausedByFocusLoss = false
        _state.update { it.copy(status = PlaybackStatus.PAUSED) }
    }

    fun togglePlayPause() = if (_state.value.isActive) pause() else play()

    /** Ends the session (releases audio focus and the notification) but keeps the reading position. */
    fun stop() {
        cancelSession()
        focus.abandon()
        _state.update {
            it.copy(
                status = if (it.status == PlaybackStatus.ERROR) PlaybackStatus.ERROR else PlaybackStatus.IDLE,
            )
        }
    }

    fun seekTo(index: Int) {
        if (segments.isEmpty()) return
        val target = index.coerceIn(0, segments.lastIndex)
        if (_state.value.isActive) {
            startSession(target)
        } else {
            cancelSession()
            _state.update { it.copy(index = target, status = PlaybackStatus.IDLE, errorMessage = null) }
            savePosition(target)
        }
    }

    fun next() = seekTo(_state.value.index + 1)

    fun previous() = seekTo(_state.value.index - 1)

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        if (clamped == _state.value.speed) return
        settings.speed = clamped
        _state.update { it.copy(speed = clamped) }
        if (_state.value.isActive) startSession(_state.value.index)
    }

    fun setVoice(voice: VoiceRef) {
        if (voice == _state.value.voice) return
        settings.voice = voice
        _state.update { it.copy(voice = voice, errorMessage = null) }
        if (_state.value.isActive) startSession(_state.value.index)
    }

    /** Frees the model's native memory when nothing is playing (e.g. app sent to background). */
    fun releaseEngineIfIdle() {
        if (_state.value.hasSession) return
        scope.launch(synthDispatcher) {
            engine?.release()
            engine = null
            loadedPackId = null
        }
    }

    /** Must be called when the voice files of [packId] are deleted. */
    fun onVoiceDeleted(packId: String) {
        if (_state.value.voice?.packId == packId) stop()
        scope.launch(synthDispatcher) {
            if (engine?.pack?.id == packId) {
                engine?.release()
                engine = null
                loadedPackId = null
            }
        }
    }

    // ---------------------------------------------------------------------

    private fun resume() {
        if (!focus.request()) return
        paused.value = false
        output?.play()
        _state.update { it.copy(status = PlaybackStatus.PLAYING) }
    }

    private fun cancelSession() {
        session?.cancel()
        session = null
        paused.value = false
    }

    private fun startSession(from: Int) {
        val voice = _state.value.voice
        val pack = voice?.let { VoiceCatalog.pack(it.packId) }
        if (voice == null || pack == null || !voices.isInstalled(pack.id)) {
            fail("Choose an installed voice first (Voices screen).")
            return
        }
        if (!focus.request()) {
            fail("Another app is using audio (for example a phone call). Try again in a moment.")
            return
        }
        val previous = session
        paused.value = false
        pausedByFocusLoss = false
        val speed = _state.value.speed
        _state.update {
            it.copy(
                index = from,
                errorMessage = null,
                status = if (loadedPackId == pack.id) PlaybackStatus.BUFFERING else PlaybackStatus.LOADING_VOICE,
            )
        }
        session = scope.launch {
            previous?.cancelAndJoin() // make sure the old AudioTrack is released first
            runSession(from, pack, voice.speakerId, speed)
        }
    }

    private suspend fun runSession(from: Int, pack: VoicePack, speakerId: Int, speed: Float) {
        val engine = try {
            withContext(synthDispatcher) { obtainEngine(pack) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to load voice ${pack.id}", e)
            fail("Could not load the voice \"${pack.title}\". Try deleting and re-downloading it. (${e.message})")
            return
        }

        val out = PcmAudioOutput(engine.sampleRate)
        output = out
        val paragraphPauseFrames = engine.sampleRate * PARAGRAPH_PAUSE_MS / 1000
        val docSegments = segments
        try {
            coroutineScope {
                val chunks = Channel<SynthesizedSegment>(capacity = PREFETCH_SEGMENTS)
                val producerDone = AtomicBoolean(false) // set on the synth thread, read on main

                // Producer: synthesize ahead on the synth thread.
                launch(synthDispatcher) {
                    for (i in from until docSegments.size) {
                        val segment = docSegments[i]
                        val pcm = synthesizeSafely(engine, segment, speakerId, speed)
                        chunks.send(SynthesizedSegment(i, pcm, if (segment.endsParagraph) paragraphPauseFrames else 0))
                    }
                    chunks.close()
                }.invokeOnCompletion { producerDone.set(true) }

                // Position ticker: which sentence is audible + buffering indicator.
                val ticker = launch {
                    while (true) {
                        val audible = out.audibleSegment()
                        _state.update { st ->
                            val status = when {
                                paused.value -> PlaybackStatus.PAUSED
                                out.framesBuffered > 0 -> PlaybackStatus.PLAYING
                                producerDone.get() -> st.status
                                st.status == PlaybackStatus.LOADING_VOICE && audible == null -> st.status
                                else -> PlaybackStatus.BUFFERING
                            }
                            st.copy(index = audible ?: st.index, status = status)
                        }
                        audible?.let(::savePosition)
                        delay(TICK_MS)
                    }
                }

                out.play()
                for (chunk in chunks) {
                    out.write(chunk.index, chunk.samples, chunk.silenceFrames, paused)
                }
                out.drain(paused)
                ticker.cancel()
            }
            // Reached the end of the document.
            focus.abandon()
            savePosition(0)
            _state.update { it.copy(status = PlaybackStatus.FINISHED, index = docSegments.lastIndex) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Playback failed", e)
            focus.abandon()
            fail("Playback stopped: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            if (output === out) output = null
            out.release()
        }
    }

    /** One bad sentence (odd symbols, model hiccup) must not end the whole session. */
    private fun synthesizeSafely(engine: SpeechEngine, segment: Segment, speakerId: Int, speed: Float): FloatArray {
        val text = SpeechNormalizer.normalize(segment.text)
        if (text.isEmpty()) return FloatArray(0)
        return try {
            engine.synthesize(text, speakerId, speed)
        } catch (e: Exception) {
            Log.w(TAG, "Skipping segment ${segment.index} after synthesis error", e)
            FloatArray(0)
        }
    }

    /** Runs on the synth thread. Loads (or reuses) the engine for [pack]. */
    private fun obtainEngine(pack: VoicePack): SpeechEngine {
        engine?.let { current ->
            if (current.pack.id == pack.id) return current
            current.release()
            engine = null
            loadedPackId = null
        }
        Phonemizer.initialize(EspeakDataInstaller.ensureInstalled(context))
        val dir = voices.installDir(pack.id) ?: throw IOException("Voice is not installed")
        return SpeechEngine.load(pack, dir, SpeechEngine.recommendedThreads(pack.engine)).also {
            engine = it
            loadedPackId = pack.id
        }
    }

    private fun fail(message: String) {
        _state.update { it.copy(status = PlaybackStatus.ERROR, errorMessage = message) }
    }

    private var lastSavedIndex = -1
    private fun savePosition(index: Int) {
        val key = documentKey ?: return
        if (index == lastSavedIndex) return
        lastSavedIndex = index
        settings.savePosition(key, index)
    }

    private class SynthesizedSegment(val index: Int, val samples: FloatArray, val silenceFrames: Int)

    companion object {
        private const val TAG = "ReaderPlayer"
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f
        private const val PREFETCH_SEGMENTS = 3
        private const val PARAGRAPH_PAUSE_MS = 350
        private const val TICK_MS = 80L
    }
}
