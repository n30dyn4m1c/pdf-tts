package io.github.pdftts.text

/**
 * One unit of reading: it is shown (and highlighted) as one item in the text
 * view and synthesized with one TTS call.
 *
 * @property index position in the document's segment list
 * @property page zero-based PDF page the text came from
 * @property endsParagraph true for the last segment of a paragraph (a slightly
 *   longer pause is inserted after it)
 */
data class Segment(
    val index: Int,
    val text: String,
    val page: Int,
    val endsParagraph: Boolean,
)

/**
 * Splits paragraphs into sentence-sized segments.
 *
 * Sentence-level granularity gives accurate highlighting, cheap seeking,
 * quick response to speed/voice changes, and bounded memory/latency per TTS
 * call. Over-long sentences (tables, run-on legal text) are further split at
 * clause punctuation so that no single TTS call takes too long.
 */
object SentenceSegmenter {

    /** Upper bound on segment length in characters (~15–20 s of speech). */
    const val MAX_SEGMENT_CHARS = 300

    /** Lowercased tokens that end with "." but normally do not end a sentence. */
    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "fig", "figs",
        "eq", "eqs", "no", "nos", "vol", "vols", "pp", "p", "ch", "sec", "approx", "cf", "al", "inc",
        "ltd", "co", "corp", "dept", "univ", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep",
        "sept", "oct", "nov", "dec", "mt", "ref", "refs", "ed", "eds", "est", "min", "max", "u.s",
        "u.k", "ph.d", "a.m", "p.m", "op", "cit", "ibid", "viz", "gen", "col", "lt", "sgt", "rev",
    )
    private val closers = setOf('"', '\'', '”', '’', ')', ']', '»')

    /** Builds the full segment list for a document (pages → paragraphs → sentences). */
    fun segmentDocument(pages: List<List<String>>): List<Segment> {
        val result = mutableListOf<Segment>()
        pages.forEachIndexed { pageIndex, paragraphs ->
            for (paragraph in paragraphs) {
                val sentences = split(paragraph)
                sentences.forEachIndexed { i, sentence ->
                    result += Segment(
                        index = result.size,
                        text = sentence,
                        page = pageIndex,
                        endsParagraph = i == sentences.lastIndex,
                    )
                }
            }
        }
        return result
    }

    /** Splits one paragraph into sentences, then caps each at [MAX_SEGMENT_CHARS]. */
    fun split(paragraph: String): List<String> {
        val text = paragraph.trim()
        if (text.isEmpty()) return emptyList()
        val sentences = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                // Include runs like "?!" / "..." and closing quotes/brackets.
                var end = i + 1
                while (end < text.length && (text[end] in ".!?…" || text[end] in closers)) end++
                val atEnd = end >= text.length
                val followedBySpace = !atEnd && text[end].isWhitespace()
                if ((atEnd || followedBySpace) && (c != '.' || !isNonTerminalPeriod(text, i))) {
                    val nextStart = skipSpaces(text, end)
                    if (atEnd || nextStart >= text.length || startsSentence(text[nextStart])) {
                        sentences += text.substring(start, end).trim()
                        start = nextStart
                        i = nextStart
                        continue
                    }
                }
                i = end
                continue
            }
            i++
        }
        if (start < text.length) sentences += text.substring(start).trim()
        return mergeTinyPieces(sentences.filter { it.isNotEmpty() }).flatMap(::capLength)
    }

    private fun skipSpaces(text: String, from: Int): Int {
        var j = from
        while (j < text.length && text[j].isWhitespace()) j++
        return j
    }

    private fun startsSentence(c: Char): Boolean =
        c.isUpperCase() || c.isDigit() || c in "\"'“‘([•-–—"

    /** True when the period at [dot] belongs to an abbreviation, initial or similar. */
    private fun isNonTerminalPeriod(text: String, dot: Int): Boolean {
        var s = dot - 1
        while (s >= 0 && !text[s].isWhitespace() && text[s] !in "(\"“'‘[") s--
        val token = text.substring(s + 1, dot).lowercase()
        if (token.isEmpty()) return false
        if (token in abbreviations) return true
        // Single-letter initials: "J. R. R. Tolkien", "A. Smith"
        if (token.length == 1 && token[0].isLetter()) return true
        // Dotted acronyms such as "e.g" / "U.S.A" (contains inner dots, all parts short)
        if ('.' in token && token.split('.').all { it.length <= 2 }) return true
        return false
    }

    /** Merges fragments like "1." or "a)" (list numbers, headings) into the following sentence. */
    private fun mergeTinyPieces(pieces: List<String>): List<String> {
        val out = mutableListOf<String>()
        var carry = ""
        for (p in pieces) {
            val joined = if (carry.isEmpty()) p else "$carry $p"
            if (joined.count(Char::isLetterOrDigit) < 3) {
                carry = joined
            } else {
                out += joined
                carry = ""
            }
        }
        if (carry.isNotEmpty()) {
            if (out.isEmpty()) out += carry else out[out.lastIndex] = out.last() + " " + carry
        }
        return out
    }

    /** Splits a too-long sentence at ; : , or whitespace, preferring the latest break before the cap. */
    private fun capLength(sentence: String): List<String> {
        if (sentence.length <= MAX_SEGMENT_CHARS) return listOf(sentence)
        val window = sentence.substring(0, MAX_SEGMENT_CHARS)
        val minCut = MAX_SEGMENT_CHARS / 3
        val cut = listOf("; ", ": ", ", ", " – ", " — ", " ")
            .map { sep -> window.lastIndexOf(sep).let { if (it >= minCut) it + sep.length - 1 else -1 } }
            .firstOrNull { it > 0 }
            ?: MAX_SEGMENT_CHARS // no break point at all (e.g. a giant URL): hard cut
        val head = sentence.substring(0, cut).trim()
        val tail = sentence.substring(cut).trim()
        return listOf(head) + if (tail.isEmpty()) emptyList() else capLength(tail)
    }
}
