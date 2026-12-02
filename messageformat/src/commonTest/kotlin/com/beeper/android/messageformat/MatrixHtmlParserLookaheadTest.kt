package com.beeper.android.messageformat

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.TextNode
import kotlin.test.Test
import kotlin.test.assertEquals

class MatrixHtmlParserLookaheadTest {
    private fun documentWithBlankSiblings(count: Int): Document {
        val doc = Jsoup.parseBodyFragment("")
        val body = doc.body()
        body.appendChild(TextNode("a"))
        repeat(count) { body.appendChild(TextNode(" ")) }
        body.appendElement("ul").appendElement("li").appendText("b")
        return doc
    }

    private fun parse(doc: Document) = MatrixHtmlParser().parseHtml(doc, MatrixBodyPreFormatStyle(), allowRoomMention = false)

    @Test
    fun manyBlankTextSiblingsDoNotRecurse() {
        val expected = parse(documentWithBlankSiblings(1))
        val doc = documentWithBlankSiblings(10_000)
        var result: MatrixBodyParseResult? = null
        var error: Throwable? = null
        val thread = Thread(null, { result = parse(doc) }, "small-stack", 256 * 1024)
        thread.setUncaughtExceptionHandler { _, e -> error = e }
        thread.start()
        thread.join()
        error?.let { throw it }

        assertEquals(expected.text.text, result?.text?.text)
    }
}
