package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MatrixHtmlParserCodeBlockTest {
    private val parser = MatrixHtmlParser()
    private val style = MatrixBodyPreFormatStyle(scrollCodeBlocks = true)

    private fun MatrixBodyParseResult.scrollingLines(): Int =
        inlineCodeBlocks.values.sumOf { it.lines.size } +
            inlineTables.values.sumOf { table ->
                table.rows.sumOf { row -> row.cells.sumOf { it.content.scrollingLines() } }
            }

    private fun codeBlock(lines: Int) = "<pre><code>${(1..lines).joinToString("\n") { "line $it" }}</code></pre>"

    @Test
    fun scrollsCodeBlocksWithinLimit() {
        val result = parser.parseHtml(codeBlock(MAX_SCROLLING_CODE_LINES), style, allowRoomMention = false)
        assertEquals(MAX_SCROLLING_CODE_LINES, result.scrollingLines())
    }

    @Test
    fun wrapsCodeBlockPastLimit() {
        val lines = 20_000
        val result = parser.parseHtml("${codeBlock(2)}<p>a</p>${codeBlock(lines)}", style, allowRoomMention = false)
        assertEquals(2, result.scrollingLines())
        assertTrue(result.text.text.contains("line $lines"))
    }

    @Test
    fun limitCoversManyBlocks() {
        val result = parser.parseHtml("<p>a</p>${codeBlock(1)}".repeat(5_000), style, allowRoomMention = false)
        assertEquals(MAX_SCROLLING_CODE_LINES, result.scrollingLines())
    }

    @Test
    fun limitIsSharedWithTableCells() {
        val cells = "<td>${codeBlock(1)}</td>".repeat(10)
        val table = "<table>${"<tr>$cells</tr>".repeat(20)}</table>"
        val result = parser.parseHtml(table, style, allowRoomMention = false)
        assertEquals(MAX_SCROLLING_CODE_LINES, result.scrollingLines())
    }
}
