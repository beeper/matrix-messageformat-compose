package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import com.beeper.android.messageformat.markdown.MarkdownFeature
import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.assertEquals

class InlineTest {

    private fun text(text: String) = Inline.Text(text)
    private fun strong(vararg children: Inline) = Inline.Formatted(Formatting.STRONG, "", children.toList())
    private fun emphasis(vararg children: Inline) = Inline.Formatted(Formatting.EMPHASIS, "", children.toList())

    private fun read(html: String, features: Set<MarkdownFeature> = MarkdownFeature.ALL, tableCell: Boolean = false) =
        InlineReader(features, MatrixBodyPreFormatStyle(), allowRoomMention = false)
            .read(Jsoup.parseBodyFragment(html).body().childNodes(), singleLine = false, tableCell = tableCell)

    private fun written(vararg nodes: Inline) = Markdown().also { InlineWriter(it).write(nodes.toList()) }.text.toString()

    @Test
    fun adjacentContentOfTheSameKindMerges() {
        assertEquals(listOf(text("ab")), listOf(text("a"), text("b")).mergedAdjacent())
        assertEquals(listOf(Inline.Code("ab")), listOf(Inline.Code("a"), Inline.Code("b")).mergedAdjacent())
        assertEquals(listOf(strong(text("ab"))), listOf(strong(text("a")), strong(text("b"))).mergedAdjacent())
        assertEquals(listOf(strong(text("a")), emphasis(text("b"))), listOf(strong(text("a")), emphasis(text("b"))).mergedAdjacent())
        val spoilers = listOf(Inline.Formatted(Formatting.SPOILER, "r", listOf(text("a"))), Inline.Formatted(Formatting.SPOILER, "s", listOf(text("b"))))
        assertEquals(listOf(Inline.Formatted(Formatting.SPOILER, "r", listOf(text("ab")))), spoilers.mergedAdjacent())
    }

    @Test
    fun whitespaceAtTheEdgesOfFormattingGoesOutside() {
        assertEquals(listOf(text(" "), strong(text("a")), text(" ")), listOf(strong(text(" a "))).withBlankEdgesOutside())
        assertEquals(listOf(text(" ")), listOf(strong(emphasis(text(" ")))).withBlankEdgesOutside())
        assertEquals(
            listOf(text(" "), strong(emphasis(text("a")), text(" b"))),
            listOf(strong(emphasis(text(" a")), text(" b"))).withBlankEdgesOutside(),
        )
        assertEquals(
            listOf(text(" "), Inline.Link(listOf(text("a")), "](u)"), text(" ")),
            listOf(Inline.Link(listOf(text(" a ")), "](u)")).withBlankEdgesOutside(),
        )
    }

    @Test
    fun edgePunctuationSplitsOffText() {
        assertEquals(Triple("(", listOf<Inline>(text("a")), ")"), listOf(text("(a)")).splitEdgePunctuation())
        assertEquals(Triple("!!", emptyList<Inline>(), ""), listOf(text("!!")).splitEdgePunctuation())
        assertEquals(Triple("", listOf<Inline>(Inline.Code("(")), ""), listOf(Inline.Code("(")).splitEdgePunctuation())
    }

    @Test
    fun outlinesTellWhatDelimitersSee() {
        assertEquals("a`[)", listOf(text("a"), Inline.Code("x"), Inline.Link(listOf(text("y")), "](u)")).outline())
        assertEquals("(.(a).)", strong(text("(a)")).outline)
    }

    @Test
    fun codeIsFencedByMoreBackticksThanItHas() {
        assertEquals("`a`", Inline.Code("a").syntax)
        assertEquals("``a`b``", Inline.Code("a`b").syntax)
        assertEquals("`` `a ``", Inline.Code("`a").syntax)
    }

    @Test
    fun readsHtmlAsWhatIsWritten() {
        assertEquals(listOf(text("a "), strong(text("b"), emphasis(text("c"))), text(" d")), read("a <b>b<i>c</i></b> d"))
        assertEquals(listOf(strong(text("ab"))), read("<b>a<strong>b</strong></b>"))
        assertEquals(listOf(text("a"), Inline.Code("b|c")), read("<u>a</u><code>b|c</code>"))
        assertEquals(listOf(text("ab|c")), read("<u>a</u><code>b|c</code>", tableCell = true))
        assertEquals(listOf(text("ab")), read("a<b>b</b>", features = setOf(MarkdownFeature.ITALIC)))
        assertEquals(listOf(Inline.Link(listOf(text("a")), "](https://e.org/x%20y \"t\")")), read("<a href=\"https://e.org/x y\" title=\"t\">a</a>"))
        assertEquals(listOf(text("https://e.org")), read("<a href=\"https://e.org\">https://e.org</a>"))
    }

    @Test
    fun writesFormattingInDelimitersThatFit() {
        assertEquals("a*b*c", written(text("a"), emphasis(text("b")), text("c")))
        assertEquals("a *b* c", written(text("a "), emphasis(text("b")), text(" c")))
        assertEquals("**_a_**", written(strong(emphasis(text("a")))))
        assertEquals("x(**a**)y", written(text("x"), strong(text("(a)")), text("y")))
        assertEquals("snake_case", written(text("snake"), emphasis(text("_")), text("case")))
    }
}
