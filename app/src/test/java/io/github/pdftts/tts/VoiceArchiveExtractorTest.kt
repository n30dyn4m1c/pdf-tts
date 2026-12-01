package io.github.pdftts.tts

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class VoiceArchiveExtractorTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tarBz2(vararg entries: Pair<String, String?>): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            for ((name, content) in entries) {
                val entry = TarArchiveEntry(name)
                if (content != null) {
                    val data = content.toByteArray()
                    entry.size = data.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(data)
                } else {
                    tar.putArchiveEntry(entry) // directory (name ends with '/')
                }
                tar.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun `extracts model files and skips espeak data`() {
        val archive = tarBz2(
            "vits-piper-en_US-test-medium/" to null,
            "vits-piper-en_US-test-medium/en_US-test-medium.onnx" to "model",
            "vits-piper-en_US-test-medium/en_US-test-medium.onnx.json" to "{}",
            "vits-piper-en_US-test-medium/tokens.txt" to "a 1",
            "vits-piper-en_US-test-medium/MODEL_CARD" to "card",
            "vits-piper-en_US-test-medium/espeak-ng-data/" to null,
            "vits-piper-en_US-test-medium/espeak-ng-data/en_dict" to "dict",
        )
        val dest = tmp.newFolder("out")
        val id = VoiceArchiveExtractor.extract(ByteArrayInputStream(archive), dest)
        assertEquals("vits-piper-en_US-test-medium", id)
        assertEquals(
            setOf("en_US-test-medium.onnx", "en_US-test-medium.onnx.json", "tokens.txt", "MODEL_CARD"),
            dest.list()!!.toSet(),
        )
        assertTrue(VoiceArchiveExtractor.isCompleteInstall(dest, EngineType.PIPER_VITS))
        assertFalse(VoiceArchiveExtractor.isCompleteInstall(dest, EngineType.KOKORO)) // no voices.bin
        assertEquals("en_US-test-medium.onnx", VoiceArchiveExtractor.findModelFile(dest)!!.name)
    }

    @Test(expected = IOException::class)
    fun `rejects archives with several top-level folders`() {
        val archive = tarBz2("a/tokens.txt" to "x", "b/model.onnx" to "y")
        VoiceArchiveExtractor.extract(ByteArrayInputStream(archive), tmp.newFolder("out"))
    }

    @Test
    fun `ignores path traversal entries`() {
        val archive = tarBz2("pack/tokens.txt" to "x", "pack/../../evil.onnx" to "boom")
        val dest = tmp.newFolder("out")
        try {
            VoiceArchiveExtractor.extract(ByteArrayInputStream(archive), dest)
        } catch (_: IOException) {
            // acceptable: rejected outright
        }
        assertFalse(File(tmp.root, "evil.onnx").exists())
        assertFalse(File(dest.parentFile, "evil.onnx").exists())
    }

    @Test(expected = IOException::class)
    fun `rejects non-bzip2 input`() {
        VoiceArchiveExtractor.extract(ByteArrayInputStream("not an archive".toByteArray()), tmp.newFolder("out"))
    }
}
