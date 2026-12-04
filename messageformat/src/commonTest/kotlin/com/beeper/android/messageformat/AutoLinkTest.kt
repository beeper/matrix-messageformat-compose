package com.beeper.android.messageformat

import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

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
    fun matrixIdsAreLinked() {
        val input = "@carol:example.org: ping @alice:example.org, (@bob=1/x:matrix.example.org:8448) and #room:example.org!"
        val result = parser.parsePlaintext(input, MatrixBodyPreFormatStyle(), allowRoomMention = false).text

        val mentions = result.getStringAnnotations(MatrixBodyAnnotations.USER_MENTION, 0, result.length)
        assertEquals(
            listOf("@carol:example.org", "@alice:example.org", "@bob=1/x:matrix.example.org:8448"),
            mentions.map { input.substring(it.start, it.end) },
        )
        assertEquals(
            MatrixToLink.UserMention("@alice:example.org", "https://matrix.to/#/@alice:example.org", isAutoLink = true),
            Json.decodeFromString<MatrixToLink>(mentions[1].item),
        )
        val rooms = result.getStringAnnotations(MatrixBodyAnnotations.ROOM_LINK, 0, result.length)
        assertEquals(listOf("#room:example.org"), rooms.map { input.substring(it.start, it.end) })
    }

    @Test
    fun matrixIdLookalikesAreNotLinked() {
        val input = "at @10:30 or #1:2, @a:localhost, mail@x:example.org, https://matrix.to/#/@a:example.org."
        val result = parser.parsePlaintext(input, MatrixBodyPreFormatStyle(), allowRoomMention = false).text

        assertEquals(emptyList(), result.getStringAnnotations(MatrixBodyAnnotations.ROOM_LINK, 0, result.length))
        val mentions = result.getStringAnnotations(MatrixBodyAnnotations.USER_MENTION, 0, result.length)
        assertEquals(
            listOf("https://matrix.to/#/@a:example.org"),
            mentions.map { input.substring(it.start, it.end) },
        )
    }

    @Test
    fun matrixIdWithManyServerLabelsIsLinkedOnSmallStack() {
        val userId = "@a:" + "b.".repeat(50_000) + "c"
        val input = "$userId https://example.org"
        val style = MatrixBodyPreFormatStyle()
        // Loading the classes involved doesn't fit on the small stack below
        parser.parsePlaintext("a", style, allowRoomMention = false)
        var result: MatrixBodyParseResult? = null
        var error: Throwable? = null
        val thread = Thread(null, {
            result = parser.parsePlaintext(input, style, allowRoomMention = false)
        }, "small-stack", 256 * 1024)
        thread.setUncaughtExceptionHandler { _, e -> error = e }
        thread.start()
        thread.join()
        error?.let { throw it }
        val text = result!!.text
        assertEquals(
            listOf(userId),
            text.getStringAnnotations(MatrixBodyAnnotations.USER_MENTION, 0, text.length).map { input.substring(it.start, it.end) },
        )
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
