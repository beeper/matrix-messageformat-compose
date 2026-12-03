package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class MatrixHtmlParserComplexityTest {
    private val parser = MatrixHtmlParser()
    private val style = MatrixBodyPreFormatStyle()

    private fun assertFast(block: () -> Unit) {
        val duration = measureTime(block)
        assertTrue(duration < 2.seconds, "took $duration")
    }

    @Test
    fun tabsInCodeBlockAlignToColumns() {
        val result = parser.parseHtml("<pre><code>a\tb\nabc\tc\n\td</code></pre>", style, allowRoomMention = false)
        assertEquals("a       b\nabc     c\n        d", result.text.text)
    }

    @Test
    fun manyTabsAreLinear() {
        val tabs = "\t".repeat(60_000)
        assertFast { parser.parseHtml("<pre><code>$tabs</code></pre>", style, allowRoomMention = false) }
        assertFast { parser.parseHtml("a$tabs", style, allowRoomMention = false) }
        assertFast { parser.parsePlaintext("a$tabs", style, allowRoomMention = false) }
    }

    @Test
    fun manyBlockElementsAreLinear() {
        assertFast { parser.parseHtml("<hr>".repeat(50_000), style, allowRoomMention = false) }
        assertFast { parser.parseHtml("<pre>a</pre>".repeat(50_000), style, allowRoomMention = false) }
        assertFast { parser.parseHtml("a<p>b</p>".repeat(50_000), style, allowRoomMention = false) }
    }

    @Test
    fun styleTextEndingInNewlineCountsAsSeparation() {
        val newlineStyle = MatrixBodyPreFormatStyle(
            formatTableFallback = { "table\n" },
            formatInlineImageFallback = { "image\n" },
        )
        assertEquals(
            "\u200Btable\n\u00A0\n",
            parser.parseHtml("<table><tr><td>a</td></tr></table><hr>", newlineStyle, allowRoomMention = false).text.text,
        )
        assertEquals(
            "image\n\u00A0\n",
            parser.parseHtml("<img src=\"mxc://example.org/a\"><hr>", newlineStyle, allowRoomMention = false).text.text,
        )
    }
}
