package io.github.pdftts.text

import java.text.Normalizer

/**
 * Turns the raw per-page text produced by a PDF text stripper into clean
 * paragraphs suitable for reading aloud.
 *
 * PDFs store positioned glyphs, not prose, so extracted text has hard line
 * breaks in the middle of sentences, words hyphenated across lines, running
 * headers/footers on every page, page numbers, ligature code points, etc.
 * This class repairs the common cases with conservative heuristics. It is pure
 * Kotlin (no Android dependencies) so it is covered by JVM unit tests.
 */
object PdfTextCleaner {

    /** A line is a "page number" if it is only digits / roman numerals / "Page x of y". */
    private val pageNumberLine = Regex(
        """^(?:page\s+)?(?:\d{1,4}|[ivxlcdm]{1,6})(?:\s*(?:/|of)\s*\d{1,4})?$""",
        RegexOption.IGNORE_CASE,
    )
    private val whitespace = Regex("""[ \t\u000B\f\u00A0\u2000-\u200A\u202F\u205F\u3000]+""")
    private val blankLines = Regex("""\n\s*\n""")
    private const val MAX_HEADER_CHARS = 70
    private val sentenceEnd = Regex("""[.!?:;"”’)\]]$""")

    /**
     * Cleans all pages of a document at once (needed to detect running headers
     * and footers that repeat across pages).
     *
     * @param rawPages one raw text string per page, as extracted.
     * @return one list of paragraphs per page (possibly empty for blank/scanned pages).
     */
    fun cleanDocument(rawPages: List<String>): List<List<String>> {
        val pagesOfBlocks = rawPages.map { splitIntoBlocks(normalize(it)) }
        val repeated = findRunningHeadersAndFooters(pagesOfBlocks)
        return pagesOfBlocks.map { blocks ->
            blocks.flatMap { lines ->
                val kept = lines.filterNot { line ->
                    pageNumberLine.matches(line) || headerKey(line) in repeated
                }
                joinLinesIntoParagraphs(kept)
            }.filter { it.any(Char::isLetterOrDigit) }
        }
    }

    /** Unicode cleanup: ligatures (ﬁ → fi), soft hyphens, odd spaces, CRLF. */
    internal fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\u00AD", "") // soft hyphen
            .replace("\u200B", "") // zero-width space
            .replace("\uFEFF", "")
            .replace(whitespace, " ")

    /** Splits on blank lines; each block is a list of trimmed non-empty lines. */
    private fun splitIntoBlocks(text: String): List<List<String>> =
        text.split(blankLines)
            .map { block -> block.lines().map { it.trim() }.filter { it.isNotEmpty() } }
            .filter { it.isNotEmpty() }

    /** Key used to compare header/footer lines across pages: digits are ignored ("Page 3" == "Page 4"). */
    private fun headerKey(line: String): String =
        line.lowercase().replace(Regex("""\d+"""), "#").trim()

    /**
     * A line that is the first or last line of a page on at least 3 pages and
     * at least 40% of all pages is treated as a running header/footer.
     */
    private fun findRunningHeadersAndFooters(pages: List<List<List<String>>>): Set<String> {
        val nonEmpty = pages.filter { it.isNotEmpty() }
        if (nonEmpty.size < 3) return emptySet()
        val counts = HashMap<String, Int>()
        for (blocks in nonEmpty) {
            val lines = blocks.flatten()
            // Look at the first two and last two lines of the page. Lines that end like a
            // sentence are body text, not running headers/footers (which rarely end with a period).
            val candidates = (lines.take(2) + lines.takeLast(2))
                .filterNot { it.endsWith('.') || it.endsWith('?') || it.endsWith('!') }
                .map(::headerKey).toSet()
            candidates.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        val threshold = maxOf(3, (nonEmpty.size * 0.4).toInt())
        // Running headers/footers are short ("Journal of X, Vol. 7", "Chapter 3", "Page 12").
        return counts.filter { (key, count) -> count >= threshold && key.length <= MAX_HEADER_CHARS }.keys
    }

    /**
     * Re-flows hard-wrapped lines into paragraphs:
     *  - "exam-" + "ple" → "example" (de-hyphenation when the next line starts lowercase)
     *  - a short line ending in sentence punctuation ends a paragraph
     *  - otherwise lines are joined with a space.
     */
    internal fun joinLinesIntoParagraphs(lines: List<String>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val typical = typicalLineLength(lines)
        val paragraphs = mutableListOf<String>()
        val current = StringBuilder()

        for ((i, line) in lines.withIndex()) {
            if (current.isEmpty()) {
                current.append(line)
            } else if (endsWithHyphenatedWord(current) && line.first().isLowerCase()) {
                current.setLength(current.length - 1) // drop the hyphen
                current.append(line)
            } else {
                current.append(' ').append(line)
            }

            val isLast = i == lines.lastIndex
            val shortLine = line.length < typical * 0.7
            val next = lines.getOrNull(i + 1)
            val nextStartsNewSentence = next != null && (next.first().isUpperCase() || isListMarker(next))
            if (isLast || (shortLine && sentenceEnd.containsMatchIn(line) && nextStartsNewSentence)) {
                paragraphs += current.toString().trim()
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) paragraphs += current.toString().trim()
        return paragraphs
    }

    private fun endsWithHyphenatedWord(sb: StringBuilder): Boolean =
        sb.length >= 2 && sb[sb.length - 1] == '-' && sb[sb.length - 2].isLetter()

    private fun isListMarker(line: String): Boolean =
        line.startsWith("•") || line.startsWith("- ") || line.matches(Regex("""^\(?\d{1,3}[.)]\s.*"""))

    private fun typicalLineLength(lines: List<String>): Int {
        val lengths = lines.map { it.length }.filter { it >= 20 }.sorted()
        return if (lengths.isEmpty()) 60 else lengths[lengths.size * 3 / 4]
    }
}
