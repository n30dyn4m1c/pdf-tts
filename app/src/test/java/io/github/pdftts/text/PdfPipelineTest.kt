package io.github.pdftts.text

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end test of the text pipeline (extract → clean → segment → normalize)
 * on generated PDFs (see scripts/make_test_pdfs.py).
 *
 * Uses desktop Apache PDFBox 2.0 with the same stripper settings as
 * [io.github.pdftts.pdf.PdfTextExtractor]; PdfBox-Android is a port of the
 * same 2.0 code line, so text extraction behaves the same.
 */
class PdfPipelineTest {

    private fun extractPages(name: String): List<String> {
        val bytes = javaClass.getResourceAsStream("/pdf/$name")!!.readBytes()
        PDDocument.load(bytes).use { doc ->
            val stripper = PDFTextStripper().apply {
                sortByPosition = false
                lineSeparator = "\n"
                paragraphEnd = "\n\n"
            }
            return (1..doc.numberOfPages).map { page ->
                stripper.startPage = page
                stripper.endPage = page
                stripper.getText(doc)
            }
        }
    }

    @Test
    fun `two-column paper reads in column order without headers, page numbers or hyphens`() {
        val paragraphs = PdfTextCleaner.cleanDocument(extractPages("two_column_paper.pdf"))
        assertEquals(3, paragraphs.size)
        val all = paragraphs.flatten()
        // 3 paragraphs per column, 2 columns, 3 pages
        assertEquals(18, all.size)
        // Column order: all of column 0 before column 1 on each page.
        assertTrue(all[0].startsWith("[p1c0]"))
        assertTrue(all[3].startsWith("[p1c1]"))
        all.forEach { p ->
            assertFalse("running header leaked: $p", p.contains("Journal of Mobile Speech"))
            assertFalse("hyphenation not repaired: $p", Regex("""\w- \w""").containsMatchIn(p))
        }
        assertTrue(all[1].contains("efficient approach"))
        assertTrue(all[1].contains("illustrated"))

        val segments = SentenceSegmenter.segmentDocument(paragraphs)
        val first = segments.first()
        assertEquals(
            "[p1c0] Neural text-to-speech systems have improved dramatically in recent years [1, 2].",
            first.text,
        )
        // "Dr." and "e.g." must not split sentences.
        assertEquals(
            "Dr. Smith showed that a well-trained model running on a phone can sound almost as natural " +
                "as a human narrator, e.g. when reading long-form prose.",
            segments[1].text,
        )
        assertEquals(
            "[p1c0] Neural text-to-speech systems have improved dramatically in recent years.",
            SpeechNormalizer.normalize(first.text),
        )
        assertTrue(SpeechNormalizer.normalize(segments[1].text).startsWith("Doctor Smith"))
    }

    @Test
    fun `long document keeps every page and drops page footers`() {
        val paragraphs = PdfTextCleaner.cleanDocument(extractPages("long_book.pdf"))
        assertEquals(40, paragraphs.size)
        paragraphs.forEachIndexed { i, page ->
            assertEquals("page ${i + 1}", 4, page.size)
            page.forEach { assertFalse(it.contains(" of 40")) }
        }
        val segments = SentenceSegmenter.segmentDocument(paragraphs)
        assertEquals(40 * 4 * 5, segments.size) // label sentence + 4 story sentences per paragraph
        assertTrue(segments.all { it.text.length <= SentenceSegmenter.MAX_SEGMENT_CHARS })
        assertEquals(39, segments.last().page)
    }

    @Test
    fun `scanned pdf yields no text`() {
        val paragraphs = PdfTextCleaner.cleanDocument(extractPages("scanned.pdf"))
        assertTrue(paragraphs.all { it.isEmpty() })
    }
}
