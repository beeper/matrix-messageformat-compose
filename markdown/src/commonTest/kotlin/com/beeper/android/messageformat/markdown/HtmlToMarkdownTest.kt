package com.beeper.android.messageformat.markdown

import com.beeper.android.messageformat.InlineImageInfo
import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import kotlin.test.Test
import kotlin.test.assertEquals

class HtmlToMarkdownTest {

    private val parser = MatrixMarkdownParser(MarkdownFeature.ALL)

    /** Asserts that [markdown] is what the composer gets back for the HTML it sends for [markdown]. */
    private fun assertRoundTrip(markdown: String, vararg entities: MatrixInlineEntity, parser: MatrixMarkdownParser = this.parser) {
        val content = MatrixMarkdownContent(markdown, entities.toList())
        val html = parser.toHtml(content)
        val parsed = parser.fromHtml(html)
        assertEquals(content, parsed, "HTML: $html")
        assertEquals(html, parser.toHtml(parsed))
    }

    private fun markdown(html: String, parser: MatrixMarkdownParser = this.parser) = parser.fromHtml(html).text

    @Test
    fun literalMarkdownCharactersStayLiteral() {
        assertEquals("**Note:** 2\\*3\\*4 = 24", markdown("<strong>Note:</strong> 2*3*4 = 24"))
        assertRoundTrip("**Note:** 2\\*3\\*4 = 24")
        assertRoundTrip("snake_case and \\_\\_init\\_\\_ and a \\`tick\\`")
        assertRoundTrip("\\~\\~not struck\\~\\~ and \\|\\|not hidden\\|\\|")
        assertRoundTrip("\\[not a link](https://example.org) and \\<https://example.org>")
        assertRoundTrip("a backslash \\\\\\* before a star, C:\\Users stays")
    }

    @Test
    fun charactersThatCantFormatStayUnescaped() {
        assertRoundTrip("2 * 3 * 4 and a_b_c and [brackets] and ~5€ and a | b and a < b > c")
    }

    @Test
    fun lineStartsThatWouldStartBlocksAreEscaped() {
        assertRoundTrip("\\# not a heading")
        assertRoundTrip("\\> not a quote")
        assertRoundTrip("\\- not a list")
        assertRoundTrip("1\\. not a list")
        assertRoundTrip("\\---")
        assertRoundTrip("line\n\\- not a list either")
        assertRoundTrip("#hashtag and 2024. was a year")
    }

    @Test
    fun formatting() {
        assertRoundTrip("**bold** *italic* ~~struck~~ `code` ||spoiler|| ||reason|spoiler||")
        assertRoundTrip("**bold _and italic_**")
        assertRoundTrip("one\ntwo\n\nnew paragraph")
        assertRoundTrip("``code with ` tick``")
    }

    @Test
    fun whitespaceStaysOutsideOfFormatting() {
        assertEquals("a **b** c", markdown("a<strong> b </strong>c"))
    }

    private fun reparsedHtml(html: String) = parser.toHtml(parser.fromHtml(html))

    @Test
    fun adjacentFormattingOfTheSameKindMerges() {
        assertEquals("<strong>ab</strong>", reparsedHtml("<strong>a</strong><b>b</b>"))
        assertEquals("<code>ab</code>", reparsedHtml("<code>a</code><code>b</code>"))
        assertEquals("<strong>ab</strong>", reparsedHtml("<strong>a</strong><u><b>b</b></u>"))
        assertEquals("<strong><em>a b</em></strong>", reparsedHtml("<b><i>a </i></b><b><i>b</i></b>"))
    }

    @Test
    fun formattingAroundNestedBlocksStays() {
        assertEquals("<strong>x</strong>", reparsedHtml("<b><p>x</p></b>"))
        assertEquals("x( <em>a</em> )y", reparsedHtml("x<em>( a )</em>y"))
    }

    @Test
    fun adjacentFormattingOfDifferentKindsStaysApart() {
        assertEquals("<em>a</em><strong>b</strong>", reparsedHtml("<em>a</em><strong>b</strong>"))
        assertEquals("<strong>a</strong><em>b</em>", reparsedHtml("<strong>a</strong><em>b</em>"))
        assertEquals("<em><strong>a</strong> b</em>", reparsedHtml("<em><strong>a</strong> b</em>"))
    }

    @Test
    fun nestedFormattingAtTheEdgeOfAWordStays() {
        assertEquals("<strong><em>a</em></strong>", reparsedHtml("<strong><em>a</em></strong>"))
        assertEquals("<strong>a<em>b</em></strong>", reparsedHtml("<strong>a<em>b</em></strong>"))
        assertEquals("x<em><strong>a</strong>b</em>", reparsedHtml("x<em><strong>a</strong>b</em>"))
        assertEquals("x<strong><em>a</em>b</strong>y", reparsedHtml("x<strong><em>a</em>b</strong>y"))
        // Only sharing both runs keeps both here, which swaps their nesting
        assertEquals("<em><strong>a</strong></em>x", reparsedHtml("<strong><em>a</em></strong>x"))
        assertEquals("<strong>a</strong><em>b</em>x", reparsedHtml("<strong>a</strong><em>b</em>x"))
        assertEquals("<em>a<strong>b</strong></em><strong>c</strong>", reparsedHtml("<em>a<strong>b</strong></em><strong>c</strong>"))
        assertEquals("<strong>a<em>b</em></strong><em>c</em>", reparsedHtml("<strong>a<em>b</em></strong><em>c</em>"))
        assertEquals("<strong>*<del>a</del>*x</strong>x", reparsedHtml("<strong>*<del>a</del>*x</strong>x"))
    }

    @Test
    fun formattingThatCantBeMarkdownStaysText() {
        assertEquals("a:b", reparsedHtml("a<del>:</del>b"))
        assertEquals("snake_case", reparsedHtml("snake<em>_</em>case"))
        assertEquals("y<a href=\"https://e.org\">l</a>y", reparsedHtml("y<strong><a href=\"https://e.org\">l</a></strong>y"))
        assertEquals("<code>x</code>y", reparsedHtml("<strong><code>x</code></strong>y"))
    }

    @Test
    fun formattingNextToPunctuationStaysWhereMarkdownCanExpressIt() {
        assertEquals("<strong>Note</strong>:Text", reparsedHtml("<strong>Note:</strong>Text"))
        assertEquals("<strong>\uD83D\uDE00</strong>x", reparsedHtml("<strong>\uD83D\uDE00</strong>x"))
        assertEquals("x(<strong>a</strong>)y", reparsedHtml("x<em><strong>(a)</strong></em>y"))
        assertEquals("<strong>Note:</strong> Text", reparsedHtml("<strong>Note:</strong> Text"))
        assertEquals("a<em>b</em>c", reparsedHtml("a<em>b</em>c"))
        assertEquals("(<em>bar</em>)", reparsedHtml("(<em>bar</em>)"))
    }

    @Test
    fun spoilersStayHidden() {
        assertEquals("x<span data-mx-spoiler=\"r\">!!!</span>.", reparsedHtml("x<span data-mx-spoiler=\"r\">!!!</span>."))
        assertEquals("x(<span data-mx-spoiler>a</span>)y", reparsedHtml("x<span data-mx-spoiler>(a)</span>y"))
        // Pipes next to the spoiler delimiters can't stay inside of them
        assertEquals("|<span data-mx-spoiler>secret</span>|", reparsedHtml("<span data-mx-spoiler>|secret|</span>"))
        assertEquals(
            "<span data-mx-spoiler=\"r\">ab</span>",
            reparsedHtml("<span data-mx-spoiler=\"r\">a</span><span data-mx-spoiler>b</span>"),
        )
    }

    @Test
    fun pipesInTableCodeStayInTheirCell() {
        assertEquals(
            "<table><thead><tr><th>x|y</th><th>z</th></tr></thead></table>",
            reparsedHtml("<table><thead><tr><th><code>x|y</code></th><th>z</th></tr></thead></table>"),
        )
    }

    @Test
    fun emotesWithoutShortcodeAreSentWithoutEmptyAttributes() {
        assertEquals("<img src=\"mxc://x/y\" data-mx-emoticon>", reparsedHtml("<img src=\"mxc://x/y\" data-mx-emoticon>"))
    }

    @Test
    fun links() {
        assertRoundTrip("[text](https://example.org/a_b \"title\")")
        assertRoundTrip("[parens](https://example.org/a_\\(b\\)%20c)")
        assertRoundTrip("[**bold** link](https://example.org)")
        assertRoundTrip("[room](https://matrix.to/#/#room:example.org)")
        assertEquals("see https://example.org/a_b", markdown("see <a href=\"https://example.org/a_b\">https://example.org/a_b</a>"))
    }

    @Test
    fun blocks() {
        assertRoundTrip("# Heading\n\n### Smaller *heading*")
        assertRoundTrip("> quote\n> lines\n>\n> - with a list")
        assertRoundTrip("- one\n- two\n  - nested\n- three")
        assertRoundTrip("3. three\n4. four\n7. seven")
        assertRoundTrip("- loose\n\n- list")
        assertRoundTrip("```kotlin\nval a = \"**not bold**\"\n```")
        assertRoundTrip("````\n```\n````")
        assertRoundTrip("before\n\n---\n\nafter")
        assertRoundTrip("| a | b\\|c |\n| --- | --- |\n| **1** |  |")
    }

    @Test
    fun emptyFormattingIsLeftOut() {
        assertEquals("", markdown("<strong><em></em></strong>"))
        assertEquals("", markdown("<del><span data-mx-spoiler></span></del>"))
        assertEquals("a<br>b", reparsedHtml("a<strong><em><br></em></strong>b"))
    }

    @Test
    fun bareLinksStayUnescaped() {
        assertRoundTrip("https://example.org/__init__ and www.example.org/a_b_ and https://example.org/*a*")
        assertEquals("https://example.org/__init__", markdown("<a href=\"https://example.org/__init__\">https://example.org/__init__</a>"))
        assertEquals("see <strong>https://example.org/__init__</strong> now", reparsedHtml("see <strong>https://example.org/__init__</strong> now"))
        assertEquals("_a https://example.org/_", reparsedHtml("_a https://example.org/_"))
    }

    @Test
    fun textAndFormattingNextToBareLinksStay() {
        val table = "<table><thead><tr><th>https://x.org/a|b</th><th>c</th></tr></thead></table>"
        assertEquals(table, reparsedHtml(table))
        assertEquals("[see https://x.org/a](https://y.org)", reparsedHtml("[see https://x.org/a](https://y.org)"))
        assertEquals("<strong>https://a.org/x</strong>*", reparsedHtml("<strong>https://a.org/x</strong>*"))
    }

    @Test
    fun textBeforeOtherSyntaxStaysText() {
        assertEquals("!<a href=\"https://e.org\">x</a>", reparsedHtml("!<a href=\"https://e.org\">x</a>"))
        assertEquals("[a](https://example.org)", reparsedHtml("<u>[a]</u>(https://example.org)"))
        assertEquals("1. x", reparsedHtml("<u>1</u>. x"))
        assertEquals("&lt;https://x.org&gt;", reparsedHtml("<u>&lt;</u>https://x.org>"))
        assertEquals("*a* ||b|| ~~c~~", reparsedHtml("<u>*</u>a* <u>|</u>|b|<u>|</u> <u>~</u>~c~<u>~</u>"))
        assertEquals("https://a.org/x**b**", reparsedHtml("https://a.org/x**<u>b</u>**"))
    }

    @Test
    fun entitiesStayInPlaceAfterEscapedText() {
        val html = "*a* <a href=\"https://matrix.to/#/@bob:example.org\">www.bob.org</a>*b*"
        val content = parser.fromHtml(html)
        assertEquals("\\*a\\* www.bob.org\\*b\\*", content.text)
        assertEquals(listOf(MatrixInlineEntity.UserMention(6, 17, "@bob:example.org")), content.entities)
        assertEquals(html, parser.toHtml(content))
    }

    @Test
    fun plainTextKeepsItsTextAndGetsRoomMentionsIfAllowed() {
        assertEquals(MatrixMarkdownContent("*a*\n\n@room"), parser.fromPlainText("*a*\n\n@room"))
        assertEquals(
            MatrixMarkdownContent("*a*\n\n@All @All", listOf(MatrixInlineEntity.RoomMention(5, 9), MatrixInlineEntity.RoomMention(10, 14))),
            MatrixMarkdownParser(MarkdownFeature.ALL, MatrixBodyPreFormatStyle(formatRoomMention = { "@All" }))
                .fromPlainText("*a*\n\n@All @All", allowRoomMention = true),
        )
        assertEquals(MatrixMarkdownContent("@everyone"), parser.fromPlainText("@everyone", allowRoomMention = true))
    }

    @Test
    fun pastedRoomMentionsShownDifferentlyBecomeText() {
        val content = MatrixMarkdownContent(
            "@room @everyone",
            listOf(MatrixInlineEntity.RoomMention(0, 5), MatrixInlineEntity.RoomMention(6, 15)),
        )
        assertEquals(
            MatrixMarkdownContent("@room @everyone", listOf(MatrixInlineEntity.RoomMention(0, 5))),
            parser.resolvePasted(content, allowRoomMention = true),
        )
        assertEquals(MatrixMarkdownContent("@room @everyone"), parser.resolvePasted(content, allowRoomMention = false))
    }

    @Test
    fun pastedEntitiesAreWhatTheResolverMakesOfThem() {
        val content = MatrixMarkdownContent(
            "@Al, @Mal and @Bob",
            listOf(
                MatrixInlineEntity.UserMention(0, 3, "@alice:example.org"),
                MatrixInlineEntity.UserMention(5, 9, "@mallory:example.org"),
                MatrixInlineEntity.UserMention(14, 18, "@bob:example.org", contentText = "Bob"),
            ),
        )
        val resolved = parser.resolvePasted(content, allowRoomMention = false) { pasted ->
            val mention = pasted.entity as MatrixInlineEntity.UserMention
            when (mention.userId) {
                "@alice:example.org" -> PastedEntity(mention.copy(contentText = "Alice"), "@Alice Liddell")
                "@mallory:example.org" -> null
                else -> pasted
            }
        }
        assertEquals(
            MatrixMarkdownContent(
                "@Alice Liddell, @Mal and @Bob",
                listOf(
                    MatrixInlineEntity.UserMention(0, 14, "@alice:example.org", contentText = "Alice"),
                    MatrixInlineEntity.UserMention(25, 29, "@bob:example.org", contentText = "Bob"),
                ),
            ),
            resolved,
        )
    }

    @Test
    fun entitiesPastedAsTextStayLiteral() {
        val content = MatrixMarkdownContent(
            "*Alice* and @john_doe and *x",
            listOf(
                MatrixInlineEntity.UserMention(0, 7, "@alice:example.org"),
                MatrixInlineEntity.UserMention(12, 21, "@john:example.org"),
                MatrixInlineEntity.UserMention(27, 28, "@x:example.org"),
            ),
        )
        assertEquals(
            MatrixMarkdownContent(
                "\\*Alice\\* and @john_doe and *x",
                listOf(MatrixInlineEntity.UserMention(29, 30, "@x:example.org")),
            ),
            parser.resolvePasted(content, allowRoomMention = false) { it.takeIf { it.text == "x" } },
        )
    }

    @Test
    fun backslashesBeforeEntitiesPastedAsTextStayLiteral() {
        val content = MatrixMarkdownContent(
            "\\@Al \\_x_ \\\\@Bo",
            listOf(
                MatrixInlineEntity.UserMention(1, 4, "@al:example.org"),
                MatrixInlineEntity.UserMention(6, 9, "@x:example.org"),
                MatrixInlineEntity.UserMention(12, 15, "@bo:example.org"),
            ),
        )
        val pasted = parser.resolvePasted(content, allowRoomMention = false) { null }
        assertEquals(MatrixMarkdownContent("\\\\@Al \\\\\\_x\\_ \\\\@Bo"), pasted)
        assertEquals("\\@Al \\_x_ \\@Bo", parser.toHtml(pasted))
        val adjacent = MatrixMarkdownContent(
            "Al\\Bo",
            listOf(MatrixInlineEntity.UserMention(0, 3, "@al:example.org"), MatrixInlineEntity.UserMention(3, 5, "@bo:example.org")),
        )
        assertEquals("Al\\Bo", parser.toHtml(parser.resolvePasted(adjacent, allowRoomMention = false) { null }))
    }

    @Test
    fun pastedImagesTheStyleRejectsBecomeText() {
        val style = MatrixBodyPreFormatStyle(isValidInlineImageUri = { it == "mxc://a/ok" })
        val image = { start: Int, end: Int, uri: String -> MatrixInlineEntity.InlineImage.customEmote(start, end, "e", uri) }
        val content = MatrixMarkdownContent(":e: :e:", listOf(image(0, 3, "mxc://a/ok"), image(4, 7, "mxc://b/no")))
        assertEquals(
            MatrixMarkdownContent(":e: :e:", listOf(image(0, 3, "mxc://a/ok"))),
            MatrixMarkdownParser(MarkdownFeature.ALL, style).resolvePasted(content, allowRoomMention = false),
        )
    }

    @Test
    fun roomMentionsBecomeEntitiesOnlyIfAllowed() {
        val html = "hi @room, <strong>@room</strong> <code>@room</code>"
        assertEquals(MatrixMarkdownContent("hi @room, **@room** `@room`", emptyList()), parser.fromHtml(html))
        assertEquals(
            MatrixMarkdownContent(
                "hi @All, **@All** `@room`",
                listOf(MatrixInlineEntity.RoomMention(3, 7), MatrixInlineEntity.RoomMention(11, 15)),
            ),
            MatrixMarkdownParser(MarkdownFeature.ALL, MatrixBodyPreFormatStyle(formatRoomMention = { "@All" }))
                .fromHtml(html, allowRoomMention = true),
        )
        assertEquals("x<strong>@room</strong>y", parser.toHtml(parser.fromHtml("x<strong>@room</strong>y", allowRoomMention = true)))
        assertEquals(
            MatrixMarkdownContent("@room master", listOf(MatrixInlineEntity.UserMention(0, 12, "@bob:example.org"))),
            parser.fromHtml("<a href=\"https://matrix.to/#/@bob:example.org\">@room master</a>", allowRoomMention = true),
        )
        // Punctuation that goes outside of the delimiters stops at the mention
        mapOf(
            "x<em>(@room)</em>y" to "x(<em>@room</em>)y",
            "x<strong>@room!</strong>y" to "x<strong>@room</strong>!y",
            "x<span data-mx-spoiler>(@room)</span>y" to "x(<span data-mx-spoiler>@room</span>)y",
        ).forEach { (html, reparsed) ->
            val content = parser.fromHtml(html, allowRoomMention = true)
            val mention = content.entities.single() as MatrixInlineEntity.RoomMention
            assertEquals("@room", content.text.substring(mention.start, mention.end))
            assertEquals(reparsed, parser.toHtml(content))
        }
    }

    @Test
    fun mentionsAndImagesBecomeEntities() {
        assertRoundTrip("hi Bob [away] ping", MatrixInlineEntity.UserMention(3, 13, "@bob:example.org"))
        assertRoundTrip("**Alice**", MatrixInlineEntity.UserMention(2, 7, "@alice:example.org"))
        assertRoundTrip(
            "an :cat: emote",
            // The sent size keeps the image's aspect ratio at the sent height
            MatrixInlineEntity.InlineImage.customEmote(3, 8, "cat", "mxc://x/cat", body = "A cat", width = 64, height = 32),
        )
        val image = InlineImageInfo("mxc://x/photo", isEmote = false, width = 300, height = 200, title = null, alt = "photo")
        assertRoundTrip("a photo", MatrixInlineEntity.InlineImage(2, 7, image))
    }

    @Test
    fun webImagesStayMarkdownImages() {
        assertRoundTrip("a ![web *image*](https://example.org/a.png \"title\")")
    }

    @Test
    fun mautrixEmotes() {
        val content = parser.fromHtml("<img src=\"mxc://x/cat\" alt=\":cat:\" title=\"Emoji: A cat\" data-mx-emoticon height=\"32\">")
        assertEquals(":cat:", content.text)
        val emote = content.entities.single() as MatrixInlineEntity.InlineImage
        assertEquals("cat", emote.image.emoteShortcode)
    }

    @Test
    fun formattingWithoutMarkdownBecomesText() {
        assertEquals("under x2 red", markdown("<u>under</u> x<sup>2</sup> <font color=\"red\">red</font>"))
        assertEquals("Summary\n\nhidden", markdown("<details><summary>Summary</summary>hidden</details>"))
        val noImages = MatrixMarkdownParser(MarkdownFeature.ALL - MarkdownFeature.IMAGE)
        assertEquals("a web image", markdown("a <img src=\"https://example.org/a.png\" alt=\"web image\">", noImages))
    }

    @Test
    fun foreignHtml() {
        assertEquals("reply", markdown("<mx-reply><blockquote>quoted</blockquote></mx-reply>reply"))
        assertEquals("a\n\nb", markdown("<p>a</p>\n<p>b</p>\n"))
        assertEquals("one two", markdown("one\n  two"))
        assertEquals("| a | b |\n| --- | --- |\n| c | d |", markdown("<table><tr><td>a</td><td>b</td></tr><tr><td>c</td><td>d</td></tr></table>"))
    }

    @Test
    fun disabledFeaturesStayText() {
        val plain = MatrixMarkdownParser(setOf(MarkdownFeature.BOLD))
        assertEquals("**bold** # a\\*b\\*c code", markdown("<strong>bold</strong> # a*b*c <code>code</code>", plain))
        assertEquals("heading", markdown("<h1>heading</h1>", plain))
        val none = MatrixMarkdownParser(emptySet())
        assertEquals("a*b* \\# x", markdown("a*b* \\# x", none))
    }
}
