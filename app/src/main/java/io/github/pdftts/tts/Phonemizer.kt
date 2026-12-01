package io.github.pdftts.tts

import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import java.io.File

/**
 * Text → IPA phonemes via piper-phonemize (espeak-ng).
 *
 * Since sherpa-onnx 2.x the TTS runtime no longer bundles espeak-ng; English
 * models instead take pre-phonemized input (`GenerationConfig.phonemeCodepoints`).
 * Using espeak's rule-based G2P means *every* word gets pronounced, including
 * names and jargon that would be silently dropped by a fixed lexicon.
 *
 * espeak-ng keeps global state and is not thread-safe, hence the synchronization.
 */
object Phonemizer {
    private var initializedDir: String? = null

    @Synchronized
    fun initialize(dataDir: File) {
        if (initializedDir == dataDir.absolutePath) return
        val rc = piperPhonemizeInitialize(dataDir.absolutePath)
        check(rc >= 0) { "Could not initialize espeak-ng (code $rc) from $dataDir" }
        initializedDir = dataDir.absolutePath
    }

    /**
     * @param voice espeak voice, e.g. "en-us" or "en-gb"
     * @return one IntArray of phoneme code points per sentence espeak detected (empty sentences removed)
     */
    @Synchronized
    fun phonemize(text: String, voice: String): Array<IntArray> {
        check(initializedDir != null) { "Phonemizer.initialize() was not called" }
        val result = piperPhonemizeText(text, voice) ?: error("espeak-ng failed to phonemize the text")
        try {
            return (0 until result.numSentences)
                .map { result.getPhonemes(it) }
                .filter { it.isNotEmpty() }
                .toTypedArray()
        } finally {
            result.close()
        }
    }
}
