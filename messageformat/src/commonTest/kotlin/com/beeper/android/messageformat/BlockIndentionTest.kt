package com.beeper.android.messageformat

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class BlockIndentionTest {
    private val parser = MatrixHtmlParser()

    private fun MatrixBodyParseResult.values(tag: String) = text.getStringAnnotations(tag, 0, text.length).map { it.item }

    @Test
    fun headingsCarryTheInnermostIndentedBlock() {
        val result = parser.parseHtml(
            "<h1>top</h1><blockquote><h2>quoted</h2><ul><li>a<ul><li><h3>listed</h3></li></ul></li></ul></blockquote>",
            MatrixBodyPreFormatStyle(),
            allowRoomMention = false,
        )
        val headings = result.values(MatrixBodyAnnotations.HEADING).map { Json.decodeFromString<HeadingAttributes>(it) }
        val bullet = MatrixBodyPreFormatStyle().listBulletForDepth(2)
        assertEquals(
            listOf(
                HeadingAttributes("h1"),
                HeadingAttributes("h2", BlockIndention(MatrixBodyAnnotations.BLOCK_QUOTE, 1)),
                HeadingAttributes("h3", BlockIndention(MatrixBodyAnnotations.UNORDERED_LIST_ITEM, 2, bullet)),
            ),
            headings,
        )
    }

    @Test
    fun topLevelListItemsDoNotIndent() {
        val result = parser.parseHtml("<ul><li><h1>a</h1></li></ul>", MatrixBodyPreFormatStyle(), allowRoomMention = false)
        val heading = Json.decodeFromString<HeadingAttributes>(result.values(MatrixBodyAnnotations.HEADING).single())
        assertEquals(null, heading.indention)
    }

    @Test
    fun detailsCarryRevealIdAndIndention() {
        val result = parser.parseHtml(
            "<blockquote><details><summary>s</summary>content</details></blockquote>",
            MatrixBodyPreFormatStyle(),
            allowRoomMention = false,
        )
        val expected = DetailsAttributes(result.expandableItems.single(), BlockIndention(MatrixBodyAnnotations.BLOCK_QUOTE, 1))
        listOf(MatrixBodyAnnotations.DETAILS_SUMMARY, MatrixBodyAnnotations.DETAILS_CONTENT).forEach { tag ->
            assertEquals(expected, Json.decodeFromString<DetailsAttributes>(result.values(tag).single()))
        }
    }
}
