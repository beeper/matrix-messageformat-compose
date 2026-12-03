package com.beeper.android.messageformat.markdown.html

/** Writes inline content to [markdown], with each formatting in delimiters that open and close where it is. */
internal class InlineWriter(private val markdown: Markdown) {

    private val text get() = markdown.text

    /** The delimiter that opened formatting where the markdown ends, until something follows it. */
    private var opened: Run? = null

    /** The closing delimiters where the markdown ends, until something follows them. */
    private var closed: ClosedRun? = null

    private data class Run(val end: Int, val delimiter: Char)

    /** A closing run, and the character [precededBy] as markdown reads it, or null if it also closes nested formatting. */
    private data class ClosedRun(val end: Int, val delimiter: Char, val precededBy: Char?)

    /**
     * Where content is written. [after] is the character that follows it, null where a line ends, and
     * [afterIsDelimiter] whether it is the closing delimiter of the formatting it is in. Strong or emphasis at one
     * edge of the other [mustShareRun] there if the enclosing delimiters expect it.
     */
    private data class Context(
        val linkLabel: Boolean = false,
        val after: Char? = null,
        val afterIsDelimiter: Boolean = false,
        val mustShareRun: Boolean = false,
    )

    /** Writes [nodes] as the content of whole lines. */
    fun write(nodes: List<Inline>) = write(nodes, Context())

    private fun write(nodes: List<Inline>, context: Context) {
        nodes.forEachIndexed { index, node ->
            val next = nodes.getOrNull(index + 1)?.outline?.first()
            val nodeContext = if (next == null) context else context.copy(after = if (next.isWhitespace()) ' ' else next, afterIsDelimiter = false)
            write(node, nodeContext)
        }
    }

    private fun write(node: Inline, context: Context) {
        when (node) {
            is Inline.Text -> markdown.appendText(node.text, context.linkLabel)
            is Inline.Syntax -> markdown.appendSyntax(node.syntax)
            is Inline.Code -> markdown.appendSyntax(node.syntax)
            is Inline.Entity -> markdown.appendEntity(node.visibleText, node.create)
            is Inline.LineStart -> if (text.isNotEmpty() && !text.endsWith('\n')) markdown.appendSyntax("\n")
            is Inline.Link -> {
                markdown.appendSyntax("[")
                write(node.label, context.copy(linkLabel = true, after = ']', afterIsDelimiter = false))
                markdown.appendSyntax(node.target)
            }
            is Inline.Formatted -> writeFormatted(node, context)
        }
    }

    /**
     * Wraps the content of [node] in the first of its delimiters that opens and closes where it is. If none does,
     * punctuation at the edges of its text goes outside of the delimiters, and if none does even then, the content
     * stays unformatted.
     */
    private fun writeFormatted(node: Inline.Formatted, context: Context) {
        val delimiters = node.kind.delimiters
        for (punctuationOutside in listOf(false, true)) {
            val (leadingPunctuation, inner, trailingPunctuation) =
                if (punctuationOutside) node.children.splitEdgePunctuation() else Triple("", node.children, "")
            // Removing punctuation may leave whitespace at the edges
            val (leadingBlank, content, trailingBlank) = inner.splitBlankEdges()
            if (content.isEmpty()) continue
            val before = if (leadingBlank.isNotEmpty()) ' ' else leadingPunctuation.lastOrNull() ?: text.lastOrNull()
            val after = if (trailingBlank.isNotEmpty()) ' ' else trailingPunctuation.firstOrNull() ?: context.after
            val enclosing = listOfNotNull(
                opened?.takeIf { it.end == text.length && leadingPunctuation.isEmpty() }?.delimiter,
                context.after.takeIf { trailingPunctuation.isEmpty() && context.afterIsDelimiter },
            )
            val candidates = if (context.mustShareRun && delimiters.any { it[0] in enclosing }) {
                delimiters.filter { it[0] in enclosing }
            } else {
                // A shared run is harder to read
                delimiters.sortedBy { it[0] in enclosing }
            }
            val closedBefore = closed?.takeIf { it.end == text.length && leadingPunctuation.isEmpty() }
            val (delimiter, shareRuns, outline) = listOf(false, true).firstNotNullOfOrNull { shareRuns ->
                val outline = contentOutline(node.kind, content, shareRuns)
                candidates.firstOrNull {
                    // A delimiter right after closing ones of the same character shares their run
                    val closedRun = closedBefore?.takeIf { run -> run.delimiter == it[0] }
                    val runPrecededBy = if (closedRun == null) before else closedRun.precededBy ?: return@firstOrNull false
                    // A spoiler's opening delimiters are followed by its reason
                    fits(it[0], runPrecededBy, node.reason + outline, after, beforeRunCloses = closedRun != null)
                }?.let { Triple(it, shareRuns, outline) }
            } ?: continue
            markdown.appendText(leadingPunctuation, context.linkLabel)
            write(leadingBlank, context)
            markdown.appendSyntax(if (node.reason.isEmpty()) delimiter else "$delimiter${node.reason}|")
            opened = Run(text.length, delimiter[0])
            write(content, context.copy(after = delimiter[0], afterIsDelimiter = true, mustShareRun = shareRuns))
            // A run that already closes nested formatting too can't also open more
            val precededBy = outline.last().takeIf { text.last() != delimiter[0] }
            markdown.appendSyntax(delimiter)
            closed = ClosedRun(text.length, delimiter[0], precededBy)
            write(trailingBlank, context)
            markdown.appendText(trailingPunctuation, context.linkLabel)
            return
        }
        write(node.children, context)
    }

    /**
     * The outline of [content] in formatting of [kind]. If it [shareRuns], strong or emphasis at an edge of the other
     * shares the delimiter run there, so that its own delimiters aren't seen there. Otherwise, sharing a run only
     * ever makes the delimiters open and close more readily than the outline tells.
     */
    private fun contentOutline(kind: Formatting, content: List<Inline>, shareRuns: Boolean): String =
        content.withIndex().joinToString("") { (index, node) ->
            val atEdge = index == 0 || index == content.lastIndex
            if (shareRuns && atEdge && node is Inline.Formatted && setOf(kind, node.kind) == STRONG_AND_EMPHASIS) {
                node.children.outline()
            } else {
                node.outline
            }
        }

    private companion object {
        val STRONG_AND_EMPHASIS = setOf(Formatting.STRONG, Formatting.EMPHASIS)
    }
}

/**
 * Whether [delimiter] runs open and close around content with [outline] between [before] and [after], where null is
 * the start or end of a line. If [beforeRunCloses], the opening run also closes formatting before it.
 */
internal fun fits(delimiter: Char, before: Char?, outline: String, after: Char?, beforeRunCloses: Boolean): Boolean {
    val first = outline.first()
    val last = outline.last()
    // jetbrains-markdown doesn't close a run right after an escaped character of the same kind
    if (last == delimiter) return false
    return canOpen(delimiter, before, first) && (!beforeRunCloses || canClose(delimiter, before, first)) &&
        canClose(delimiter, last, after)
}
