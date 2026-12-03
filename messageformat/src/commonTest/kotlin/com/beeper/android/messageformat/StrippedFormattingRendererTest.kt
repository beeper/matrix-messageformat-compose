package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class StrippedFormattingRendererTest {
    @Test
    fun spoileredInlineImageTextIsRedacted() {
        listOf(
            """<span data-mx-spoiler><img src="mxc://example.org/a" alt="secret"></span> <img src="mxc://example.org/b" alt="visible">""",
            """before <span data-mx-spoiler>x <img src="mxc://example.org/a" title="secret"> y</span> after <img src="mxc://example.org/b" alt="visible">""",
            """<span data-mx-spoiler><img data-mx-emoticon src="mxc://example.org/a" alt=":secret:"></span> <img src="mxc://example.org/b" alt="visible">""",
        ).forEach { input ->
            val parseResult = MatrixHtmlParser().parseHtml(input, MatrixBodyPreFormatStyle(), allowRoomMention = false)
            val plain = StrippedFormattingRenderer.formattedContentToPlainString(parseResult)
            assertFalse(plain.contains("secret"), plain)
            assertTrue(plain.contains("visible"), plain)
        }
    }

    @Test
    fun nestedInlineImageAppearsOnce() {
        val html = """<h1><h3><img src="mxc://example.org/a" alt="image"></h3>after</h1>"""
        val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
        assertEquals("image after", StrippedFormattingRenderer.formattedContentToPlainString(parseResult))
    }

    @Test
    fun imageInNestedBlocksInsideSpoilerIsRedacted() {
        val html = """<ol><li><span data-mx-spoiler>a<h3> </h3><h3> </h3><blockquote><img src="mxc://example.org/a" alt="secret"> </blockquote>b</span></li></ol>"""
        val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
        val plain = StrippedFormattingRenderer.formattedContentToPlainString(parseResult)
        assertFalse(plain.contains("secret"), plain)
    }

    @Test
    fun deepNestingAndManySiblingsAreFast() {
        val deep = ("<blockquote><ul><li>x".repeat(50) + "deep" + "</li></ul></blockquote>".repeat(50)).repeat(5)
        val siblings = "<blockquote><ul>" + "<li>item <span data-mx-spoiler>s</span></li>".repeat(20_000) + "</ul></blockquote>"
        listOf(deep, siblings).forEach { html ->
            val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
            val duration = measureTime { StrippedFormattingRenderer.formattedContentToPlainString(parseResult) }
            assertTrue(duration < 2.seconds, "took $duration")
        }
    }
}
