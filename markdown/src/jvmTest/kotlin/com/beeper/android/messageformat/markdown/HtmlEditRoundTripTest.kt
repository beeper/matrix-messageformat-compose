package com.beeper.android.messageformat.markdown

import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.fail

/**
 * Editing foreign HTML without changes must keep its text, links and code, whatever formatting it nests.
 * Formatting that markdown can't express may be dropped, but never turn into literal syntax.
 */
class HtmlEditRoundTripTest {

    private val parser = MatrixMarkdownParser(MarkdownFeature.ALL)

    private val wrappers = listOf<(String) -> String>(
        { "<strong>$it</strong>" },
        { "<em>$it</em>" },
        { "<del>$it</del>" },
        { "<code>$it</code>" },
        { "<a href=\"https://e.org/x\">$it</a>" },
        { "<span data-mx-spoiler>$it</span>" },
    )
    private val texts = listOf("a", "(a)", "a:", ":", "a b", "*a*", "_", "\uD83D\uDE00", "")
    private val contexts = listOf("", "x", " ", "(", ".", "!")

    private fun inputs(): List<String> = buildList {
        for (before in contexts) for (after in contexts) for (text in texts) {
            for (outer in wrappers) {
                add(before + outer(text) + after)
                for (inner in wrappers) {
                    add(before + outer(inner(text)) + after)
                    add(before + outer("x" + inner(text)) + after)
                    add(before + outer(inner(text) + "x") + after)
                    add(before + outer(text) + inner(text) + after)
                    add(before + outer("x" + inner(text)) + inner(text) + after)
                }
            }
        }
    }

    private data class Facts(val text: String, val links: List<String>, val code: List<String>)

    private fun facts(html: String): Facts {
        val body = Jsoup.parseBodyFragment(html).body()
        return Facts(body.text(), body.select("a").map { it.attr("href") }, body.select("code").map { it.wholeText() })
    }

    @Test
    fun textLinksAndCodeSurvive() {
        // Code can't hold other formatting, so that formatting is lost as intended
        val representable = inputs().distinct().filter { html -> Jsoup.parseBodyFragment(html).select("code *").isEmpty() }
        val failures = representable.mapNotNull { html ->
            val content = parser.fromHtml(html)
            val after = parser.toHtml(content)
            val expected = facts(html)
            val actual = facts(after)
            // Adjacent code merges into one span
            val sameCode = actual.code.joinToString("") == expected.code.joinToString("")
            if (expected.text == actual.text && expected.links == actual.links && sameCode) return@mapNotNull null
            "$html\n  markdown: ${content.text}\n  html after: $after"
        }
        if (failures.isNotEmpty()) fail("${failures.size} inputs changed:\n${failures.take(40).joinToString("\n")}")
    }
}
