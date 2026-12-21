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
    fun strippedTextKeepsInlineImagesAsInlineContent() {
        val html = """<p>Hi <b>there</b>  <img data-mx-emoticon src="mxc://example.org/a" alt=":wave:"></p><p><img src="mxc://example.org/b" alt="photo"> <span data-mx-spoiler><img data-mx-emoticon src="mxc://example.org/c" alt=":secret:"></span></p>"""
        val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
        val stripped = StrippedFormattingRenderer.formattedContentToStrippedText(parseResult)
        assertEquals(StrippedFormattingRenderer.formattedContentToPlainString(parseResult), stripped.text)
        assertFalse(stripped.text.contains("secret"), stripped.text)
        val images = stripped.getStringAnnotations(MatrixBodyAnnotations.INLINE_IMAGE, 0, stripped.length)
        assertEquals(listOf("mxc://example.org/a", "mxc://example.org/b"), images.map { parseResult.inlineImages.getValue(it.item).uri })
        assertEquals(listOf(":wave:", "photo"), images.map { stripped.text.substring(it.start, it.end) })
    }

    @Test
    fun strippedTextKeepsOnlyInlineImageAnnotations() {
        val html = """<ul><li>one <img src="mxc://example.org/a" alt="photo&#10;of   a​cat"></li><li><b>two</b></li></ul>"""
        val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
        val stripped = StrippedFormattingRenderer.formattedContentToStrippedText(parseResult)
        assertEquals(StrippedFormattingRenderer.formattedContentToPlainString(parseResult), stripped.text)
        assertTrue(stripped.text.contains("one photo of acat"), stripped.text)
        assertTrue(stripped.paragraphStyles.isEmpty())
        assertTrue(stripped.spanStyles.isEmpty())
        val images = stripped.getStringAnnotations(MatrixBodyAnnotations.INLINE_IMAGE, 0, stripped.length)
        assertEquals(listOf("photo of acat"), images.map { stripped.text.substring(it.start, it.end) })
    }

    @Test
    fun plainStringKeepsCustomReplacementWhitespace() {
        val parseResult = MatrixHtmlParser().parseHtml("""see<img src="mxc://example.org/a">here""", MatrixBodyPreFormatStyle(), allowRoomMention = false)
        assertEquals("see [image] here", StrippedFormattingRenderer.formattedContentToPlainString(parseResult, inlineImageReplacement = { " [image] " }))
        assertEquals("see\nhere", StrippedFormattingRenderer.formattedContentToPlainString(parseResult, stripNewlines = false, inlineImageReplacement = { "\n" }))
    }

    @Test
    fun emptyInlineImageReplacementDropsTheImage() {
        val html = """a <img src="mxc://example.org/a" alt="photo"> b"""
        val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
        assertEquals("a b", StrippedFormattingRenderer.formattedContentToPlainString(parseResult, inlineImageReplacement = { "" }))
        val stripped = StrippedFormattingRenderer.formattedContentToStrippedText(parseResult, inlineImageReplacement = { "" })
        assertTrue(stripped.getStringAnnotations(MatrixBodyAnnotations.INLINE_IMAGE, 0, stripped.length).isEmpty())
    }

    @Test
    fun strippedTextCleansUpWhitespaceLikePlainString() {
        listOf(
            "<p>  a </p>\n\n<p>b\u200B  c</p>",
            "<ul><li>one</li><li><blockquote>two</blockquote></li></ul><h1>three</h1>",
            "<pre><code>x\n\n\ny</code></pre> \n ",
            " ",
        ).forEach { html ->
            val parseResult = MatrixHtmlParser().parseHtml(html, MatrixBodyPreFormatStyle(), allowRoomMention = false)
            val unclean = StrippedFormattingRenderer.stripFormattingKeepingAnnotations(parseResult).text.replace("\u200B", "").trim()
            assertEquals(
                unclean.replace("\\s+".toRegex(), " "),
                StrippedFormattingRenderer.formattedContentToStrippedText(parseResult, stripNewlines = true).text,
            )
            assertEquals(
                unclean.replace("[\\s&&[^\\n]]+".toRegex(), " ").replace("\\n+".toRegex(), "\n"),
                StrippedFormattingRenderer.formattedContentToStrippedText(parseResult, stripNewlines = false).text,
            )
        }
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
