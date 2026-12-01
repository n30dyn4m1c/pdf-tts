package io.github.pdftts.text

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechNormalizerTest {

    @Test
    fun `expands abbreviations`() {
        assertEquals(
            "Doctor Smith and Mister Jones, for example, met in Figure 3.",
            SpeechNormalizer.normalize("Dr. Smith and Mr. Jones, e.g., met in Fig. 3."),
        )
    }

    @Test
    fun `removes citation markers and replaces urls`() {
        assertEquals(
            "As shown before, see link for details.",
            SpeechNormalizer.normalize("As shown before [12, 14], see https://example.com/a?b=c for details."),
        )
    }

    @Test
    fun `adds terminal punctuation to headings`() {
        assertEquals("Introduction.", SpeechNormalizer.normalize("Introduction"))
    }

    @Test
    fun `returns empty for unspeakable segments`() {
        assertEquals("", SpeechNormalizer.normalize(" • — . "))
    }

    @Test
    fun `ampersand and bullets`() {
        assertEquals("Salt and pepper.", SpeechNormalizer.normalize("• Salt & pepper"))
    }
}
