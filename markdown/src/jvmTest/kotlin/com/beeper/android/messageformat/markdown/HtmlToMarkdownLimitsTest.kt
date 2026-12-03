package com.beeper.android.messageformat.markdown

import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import com.beeper.android.messageformat.markdown.html.MAX_ELEMENT_DEPTH
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class HtmlToMarkdownLimitsTest {

    private val parser = MatrixMarkdownParser(MarkdownFeature.ALL)

    /** Runs [block] on a thread with about the default 1 MB stack of an app's main thread. */
    private fun onSmallStack(block: () -> Unit) {
        var error: Throwable? = null
        val thread = Thread(null, { runCatching(block).onFailure { error = it } }, "small-stack", 1L shl 20)
        thread.start()
        thread.join()
        assertNull(error, error?.stackTraceToString()?.take(2000))
    }

    private fun assertFast(block: () -> Unit) {
        val duration = measureTime(block)
        assertTrue(duration < 2.seconds, "took $duration")
    }

    /** Converts [html] and uses the result the way the composer and sending do. */
    private fun convertAndUse(html: String, allowRoomMention: Boolean = false) {
        val content = parser.fromHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention)
        parser.annotateSource(content)
        parser.toDraft(content)
    }

    @Test
    fun deepNestingDoesNotOverflowTheStack() {
        listOf(
            "<blockquote>".repeat(1_000) + "x" + "</blockquote>".repeat(1_000),
            "<ul><li>".repeat(1_000) + "x" + "</li></ul>".repeat(1_000),
            "<blockquote><ol><li>".repeat(400) + "x" + "</li></ol></blockquote>".repeat(400),
            "<div>".repeat(5_000) + "x" + "</div>".repeat(5_000),
            "<span>".repeat(5_000) + "x" + "</span>".repeat(5_000),
            "<b><i><del><span data-mx-spoiler>".repeat(1_000) + "x" + "</span></del></i></b>".repeat(1_000),
            "- ".repeat(30_000) + "x",
        ).forEach { html ->
            onSmallStack { assertFast { convertAndUse(html) } }
        }
    }

    @Test
    fun containersBeyondTheLimitAreNotNested() {
        val depth = MAX_NESTING_DEPTH + 5
        val quote = parser.fromHtml("<blockquote>".repeat(depth) + "x" + "</blockquote>".repeat(depth)).text
        assertEquals("> ".repeat(MAX_NESTING_DEPTH) + "x", quote)
        val list = parser.fromHtml("<ul><li>".repeat(depth) + "x" + "</li></ul>".repeat(depth)).text
        assertEquals(MAX_NESTING_DEPTH, list.count { it == '-' })
        assertTrue(list.endsWith("x"))
    }

    @Test
    fun elementsBeyondTheLimitKeepTheirText() {
        val depth = MAX_ELEMENT_DEPTH + 5
        val html = "<span>".repeat(depth) + "<b>x</b> y" + "</span>".repeat(depth)
        assertEquals("x y", parser.fromHtml(html).text)
    }

    @Test
    fun scansMatchTheRulesTheyReplace() {
        assertEquals("a b  c\td", parser.fromHtml("a \n\t\r\n b  c\td").text)
        assertEquals("\\- - -", parser.fromHtml("- - -").text)
        assertEquals("\\* * *", parser.fromHtml("* * *").text)
        assertEquals("a - - -", parser.fromHtml("a - - -").text)
    }

    @Test
    fun manyRoomMentionsDoNotCrash() {
        assertFast { convertAndUse("@room ".repeat(10_000), allowRoomMention = true) }
    }

    @Test
    fun tablesAreLinearInTheirCells() {
        val wide = "<table><tr>" + "<td>a</td>".repeat(5_000) + "</tr>" + "<tr></tr>".repeat(5_000) + "</table>"
        assertFast { assertTrue(parser.fromHtml(wide).text.length < 100_000) }
        assertEquals(
            "| a | b |\n| --- | --- |\n| c |",
            parser.fromHtml("<table><tr><td>a</td><td>b</td></tr><tr><td>c</td></tr></table>").text,
        )
    }

    @Test
    fun manyInlinesAreLinear() {
        listOf(
            "[".repeat(60_000) + "](x",
            "&lt;a".repeat(12_000) + "&gt;",
            "<span>ab</span>".repeat(4_000),
            "<b>a</b>".repeat(8_000),
            "<b>a</b><i>b</i>".repeat(4_000),
            "<blockquote>" + "<a href=\"https://matrix.to/#/@a:b.c\">A</a>*<br>".repeat(1_200) + "</blockquote>",
            "<blockquote>".repeat(MAX_NESTING_DEPTH) + "a*b<br>".repeat(6_000) + "</blockquote>".repeat(MAX_NESTING_DEPTH),
            "https://e.org/a* ".repeat(3_700),
            " ".repeat(60_000) + "x",
            "<img src=\"https://e.org/a\" alt=\"" + " ".repeat(60_000) + "x\">",
        ).forEach { html -> assertFast { convertAndUse(html) } }
    }
}
