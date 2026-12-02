package com.beeper.android.messageformat

import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals

class AutoLinkTest {
    private val parser = MatrixHtmlParser()

    @Test
    fun longUrlIsRenderedWithoutLink() {
        val url = "https://example.com/" + "a".repeat(60_000)
        val input = "see $url and https://example.org"
        val style = MatrixBodyPreFormatStyle()

        listOf(
            parser.parsePlaintext(input, style, allowRoomMention = false),
            parser.parseHtml(input, style, allowRoomMention = false),
        ).forEach { result ->
            assertEquals(input, result.text.text)
            val links = result.text.getStringAnnotations(MatrixBodyAnnotations.WEB_LINK, 0, result.text.length)
            assertEquals(listOf("https://example.org"), links.map { it.item })
        }
    }

    @Test
    fun regexStackOverflowKeepsText() {
        val input = "a".repeat(4000) + " c"
        val style = MatrixBodyPreFormatStyle(autoLinkUrlPattern = Pattern.compile("(a|b)*c"))
        // Loading the classes involved doesn't fit on the small stack below
        parser.parsePlaintext("a", style, allowRoomMention = false)
        parser.parseHtml("a", style, allowRoomMention = false)
        var results: List<MatrixBodyParseResult> = emptyList()
        var error: Throwable? = null
        val thread = Thread(null, {
            results = listOf(
                parser.parsePlaintext(input, style, allowRoomMention = false),
                parser.parseHtml(input, style, allowRoomMention = false),
            )
        }, "small-stack", 64 * 1024)
        thread.setUncaughtExceptionHandler { _, e -> error = e }
        thread.start()
        thread.join()
        error?.let { throw it }
        assertEquals(listOf(input, input), results.map { it.text.text })
    }
}
