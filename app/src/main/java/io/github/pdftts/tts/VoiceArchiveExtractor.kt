package io.github.pdftts.tts

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Extracts a sherpa-onnx TTS model archive (`<pack-id>/...` inside a .tar.bz2).
 *
 * Only the files the engine needs (ONNX models, tokens, voice embeddings,
 * model card / license) are written. The bundled `espeak-ng-data/` folder
 * (~18 MB per voice) is skipped: the app ships one shared, English-only copy.
 *
 * Pure JVM code; covered by unit tests.
 */
object VoiceArchiveExtractor {

    private val keepExtensions = setOf("onnx", "txt", "bin", "json")
    private val keepNames = setOf("MODEL_CARD", "LICENSE", "README.md")

    /**
     * @param input a .tar.bz2 stream (not closed by this method)
     * @param destDir directory that receives the pack's files (flattened, without the top-level folder)
     * @param checkCancelled called regularly; throw from it to abort
     * @return the archive's top-level folder name, i.e. the pack id
     */
    fun extract(input: InputStream, destDir: File, checkCancelled: () -> Unit = {}): String {
        destDir.mkdirs()
        val destCanonical = destDir.canonicalFile
        var topLevel: String? = null
        var filesWritten = 0

        val tar = TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(input, 1 shl 16)))
        while (true) {
            checkCancelled()
            val entry = tar.nextEntry ?: break
            val parts = entry.name.trimStart('.', '/').split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) continue

            val root = parts[0]
            if (topLevel == null) topLevel = root
            if (root != topLevel) throw IOException("Not a voice pack: archive contains several top-level folders")

            // Only direct children of the top-level folder; nested folders (espeak-ng-data, dict, ...) are skipped.
            if (entry.isDirectory || parts.size != 2) continue
            val name = parts[1]
            if (!shouldKeep(name)) continue

            val out = File(destDir, name)
            // Defense in depth against path traversal ("zip slip").
            if (out.canonicalFile.parentFile != destCanonical) throw IOException("Illegal entry: ${entry.name}")
            out.outputStream().buffered(1 shl 16).use { sink ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = tar.read(buffer)
                    if (n < 0) break
                    sink.write(buffer, 0, n)
                    checkCancelled()
                }
            }
            filesWritten++
        }
        if (topLevel == null || filesWritten == 0) throw IOException("The archive is empty or not a voice pack")
        return topLevel
    }

    private fun shouldKeep(name: String): Boolean =
        name in keepNames || name.substringAfterLast('.', "") in keepExtensions

    /** Checks that an installed directory has everything [SpeechEngine] needs. */
    fun isCompleteInstall(dir: File, engine: EngineType): Boolean {
        if (!File(dir, "tokens.txt").isFile) return false
        if (findModelFile(dir) == null) return false
        if (engine == EngineType.KOKORO && !File(dir, "voices.bin").isFile) return false
        return true
    }

    /** The acoustic model inside an installed pack (exactly one .onnx per supported pack). */
    fun findModelFile(dir: File): File? =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".onnx") }?.maxByOrNull { it.length() }
}
