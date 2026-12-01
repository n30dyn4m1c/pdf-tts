package io.github.pdftts.tts

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.io.IOException

/**
 * A loaded neural voice model (sherpa-onnx + ONNX Runtime, CPU).
 *
 * NOT thread-safe: [ReaderPlayer][io.github.pdftts.playback.ReaderPlayer]
 * confines every call to one dedicated thread. Loading takes ~0.5–2 s and
 * ~100–200 MB of native memory, so only one engine is kept alive at a time.
 */
class SpeechEngine private constructor(
    val pack: VoicePack,
    private val tts: OfflineTts,
) {
    val sampleRate: Int = tts.sampleRate()
    private val numSpeakers: Int = tts.numSpeakers().coerceAtLeast(1)

    /** espeak voice from model metadata ("en-us", "en" for British Piper voices, ...). */
    private val modelLanguage: String = tts.lang().ifBlank { "en-us" }

    /**
     * Synthesizes one segment.
     *
     * @param speed 1.0 = normal. Implemented by the model's duration predictor
     *   (length scale), so pitch stays natural at any speed.
     * @return mono float PCM in [-1, 1] at [sampleRate]; empty if nothing speakable.
     */
    fun synthesize(text: String, speakerId: Int, speed: Float): FloatArray {
        val speaker = pack.speakers.firstOrNull { it.id == speakerId }
        val phonemes = Phonemizer.phonemize(text, speaker?.espeakVoice ?: modelLanguage)
        if (phonemes.isEmpty()) return FloatArray(0)
        val config = GenerationConfig(
            sid = speakerId.coerceIn(0, numSpeakers - 1),
            speed = speed,
            phonemeCodepoints = phonemes,
        )
        // Text is ignored when phonemeCodepoints is set.
        return tts.generateWithConfig("", config).samples
    }

    fun release() = tts.release()

    companion object {
        /**
         * @param modelDir an installed pack directory (see [VoiceRepository])
         * @param threads ONNX Runtime intra-op threads
         */
        fun load(pack: VoicePack, modelDir: File, threads: Int): SpeechEngine {
            val model = VoiceArchiveExtractor.findModelFile(modelDir)
                ?: throw IOException("No .onnx model in $modelDir")
            val tokens = File(modelDir, "tokens.txt").absolutePath

            val modelConfig = when (pack.engine) {
                EngineType.PIPER_VITS -> OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(model = model.absolutePath, tokens = tokens),
                    numThreads = threads,
                )
                EngineType.KOKORO -> OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = model.absolutePath,
                        voices = File(modelDir, "voices.bin").absolutePath,
                        tokens = tokens,
                    ),
                    numThreads = threads,
                )
            }
            // maxNumSentences = 1: each espeak sentence is a separate inference, bounding memory use.
            val config = OfflineTtsConfig(model = modelConfig, maxNumSentences = 1)
            // The constructor throws IllegalArgumentException when the native side rejects the model.
            return SpeechEngine(pack, OfflineTts(assetManager = null, config = config))
        }

        /** Thread count: Piper is light; Kokoro benefits from more cores. Capped to leave the UI responsive. */
        fun recommendedThreads(engine: EngineType): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return when (engine) {
                EngineType.PIPER_VITS -> cores.coerceIn(1, 2)
                EngineType.KOKORO -> (cores - 2).coerceIn(2, 4)
            }
        }
    }
}
