package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixMarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

class DelimiterRunsTest {

    @Test
    fun runsOpenBeforeAWordAndCloseAfterOne() {
        assertTrue(canOpen('*', null, 'a'))
        assertTrue(canClose('*', 'a', null))
        assertFalse(canOpen('*', 'a', ' '))
        assertFalse(canClose('*', ' ', 'a'))
    }

    @Test
    fun runsNextToPunctuationNeedWhitespaceOrPunctuationOnTheOtherSide() {
        assertTrue(canOpen('*', ' ', '('))
        assertTrue(canOpen('*', '.', '('))
        assertFalse(canOpen('*', 'a', '('))
        assertTrue(canClose('*', ')', '.'))
        assertFalse(canClose('*', ')', 'a'))
    }

    @Test
    fun underscoresDontOpenOrCloseInsideAWord() {
        assertTrue(canOpen('*', 'a', 'b'))
        assertFalse(canOpen('_', 'a', 'b'))
        assertFalse(canClose('_', 'a', 'b'))
        assertTrue(canOpen('_', '(', 'a'))
        assertTrue(canClose('_', 'a', ')'))
    }

    @Test
    fun emojiAreNotPunctuation() {
        assertFalse('\uD83D'.isMarkdownPunctuation())
        assertTrue('—'.isMarkdownPunctuation())
        assertTrue('+'.isMarkdownPunctuation())
    }

    /** The rules must tell what the parser does, for every kind of character next to a pair of delimiters. */
    @Test
    fun rulesMatchTheParser() {
        val parser = MatrixMarkdownParser(MarkdownFeature.ALL)
        val around = listOf("", "a", "1", " ", "(", ".", "\uD83D\uDE00", "é", "—")
        val contents = listOf("a", "(a)", "a.", ".a", "a b", "\uD83D\uDE00", "é")
        val mismatches = buildList {
            for (delimiter in listOf('*', '_')) for (before in around) for (after in around) for (content in contents) {
                val markdown = "$before$delimiter$content$delimiter$after"
                val expected = canOpen(delimiter, before.lastOrNull(), content.first()) && canClose(delimiter, content.last(), after.firstOrNull())
                val html = parser.toHtml(markdown)
                if (expected != ("<em>" in html)) add("$markdown -> $html, but the rules say ${if (expected) "emphasis" else "none"}")
            }
        }
        if (mismatches.isNotEmpty()) fail("${mismatches.size} differ:\n${mismatches.joinToString("\n")}")
    }

    @Test
    fun fitsNeedsBothRunsToWork() {
        assertTrue(fits('*', before = 'x', outline = "a", after = 'y', beforeRunCloses = false))
        assertFalse(fits('_', before = 'x', outline = "a", after = 'y', beforeRunCloses = false))
        assertFalse(fits('*', before = 'x', outline = "(a)", after = 'y', beforeRunCloses = false))
        assertEquals(false, fits('*', before = null, outline = "a*", after = null, beforeRunCloses = false))
    }
}
