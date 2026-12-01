package io.github.pdftts.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSegmenterTest {

    @Test
    fun `splits on sentence punctuation`() {
        assertEquals(
            listOf("Hello world.", "How are you?", "Great!"),
            SentenceSegmenter.split("Hello world. How are you? Great!"),
        )
    }

    @Test
    fun `does not split after abbreviations initials or decimals`() {
        val text = "Dr. Smith met J. R. Tolkien at 3.30 p.m. in the U.S. office. They talked, e.g. about books."
        assertEquals(
            listOf(
                "Dr. Smith met J. R. Tolkien at 3.30 p.m. in the U.S. office.",
                "They talked, e.g. about books.",
            ),
            SentenceSegmenter.split(text),
        )
    }

    @Test
    fun `keeps closing quotes with their sentence`() {
        assertEquals(
            listOf("He said \"stop.\"", "Then he left."),
            SentenceSegmenter.split("He said \"stop.\" Then he left."),
        )
    }

    @Test
    fun `does not split before lowercase continuation`() {
        assertEquals(listOf("Values like 1. and 2. are small numbers."), SentenceSegmenter.split("Values like 1. and 2. are small numbers."))
    }

    @Test
    fun `merges tiny fragments such as list numbers`() {
        assertEquals(listOf("1. Introduction to the topic."), SentenceSegmenter.split("1. Introduction to the topic."))
    }

    @Test
    fun `caps very long sentences at clause boundaries`() {
        val clause = "this clause has a handful of words in it"
        val long = (1..20).joinToString(", ") { clause } + "."
        val pieces = SentenceSegmenter.split(long)
        assertTrue(pieces.size > 1)
        pieces.forEach { assertTrue(it.length <= SentenceSegmenter.MAX_SEGMENT_CHARS) }
        assertEquals(long.replace(" ", ""), pieces.joinToString("").replace(" ", ""))
    }

    @Test
    fun `hard cuts text without any break points`() {
        val blob = "x".repeat(SentenceSegmenter.MAX_SEGMENT_CHARS * 2 + 5)
        val pieces = SentenceSegmenter.split(blob)
        assertEquals(3, pieces.size)
        assertEquals(blob, pieces.joinToString(""))
    }

    @Test
    fun `segmentDocument numbers segments and marks paragraph ends and pages`() {
        val segments = SentenceSegmenter.segmentDocument(
            listOf(
                listOf("One. Two.", "Three."),
                emptyList(),
                listOf("Four."),
            ),
        )
        assertEquals(listOf("One.", "Two.", "Three.", "Four."), segments.map { it.text })
        assertEquals(listOf(0, 1, 2, 3), segments.map { it.index })
        assertEquals(listOf(false, true, true, true), segments.map { it.endsParagraph })
        assertEquals(listOf(0, 0, 0, 2), segments.map { it.page })
    }
}
