package io.github.pdftts.text

/**
 * Rewrites displayed text into text that sounds right when spoken.
 *
 * The phonemizer (espeak-ng) already handles numbers, dates, most symbols and
 * common words. This layer fixes PDF-specific things espeak gets wrong or that
 * are unpleasant to hear: URLs, citation markers like "[12]", abbreviations
 * espeak would treat as sentence ends ("Dr." → pause after "Doctor"), bullets.
 *
 * The original text is kept for display; only the TTS input is normalized.
 */
object SpeechNormalizer {

    private val url = Regex("""\b(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
    private val email = Regex("""\b[\w.+-]+@[\w-]+\.[\w.-]+\b""")
    private val citation = Regex("""\s*\[\s*\d+(?:\s*[,–—-]\s*\d+)*\s*]""")
    private val bullets = Regex("""[•▪●◦‣∙■□➢►]""")
    private val dashBetweenWords = Regex("""\s+[–—]\s+|(?<=\w)—(?=\w)""")
    private val spaces = Regex("""\s+""")
    private val spaceBeforePunctuation = Regex("""\s+([,.;:!?])""")

    /** (pattern, replacement) pairs; patterns are word-boundary anchored and case-sensitive. */
    private val abbreviations: List<Pair<Regex, String>> = listOf(
        """\bDr\.(?=\s+[A-Z])""" to "Doctor",
        """\bMr\.""" to "Mister",
        """\bMrs\.""" to "Missus",
        """\bMs\.""" to "Miz",
        """\bProf\.""" to "Professor",
        """\bSt\.(?=\s+[A-Z])""" to "Saint",
        """\be\.\s?g\.(?:,)?""" to "for example,",
        """\bi\.\s?e\.(?:,)?""" to "that is,",
        """\betc\.""" to "et cetera.",
        """\bet al\.""" to "and colleagues",
        """\bvs\.""" to "versus",
        """\bcf\.""" to "compare",
        """\bapprox\.""" to "approximately",
        """\bFigs\.""" to "Figures",
        """\bFig\.""" to "Figure",
        """\bEqs\.""" to "Equations",
        """\bEq\.""" to "Equation",
        """\bNo\.(?=\s*\d)""" to "Number",
        """\bVol\.""" to "Volume",
        """\bCh\.""" to "Chapter",
        """\bSec\.""" to "Section",
        """\bpp\.(?=\s*\d)""" to "pages",
        """\bp\.(?=\s*\d)""" to "page",
    ).map { (pattern, replacement) -> Regex(pattern) to replacement }

    /**
     * @return the text to synthesize, or an empty string when there is nothing
     *   speakable (e.g. a segment that is only punctuation or a figure number).
     */
    fun normalize(text: String): String {
        var t = text
        t = url.replace(t, " link ")
        t = email.replace(t) { m -> m.value.replace("@", " at ").replace(".", " dot ") }
        t = citation.replace(t, "")
        for ((regex, replacement) in abbreviations) t = regex.replace(t, replacement)
        t = t.replace("&", " and ")
        t = bullets.replace(t, " ")
        t = dashBetweenWords.replace(t, ", ")
        t = spaces.replace(t, " ").trim()
        t = spaceBeforePunctuation.replace(t, "$1")
        if (t.none(Char::isLetterOrDigit)) return ""
        // A terminal punctuation mark gives the model a natural falling intonation
        // (headings and list items usually have none).
        if (t.last().isLetterOrDigit()) t += "."
        return t
    }
}
