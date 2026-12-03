package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownFlavour
import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownEscaperTest {

    private val flavour = MatrixMarkdownFlavour(MarkdownFeature.ALL, stripEscapeBackslashes = true)

    private fun escaped(
        tableCell: Boolean = false,
        features: Set<MarkdownFeature> = MarkdownFeature.ALL,
        build: Markdown.() -> Unit,
    ) = Markdown().apply(build).escaped(MarkdownEscaper(features, tableCell, flavour::bareLinkRanges))

    private fun escapedText(text: String, tableCell: Boolean = false) = escaped(tableCell) { appendText(text) }.text.toString()

    @Test
    fun textThatWouldFormatIsEscaped() {
        assertEquals("\\*a\\* \\_b\\_ \\`c\\` \\~\\~d\\~\\~ \\|\\|e\\|\\|", escapedText("*a* _b_ `c` ~~d~~ ||e||"))
        assertEquals("2 * 3, a_b, ~5, a | b", escapedText("2 * 3, a_b, ~5, a | b"))
        assertEquals("a\\\\\\*", escapedText("a\\*"))
    }

    @Test
    fun syntaxIsLeftAloneButSeenByTheTextNextToIt() {
        assertEquals("**a\\***", escaped { appendSyntax("**"); appendText("a*"); appendSyntax("**") }.text.toString())
        assertEquals("\\![x](u)", escaped { appendText("!"); appendSyntax("[x](u)") }.text.toString())
        assertEquals("a!", escaped { appendText("a!") }.text.toString())
        assertEquals("\\|||x||", escaped { appendText("|"); appendSyntax("||x||") }.text.toString())
    }

    @Test
    fun lineStartsThatWouldStartBlocksAreEscaped() {
        assertEquals("\\# a\n1\\. b\n\\- c\n\\> d\n  \\+ e", escapedText("# a\n1. b\n- c\n> d\n  + e"))
        assertEquals("a # b 1. c - d", escapedText("a # b 1. c - d"))
        assertEquals("1\\. x", escaped { appendText("1"); appendText(". x") }.text.toString())
        assertEquals("**# a", escaped { appendSyntax("**"); appendText("# a") }.text.toString())
    }

    @Test
    fun bracketsAreEscapedWhereTheyWouldLink() {
        assertEquals("[a] and (b)", escapedText("[a] and (b)"))
        assertEquals("\\[a](b)", escapedText("[a](b)"))
        assertEquals("\\[a\\]", escaped { appendText("[a]", linkLabel = true) }.text.toString())
        assertEquals("\\<https://x.org> a < b", escapedText("<https://x.org> a < b"))
    }

    @Test
    fun pipesAreEscapedInTableCells() {
        assertEquals("a\\|b", escapedText("a|b", tableCell = true))
        assertEquals("https://x.org/a\\|b", escapedText("https://x.org/a|b", tableCell = true))
    }

    @Test
    fun bareLinksStayAsTheyAre() {
        assertEquals("https://x.org/__a__ \\*b\\*", escapedText("https://x.org/__a__ *b*"))
        assertEquals("www.x.org/a_b_ c", escapedText("www.x.org/a_b_ c"))
        assertEquals("\\[see https://x.org/a](b)", escapedText("[see https://x.org/a](b)"))
    }

    @Test
    fun escapesThatABareLinkWouldEndWithAreLeftOut() {
        val boldLink = escaped { appendSyntax("**"); appendText("https://x.org/a"); appendSyntax("**"); appendText("*") }
        assertEquals("**https://x.org/a***", boldLink.text.toString())
        assertEquals("https://x.org/a*, \\*b", escapedText("https://x.org/a*, *b"))
    }

    @Test
    fun entitiesAreNotReadAsTextAndKeepTheirPlace() {
        val markdown = escaped {
            appendText("*a* ")
            appendEntity("www.x.org") { start, end -> MatrixInlineEntity.UserMention(start, end, "@x:example.org") }
            appendText("*b*")
        }
        assertEquals("\\*a\\* www.x.org\\*b\\*", markdown.text.toString())
        assertEquals(listOf<MatrixInlineEntity>(MatrixInlineEntity.UserMention(6, 15, "@x:example.org")), markdown.entities)
    }

    @Test
    fun onlyEnabledFeaturesAreEscaped() {
        assertEquals("\\*a\\* # b `c`", escaped(features = setOf(MarkdownFeature.BOLD)) { appendText("*a* # b `c`") }.text.toString())
        assertEquals("*a*", escaped(features = emptySet()) { appendText("*a*") }.text.toString())
    }
}
