package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
}
