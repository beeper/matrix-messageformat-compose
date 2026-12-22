package com.beeper.android.messageformat.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class MatrixMarkdownParserTest {

    private fun html(markdown: String, features: Set<MarkdownFeature> = MarkdownFeature.ALL): String =
        MatrixMarkdownParser(features).toHtml(markdown)

    private val closedCodeBlocksOnly = MarkdownFeature.ALL - MarkdownFeature.UNCLOSED_CODE_BLOCK

    @Test
    fun newlinesBecomeLineBreaksInsideEmphasis() {
        assertEquals("<strong>one<br>two</strong>", html("**one\ntwo**"))
    }

    @Test
    fun emphasis() {
        assertEquals("**bold** <em>italic</em>", html("**bold** _italic_", setOf(MarkdownFeature.ITALIC)))
        assertEquals("<strong>bold</strong> _italic_", html("**bold** _italic_", setOf(MarkdownFeature.BOLD)))
        assertEquals("**bold** _italic_", html("**bold** _italic_", emptySet()))
    }

    @Test
    fun strikethrough() {
        assertEquals("a ~~~~ and ****", html("a ~~~~ and ****"))
        assertEquals("~~a ~~~~", html("~~a ~~~~"))
        assertEquals("~~gone~~", html("~~gone~~", emptySet()))
    }

    @Test
    fun singleTildesAreNotStrikethrough() {
        assertEquals("~~typo, sorry~", html("~~typo, sorry~"))
        assertEquals("costs ~5€ and ~~10€ no~", html("costs ~5€ and ~~10€ no~"))
        assertEquals("_~hello there :)~", html("_~hello there :)~"))
        assertEquals("~one two~", html("~one two~"))
        assertEquals("a ~~~one two~~~", html("a ~~~one two~~~"))
    }

    @Test
    fun fencesCloseOnlyWithAtLeastTheirDelimiter() {
        assertEquals("<p>~~~a b</p><pre><code>code\n</code></pre>", html("~~~a b\n```\ncode\n```", closedCodeBlocksOnly))
        assertEquals("````<br>x<br>```", html("````\nx\n```", closedCodeBlocksOnly))
        assertEquals("<pre><code>x\n</code></pre>", html("```\nx\n````"))
        assertEquals(
            "<ul><li><pre><code>x\n</code></pre></li></ul><p>```<br>y</p>",
            html("- ```\n  x\n  ```\n```\ny", closedCodeBlocksOnly),
        )
    }

    @Test
    fun unclosedFencesParseInLinearTime() {
        listOf("```x y\n", "> ```x y\n", "```x y\n> ```x y\n").forEach { line ->
            val markdown = line.repeat(20_000)
            listOf(MarkdownFeature.ALL, closedCodeBlocksOnly).forEach { features ->
                val duration = measureTime { MatrixMarkdownParser(features).annotateSource(markdown) }
                assertTrue(duration < 2.seconds, "took $duration")
            }
        }
    }

    @Test
    fun unclosedFencesRunToTheEndOfTheirContainer() {
        assertEquals("<p>a</p><pre><code>x\n\ny\n</code></pre>", html("a\n```\nx\n\ny"))
        assertEquals("<pre><code class=\"language-kotlin\">x\n</code></pre>", html("```kotlin\nx"))
        assertEquals("<pre><code>one two\nx\n</code></pre>", html("```one two\nx"))
        assertEquals("<pre><code>\nx\n</code></pre>", html("```\n\nx"))
        assertEquals("<pre><code>x\n```\n</code></pre>", html("````\nx\n```"))
        assertEquals("<blockquote><pre><code>x\n</code></pre></blockquote><p>y</p>", html("> ```\n> x\n\ny"))
        assertEquals("<ul><li><pre><code>x\n</code></pre></li><li>y</li></ul>", html("- ```\n  x\n- y"))
    }

    @Test
    fun unclosedFencesWithoutTextAfterThemStayText() {
        assertEquals("```", html("```"))
        assertEquals("```hi", html("```hi"))
        assertEquals("~~~one two~~~", html("~~~one two~~~"))
        assertEquals("a<br>~~~~~~~~", html("a\n~~~~~~~~\n\n"))
        assertEquals("<blockquote><p>```</p></blockquote><p>x</p>", html("> ```\n\nx"))
        assertEquals("<ul><li>```</li><li>x</li></ul>", html("- ```\n- x"))
    }

    @Test
    fun unclosedFencesStayTextWithoutTheirFeature() {
        assertEquals("```<br>x", html("```\nx", closedCodeBlocksOnly))
        assertEquals("~~~<br>x", html("~~~\nx", closedCodeBlocksOnly))
        assertEquals("```<br>x", html("```\nx", setOf(MarkdownFeature.UNCLOSED_CODE_BLOCK)))
    }

    @Test
    fun spoilers() {
        assertEquals("||secret||", html("||secret||", emptySet()))
    }

    @Test
    fun inlineCode() {
        assertEquals("`x`", html("`x`", emptySet()))
    }

    @Test
    fun codeBlocks() {
        assertEquals("```<br>x<br>```", html("```\nx\n```", emptySet()))
    }

    @Test
    fun tildeFencesFollowTheBacktickRules() {
        assertEquals("<pre><code>x\n</code></pre>", html("~~~\nx\n~~~"))
        assertEquals("<pre><code class=\"language-kotlin\">x\n</code></pre>", html("~~~kotlin\nx\n~~~"))
        assertEquals("<pre><code>one two\nx\n</code></pre>", html("~~~one two\nx\n~~~"))
        assertEquals("<pre><code>x\n</code></pre>", html("~~~\nx~~~"))
        assertEquals("~~~one two~~~", html("~~~one two~~~", closedCodeBlocksOnly))
        assertEquals("<pre><code>unclosed\n</code></pre>", html("~~~\nunclosed"))
    }

    @Test
    fun links() {
        assertEquals("[site](https://example.org/)", html("[site](https://example.org/)", emptySet()))
        assertEquals("&lt;https://example.org/&gt;", html("<https://example.org/>", emptySet()))
    }

    @Test
    fun imagesAndCustomEmotes() {
        assertEquals(
            "<img src=\"mxc://x.org/abc\" alt=\"a cat\" title=\"meow\" data-mx-emoticon height=\"32\">",
            html("![:meow:](mxc://x.org/abc \"Emoji: a cat\")"),
        )
        assertEquals("![alt](https://x.org/a.png)", html("![alt](https://x.org/a.png)", emptySet()))
    }

    @Test
    fun imageAttributesAreEscapedOnce() {
        assertEquals(
            "<img src=\"mxc://a/b\" alt=\"a &amp; b\" title=\"c &amp; d\">",
            html("![a & b](mxc://a/b \"c & d\")"),
        )
        assertEquals(
            "<img src=\"mxc://a/b?c&amp;d\" alt=\"a &amp; b\" title=\"x\" data-mx-emoticon height=\"32\">",
            html("![:x:](mxc://a/b?c&d \"Emoji: a & b\")"),
        )
    }

    @Test
    fun horizontalRules() {
        assertEquals("a<br>---", html("a\n---", emptySet()))
    }

    @Test
    fun escapedBackslashKeepsSpoiler() {
        assertEquals("a \\<span data-mx-spoiler>test</span>", html("a \\\\||test||"))
    }

    @Test
    fun escapeBackslashesAreKeptWithoutFormatting() {
        assertEquals("*x*", html("\\*x\\*"))
        assertEquals("¯_(ツ)_/¯", html("¯\\_(ツ)_/¯", setOf(MarkdownFeature.BOLD)))
        assertEquals("\\*x\\*", html("\\*x\\*", emptySet()))
        assertEquals("¯\\_(ツ)_/¯", html("¯\\_(ツ)_/¯", emptySet()))
        assertEquals("C:\\*.exe", html("C:\\*.exe", emptySet()))
        assertEquals("C:\\<br>b", html("C:\\\nb", emptySet()))
        assertEquals("*x*", MatrixMarkdownParser(emptySet(), stripEscapeBackslashes = true).toHtml("\\*x\\*"))
    }

    @Test
    fun htmlEntitiesStayAsTyped() {
        assertEquals("&amp;copy; &amp;#128512; &amp;lt;", html("&copy; &#128512; &lt;"))
        assertEquals("&amp;copy; &amp;#128512; &amp;lt;", html("&copy; &#128512; &lt;", emptySet()))
    }

    @Test
    fun blockquotes() {
        assertEquals("&gt; quoted", html("> quoted", emptySet()))
        assertEquals("a<br>&gt; b", html("a\n> b", emptySet()))
    }

    @Test
    fun headings() {
        assertEquals("## title", html("## title", emptySet()))
    }

    @Test
    fun listsFollowTheirOwnFeature() {
        assertEquals("- a<br>- b", html("- a\n- b", setOf(MarkdownFeature.ORDERED_LIST)))
        assertEquals("1. a<br>2. b", html("1. a\n2. b", setOf(MarkdownFeature.UNORDERED_LIST)))
    }

    @Test
    fun tableRowsArePaddedToTheHeader() {
        assertEquals(
            "<table><thead><tr><th>a</th><th>b</th></tr></thead><tbody><tr><td>1</td><td></td></tr></tbody></table>",
            html("| a | b |\n|:--|--:|\n| 1 |"),
        )
    }

    @Test
    fun tableRowPaddingIsBoundedByInputSize() {
        val columns = 3000
        val markdown = "|" + "a|".repeat(columns) + "\n|" + "-|".repeat(columns) + "\n" + "|1|\n".repeat(3000)
        val output = html(markdown)
        assertTrue(output.length < markdown.length * 20, "output length ${output.length}")
    }

    @Test
    fun characterReferencesBeyondUnicodeStayLiteralInLinks() {
        listOf("&#x80000000;", "&#xFFFFFFFF;", "&#99999999;").forEach { reference ->
            val escaped = "&amp;" + reference.substring(1)
            assertEquals("<a href=\"https://a.b/$escaped\" title=\"$escaped\">x</a>", html("[x](https://a.b/$reference \"$reference\")"))
            assertEquals("<a href=\"https://a.b/$escaped\">https://a.b/$escaped</a>", html("<https://a.b/$reference>"))
            assertTrue(html("![x](mxc://a.b/c \"$reference\")").contains("title=\"$escaped\""))
            assertTrue(html("[a]: https://a.b/$reference\n\n[a]").isNotEmpty())
            MatrixMarkdownParser(MarkdownFeature.ALL).annotateSource("[x](https://a.b/$reference) <https://a.b/$reference>")
        }
    }
}
