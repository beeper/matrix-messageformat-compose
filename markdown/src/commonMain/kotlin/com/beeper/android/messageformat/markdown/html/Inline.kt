package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.markdown.EntityMasking
import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixInlineEntity

/** Formatting that markdown writes between [delimiters], which are in order of preference, if it has [feature]. */
internal enum class Formatting(val delimiters: List<String>, val feature: MarkdownFeature) {
    STRONG(listOf("**", "__"), MarkdownFeature.BOLD),
    EMPHASIS(listOf("*", "_"), MarkdownFeature.ITALIC),
    STRIKETHROUGH(listOf("~~"), MarkdownFeature.STRIKETHROUGH),
    SPOILER(listOf("||"), MarkdownFeature.SPOILER),
}

/** A piece of inline content as it is written. Delimiters next to it see its [outline], which is never empty. */
internal sealed interface Inline {
    val outline: String

    data class Text(val text: String) : Inline {
        override val outline get() = text
    }

    /** Markdown [syntax] that is written as it is. */
    data class Syntax(val syntax: String, override val outline: String) : Inline

    data class Code(val code: String) : Inline {
        override val outline get() = "`"

        val syntax: String
            get() {
                val fence = "`".repeat(code.longestRunOf('`') + 1)
                val padding = if (code.startsWith('`') || code.endsWith('`')) " " else ""
                return "$fence$padding$code$padding$fence"
            }
    }

    /** Starts a line, unless it is at the start of one. */
    data object LineStart : Inline {
        override val outline get() = " "
    }

    /** An entity, which is the placeholder that stands for it while markdown is parsed. */
    class Entity(val visibleText: String, val create: (start: Int, end: Int) -> MatrixInlineEntity) : Inline {
        override val outline get() = EntityMasking.PLACEHOLDER.toString()
    }

    /** A markdown link with [label], which [target] follows. */
    data class Link(val label: List<Inline>, val target: String) : Inline {
        override val outline get() = "[)"
    }

    /**
     * [children] in formatting of [kind], which is written with the first of its delimiters that fits. A spoiler
     * may have a [reason]. Its outline has punctuation in place of the delimiters, which differs from enclosing ones.
     */
    data class Formatted(val kind: Formatting, val reason: String, val children: List<Inline>) : Inline {
        override val outline: String by lazy {
            val inner = children.outline()
            // Punctuation at the edges of nested formatting may go outside of its delimiters
            val leading = inner.takeWhile { it.isMarkdownPunctuation() }
            val trailing = inner.takeLastWhile { it.isMarkdownPunctuation() }
            "$leading$NESTED_DELIMITER$inner$NESTED_DELIMITER$trailing"
        }
    }
}

/** Stands for the delimiters of nested formatting that doesn't share a run with the enclosing ones. */
private const val NESTED_DELIMITER = '.'

internal fun List<Inline>.outline(): String = joinToString("") { it.outline }

/** Merges adjacent text and code, and adjacent formatting of the same kind into the first of it. */
internal fun List<Inline>.mergedAdjacent(): List<Inline> {
    val result = mutableListOf<Inline>()
    // Each run of nodes that merge is joined once, which keeps long runs linear
    var start = 0
    while (start < size) {
        val first = this[start]
        var end = start + 1
        while (end < size && mergesWith(first, this[end])) end++
        val run = subList(start, end)
        result += when {
            run.size == 1 -> first
            first is Inline.Text -> Inline.Text(run.joinToString("") { (it as Inline.Text).text })
            first is Inline.Code -> Inline.Code(run.joinToString("") { (it as Inline.Code).code })
            // Adjacent spoilers merge even with different reasons, keeping the first, so that none is lost
            first is Inline.Formatted -> first.copy(children = run.flatMap { (it as Inline.Formatted).children }.mergedAdjacent())
            else -> first
        }
        start = end
    }
    return result
}

private fun mergesWith(first: Inline, node: Inline) = when (first) {
    is Inline.Text -> node is Inline.Text
    is Inline.Code -> node is Inline.Code
    is Inline.Formatted -> node is Inline.Formatted && node.kind == first.kind
    else -> false
}

/**
 * Puts whitespace at the edges of formatting and of link labels outside of them, and leaves out formatting that has
 * nothing else.
 */
internal fun List<Inline>.withBlankEdgesOutside(): List<Inline> = flatMap { node ->
    when (node) {
        is Inline.Formatted -> {
            val (leading, content, trailing) = node.children.withBlankEdgesOutside().splitBlankEdges()
            leading + listOfNotNull(node.copy(children = content).takeIf { content.isNotEmpty() }) + trailing
        }
        is Inline.Link -> {
            val (leading, label, trailing) = node.label.withBlankEdgesOutside().splitBlankEdges()
            leading + node.copy(label = label) + trailing
        }
        else -> listOf(node)
    }
}

/** The whitespace at the start of this content, the content without whitespace at its edges, and that at its end. */
internal fun List<Inline>.splitBlankEdges(): Triple<List<Inline>, List<Inline>, List<Inline>> {
    val start = indexOfFirst { it.outline.isNotBlank() }.takeIf { it >= 0 } ?: return Triple(this, emptyList(), emptyList())
    val end = indexOfLast { it.outline.isNotBlank() } + 1
    val (leadingSpace, withoutLeading) = subList(start, end).splitEdgeText(fromStart = true) { it.isWhitespace() }
    val (trailingSpace, content) = withoutLeading.splitEdgeText(fromStart = false) { it.isWhitespace() }
    return Triple(
        subList(0, start) + listOfNotNull(leadingSpace.takeIf(String::isNotEmpty)?.let(Inline::Text)),
        content,
        listOfNotNull(trailingSpace.takeIf(String::isNotEmpty)?.let(Inline::Text)) + subList(end, size),
    )
}

/** The punctuation at the start of this content's text, the content without it, and that at the end of its text. */
internal fun List<Inline>.splitEdgePunctuation(): Triple<String, List<Inline>, String> {
    // A text that is all punctuation is all leading
    val (leading, withoutLeading) = splitEdgeText(fromStart = true) { it.isMarkdownPunctuation() }
    val (trailing, content) = withoutLeading.splitEdgeText(fromStart = false) { it.isMarkdownPunctuation() }
    return Triple(leading, content, trailing)
}

/** The characters that [matches] at the start or end of this content, if it has text there, and the content without them. */
private fun List<Inline>.splitEdgeText(fromStart: Boolean, matches: (Char) -> Boolean): Pair<String, List<Inline>> {
    val text = ((if (fromStart) firstOrNull() else lastOrNull()) as? Inline.Text)?.text ?: return "" to this
    val edge = if (fromStart) text.takeWhile(matches) else text.takeLastWhile(matches)
    val rest = listOfNotNull((if (fromStart) text.removePrefix(edge) else text.removeSuffix(edge)).takeIf(String::isNotEmpty)?.let(Inline::Text))
    return edge to if (fromStart) rest + drop(1) else dropLast(1) + rest
}

internal fun String.longestRunOf(char: Char): Int {
    var longest = 0
    var current = 0
    for (c in this) {
        current = if (c == char) current + 1 else 0
        longest = maxOf(longest, current)
    }
    return longest
}
