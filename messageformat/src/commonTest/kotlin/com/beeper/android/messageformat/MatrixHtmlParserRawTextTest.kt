package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertEquals

class MatrixHtmlParserRawTextTest {
    private val parser = MatrixHtmlParser()

    private fun parse(input: String) =
        parser.parseHtml(input, MatrixBodyPreFormatStyle(), allowRoomMention = false)

    @Test
    fun placeholderShapedTextInTextNodesRendersLiterally() {
        listOf(
            "%%%~COMPRESS~PRE~5~%%%",
            "<b>x</b> %%%~COMPRESS~PRE~99999999999~%%%",
            "<pre>a</pre>%%%~COMPRESS~PRE~0~%%%",
            "<p>%%%~COMPRESS~COND~0~%%% %%%~COMPRESS~EVENT~0~%%%</p>",
        ).forEach { input ->
            assertEquals(true, parse(input).text.text.contains("%%%~COMPRESS~"), input)
        }
        assertEquals("a\n%%%~COMPRESS~PRE~0~%%%", parse("<pre>a</pre>%%%~COMPRESS~PRE~0~%%%").text.text)
    }

    @Test
    fun placeholderShapedTextInPreRendersLiterally() {
        assertEquals(
            "%%%~COMPRESS~PRE~0~%%%",
            parse("<pre><code>%%%~COMPRESS~PRE~0~%%%</code></pre>").text.text,
        )
    }

    @Test
    fun placeholderShapedTextInAttributesIsKept() {
        val href = "https://example.org/%%%~COMPRESS~PRE~0~%%%"
        val result = parse("<pre>a</pre><a href=\"$href\">link</a>")
        val links = result.text.getStringAnnotations(MatrixBodyAnnotations.WEB_LINK, 0, result.text.length)
        assertEquals(listOf(href), links.map { it.item })
    }

    @Test
    fun surroundingWhitespaceIsTrimmed() {
        assertEquals("leading ws", parse("\n  leading <b>ws</b>  \n").text.text)
    }
}
