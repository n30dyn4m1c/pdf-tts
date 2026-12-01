package io.github.pdftts.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTextCleanerTest {

    @Test
    fun `joins hard-wrapped lines and removes line-end hyphenation`() {
        val raw = """
            The quick brown fox jumps over the lazy dog and keeps run-
            ning across the field until it reaches the edge of the for-
            est where it finally stops.
        """.trimIndent()
        val pages = PdfTextCleaner.cleanDocument(listOf(raw))
        assertEquals(
            listOf(
                "The quick brown fox jumps over the lazy dog and keeps running across the field " +
                    "until it reaches the edge of the forest where it finally stops.",
            ),
            pages[0],
        )
    }

    @Test
    fun `keeps real hyphens before capitalised words`() {
        val pages = PdfTextCleaner.cleanDocument(listOf("This is a non-\nEuclidean geometry text that wraps around."))
        assertTrue(pages[0][0].contains("non- Euclidean"))
    }

    @Test
    fun `blank lines separate paragraphs`() {
        val raw = "First paragraph line one\nline two.\n\nSecond paragraph."
        assertEquals(listOf("First paragraph line one line two.", "Second paragraph."), PdfTextCleaner.cleanDocument(listOf(raw))[0])
    }

    @Test
    fun `short line ending a sentence ends the paragraph`() {
        val raw = listOf(
            "This is a long line of body text that fills the whole column width nicely",
            "and it ends here.",
            "A new paragraph starts on this line and is also quite long, filling width",
            "to the end.",
        ).joinToString("\n")
        val paragraphs = PdfTextCleaner.cleanDocument(listOf(raw))[0]
        assertEquals(2, paragraphs.size)
        assertTrue(paragraphs[1].startsWith("A new paragraph"))
    }

    @Test
    fun `drops page numbers and running headers`() {
        val pages = (1..5).map { n -> "Journal of Things, Vol 3\nBody text of page $n is here.\n$n" }
        val cleaned = PdfTextCleaner.cleanDocument(pages)
        cleaned.forEachIndexed { i, paragraphs ->
            assertEquals(listOf("Body text of page ${i + 1} is here."), paragraphs)
        }
    }

    @Test
    fun `normalizes ligatures and odd whitespace`() {
        val result = PdfTextCleaner.cleanDocument(listOf("The ﬁnal\u00A0eﬀect of soft\u00ADhyphens."))[0][0]
        assertEquals("The final effect of softhyphens.", result)
    }

    @Test
    fun `empty and scanned pages yield no paragraphs`() {
        val cleaned = PdfTextCleaner.cleanDocument(listOf("", "   \n  ", "Real text."))
        assertTrue(cleaned[0].isEmpty())
        assertTrue(cleaned[1].isEmpty())
        assertFalse(cleaned[2].isEmpty())
    }
}
