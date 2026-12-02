package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertEquals

class MatrixHtmlParserCompressorTest {
    @Test
    fun placeholderShapedTextDoesNotThrow() {
        val parser = MatrixHtmlParser()
        listOf(
            "%%%~COMPRESS~PRE~5~%%%",
            "<b>x</b> %%%~COMPRESS~PRE~99999999999~%%%",
        ).forEach { input ->
            val result = parser.parseHtml(input, MatrixBodyPreFormatStyle(), allowRoomMention = false)
            assertEquals(true, result.text.text.contains("%%%~COMPRESS~PRE~"), result.text.text)
        }
    }
}
