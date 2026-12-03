package com.beeper.android.messageformat.markdown

import com.beeper.android.messageformat.MatrixBodyAnnotations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NestingDepthTest {

    private val parser = MatrixMarkdownParser(MarkdownFeature.ALL)

    /** Runs [block] on a thread with about the default 1 MB stack of an app's main thread. */
    private fun onSmallStack(block: () -> Unit) {
        var error: Throwable? = null
        val thread = Thread(null, { runCatching(block).onFailure { error = it } }, "small-stack", 1L shl 20)
        thread.start()
        thread.join()
        assertNull(error, error?.stackTraceToString()?.take(2000))
    }

    @Test
    fun deepNestingDoesNotOverflowTheStack() {
        listOf(
            ">".repeat(50_000) + " x",
            "- ".repeat(50_000) + "x",
            "> - 1. ".repeat(10_000) + "x",
            "*a ".repeat(10_000) + "x" + " a*".repeat(10_000),
            "~~a ".repeat(10_000) + "x" + " a~~".repeat(10_000),
            "||a ".repeat(10_000) + "x" + " a||".repeat(10_000),
            "*a ~~b ||c ".repeat(4_000) + "x" + " c|| b~~ a*".repeat(4_000),
        ).forEach { markdown ->
            onSmallStack {
                parser.toDraft(markdown)
                parser.annotateSource(markdown)
            }
        }
    }

    @Test
    fun markersBeyondTheLimitStayText() {
        val depth = MAX_NESTING_DEPTH + 2
        val emphasisSource = "*a ".repeat(depth) + "x" + " a*".repeat(depth)
        val emphasis = parser.toHtml(emphasisSource)
        assertEquals(MAX_NESTING_DEPTH, emphasis.split("<em>").size - 1)
        assertTrue("*a *a x a* a*" in emphasis)
        val markers = parser.annotateSource(emphasisSource).text
            .getStringAnnotations(MatrixBodyAnnotations.SYNTAX_MARKER, 0, emphasisSource.length)
        assertEquals(2 * MAX_NESTING_DEPTH, markers.count { it.item == MarkdownFeature.ITALIC.name })
        val list = parser.toHtml("- ".repeat(depth) + "x")
        assertEquals(MAX_NESTING_DEPTH, list.split("<ul>").size - 1)
        assertTrue("- - x" in list)
    }

    @Test
    fun adjacentSpansAreNotNested() {
        val html = parser.toHtml("*a*_b_".repeat(MAX_NESTING_DEPTH))
        assertEquals(2 * MAX_NESTING_DEPTH, html.split("<em>").size - 1)
        val mixed = parser.toHtml("||a||~~b~~".repeat(MAX_NESTING_DEPTH))
        assertEquals(MAX_NESTING_DEPTH, mixed.split("<span data-mx-spoiler>").size - 1)
        assertEquals(MAX_NESTING_DEPTH, mixed.split("<del>").size - 1)
    }
}
