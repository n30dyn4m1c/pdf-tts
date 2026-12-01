package io.github.pdftts.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCatalogTest {

    @Test
    fun `pack ids are unique and match their download urls`() {
        val ids = VoiceCatalog.packs.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        VoiceCatalog.packs.forEach { pack ->
            assertTrue(pack.downloadUrl.startsWith("https://"))
            assertTrue("${pack.id} url", pack.downloadUrl.endsWith("/${pack.id}.tar.bz2"))
            assertTrue(pack.speakers.isNotEmpty())
            assertEquals(pack.speakers.size, pack.speakers.map { it.id }.toSet().size)
        }
    }

    @Test
    fun `default voice exists`() {
        assertNotNull(VoiceCatalog.speaker(VoiceCatalog.DEFAULT))
    }

    @Test
    fun `voice ref round trips`() {
        val ref = VoiceRef("kokoro-int8-en-v0_19", 7)
        assertEquals(ref, VoiceRef.decode(ref.encode()))
        assertNull(VoiceRef.decode("garbage"))
        assertNull(VoiceRef.decode(null))
    }
}
