package com.beeper.android.messageformat

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MatrixHtmlParserDepthTest {
    private val parser = MatrixHtmlParser()
    private val style = MatrixBodyPreFormatStyle()

    private fun nested(depth: Int, wrap: (Element) -> Element): Document {
        val doc = Jsoup.parseBodyFragment("")
        var current = doc.body()
        repeat(depth) { current = wrap(current) }
        current.appendText("deep")
        return doc
    }

    private val chains: Map<String, (Element) -> Element> = mapOf(
        "blockquote" to { it.appendElement("blockquote") },
        "list" to { it.appendElement("ul").appendElement("li") },
        "mention" to { it.appendElement("a").attr("href", "https://matrix.to/#/@a:example.org") },
        "span" to { it.appendElement("span").attr("data-mx-spoiler", "") },
        "table" to { it.appendElement("table").appendElement("tr").appendElement("td") },
        "pre" to { it.appendElement("pre") },
    )

    private fun <T> onSmallStack(block: () -> T): T {
        // Loads the classes involved, which doesn't fit on the small stack below
        val _ = block()
        var result: T? = null
        var error: Throwable? = null
        val thread = Thread(null, { result = block() }, "small-stack", 512 * 1024)
        thread.setUncaughtExceptionHandler { _, e -> error = e }
        thread.start()
        thread.join()
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun deeplyNestedDocumentsParse() {
        chains.forEach { (name, wrap) ->
            val doc = nested(5000, wrap)
            val text = onSmallStack {
                val result = parser.parseHtml(doc, style, allowRoomMention = false)
                StrippedFormattingRenderer.formattedContentToPlainString(result, spoilerReplacement = { it.text })
            }
            assertTrue(text.contains("deep"), "$name: $text")
        }
    }

    @Test
    fun deeplyNestedHtmlStringsParse() {
        listOf("<blockquote>" to "</blockquote>", "<ul><li>" to "</li></ul>", "<b><i>" to "</i></b>").forEach { (open, close) ->
            val html = open.repeat(2000) + "deep" + close.repeat(2000)
            val text = onSmallStack {
                val result = parser.parseHtml(html, style, allowRoomMention = false)
                StrippedFormattingRenderer.formattedContentToPlainString(result)
            }
            assertTrue(text.contains("deep"), "$open: $text")
        }
    }

    @Test
    fun contentBeyondTheDepthLimitIsPlainText() {
        val doc = nested(MAX_ELEMENT_DEPTH + 10) { it.appendElement("b") }
        val result = parser.parseHtml(doc, style, allowRoomMention = false)
        assertEquals("deep", result.text.text)
    }
}
