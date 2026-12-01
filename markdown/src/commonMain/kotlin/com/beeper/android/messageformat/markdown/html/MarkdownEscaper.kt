package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.markdown.MarkdownFeature

/** Plain text at `start until end` of markdown, which may be in a [linkLabel]. */
internal data class LiteralText(val start: Int, val end: Int, val linkLabel: Boolean)

/**
 * Finds the characters of plain text that would otherwise be read as markdown of [features]. Bare links are where
 * [bareLinkRanges] says the lexer reads them in a text. Nothing in them is read as markdown, so they stay as they are.
 */
internal class MarkdownEscaper(
    private val features: Set<MarkdownFeature>,
    private val tableCell: Boolean = false,
    private val bareLinkRanges: (text: String) -> List<IntRange>,
) {
    private fun has(feature: MarkdownFeature) = feature in features

    private val emphasis = has(MarkdownFeature.BOLD) || has(MarkdownFeature.ITALIC)
    private val lists = has(MarkdownFeature.UNORDERED_LIST) || has(MarkdownFeature.ORDERED_LIST)
    private val links = has(MarkdownFeature.INLINE_LINK) || has(MarkdownFeature.IMAGE)

    /**
     * The indices of [text] that need a backslash before them, in order, for its [literals] to stay plain text.
     * [text] is all of the lines it is on, and [literals] are in text order.
     */
    fun escapeIndices(text: String, literals: List<LiteralText>): List<Int> {
        if (features.isEmpty() || literals.isEmpty()) return emptyList()
        val blockEscapes = blockSyntaxEscapeIndices(text)
        val bareLinks = bareLinkRanges(text)
        val inBareLink = BooleanArray(text.length).also { bareLinks.forEach { link -> it.fill(true, link.first, link.last + 1) } }
        val escapes = literals.flatMap { literal ->
            (literal.start until literal.end).filter { index ->
                index in blockEscapes || splitsTableCell(text[index]) || (!inBareLink[index] && escapesInline(text, index, literal.linkLabel))
            }
        }
        return if (bareLinks.isEmpty()) escapes else withoutEscapesBareLinksEndWith(text, escapes)
    }

    // Table cells are split before bare links are read
    private fun splitsTableCell(char: Char) = tableCell && char == '|'

    /**
     * [escapes] of [text] without those whose backslash a bare link would end with. That backslash shows as it is,
     * and doesn't escape the punctuation after the link.
     */
    private fun withoutEscapesBareLinksEndWith(text: String, escapes: List<Int>): List<Int> {
        var kept = escapes
        while (true) {
            val escaped = StringBuilder(text)
            kept.asReversed().forEach { escaped.insert(it, '\\') }
            val linkEnds = bareLinkRanges(escaped.toString()).map { it.last }.toSet()
            val shown = kept.filterIndexed { count, index -> index + count in linkEnds && !splitsTableCell(text[index]) }
            if (shown.isEmpty()) return kept
            kept = kept - shown.toSet()
        }
    }

    /** Where to escape the lines of [text] that would otherwise start a block. */
    private fun blockSyntaxEscapeIndices(text: String): Set<Int> = buildSet {
        var lineStart = 0
        while (lineStart < text.length) {
            val lineEnd = text.indexOf('\n', lineStart).takeIf { it >= 0 } ?: text.length
            val contentStart = (lineStart until lineEnd).firstOrNull { text[it] != ' ' }
            if (contentStart != null) {
                blockSyntaxEscapeIndex(text.substring(contentStart, lineEnd))?.let { add(contentStart + it) }
            }
            lineStart = lineEnd + 1
        }
    }

    /** Where to escape [line] so it doesn't start a block, or null if it doesn't. */
    private fun blockSyntaxEscapeIndex(line: String): Int? {
        val char = line[0]
        val escapesFirst = when {
            has(MarkdownFeature.HEADING) && char == '#' -> HEADING_START.matchesAt(line, 0)
            has(MarkdownFeature.BLOCKQUOTE) && char == '>' -> true
            has(MarkdownFeature.HORIZONTAL_RULE) && THEMATIC_BREAK.matches(line) -> true
            lists && char in "-*+" -> line.length == 1 || line[1] == ' ' || line[1] == '\t'
            has(MarkdownFeature.CODE_BLOCK) && (line.startsWith("```") || line.startsWith("~~~")) -> true
            else -> false
        }
        if (escapesFirst) return 0
        // A backslash before the digits would stay literal, so the delimiter is escaped instead
        val orderedList = if (lists) ORDERED_LIST_START.matchAt(line, 0) else null
        return orderedList?.let { it.groups[1]!!.range.first }
    }

    private fun escapesInline(text: String, index: Int, linkLabel: Boolean): Boolean {
        val before = text.getOrNull(index - 1)
        val after = text.getOrNull(index + 1)
        return when (text[index]) {
            '\\' -> after == null || after == '\n' || after in ASCII_PUNCTUATION
            // Delimiter runs between whitespace can't open or close emphasis, nor can underscores within a word
            '*' -> emphasis && !(before.isBlank() && after.isBlank())
            '_' -> emphasis && !(before.isBlank() && after.isBlank()) &&
                !(before?.isLetterOrDigit() == true && after?.isLetterOrDigit() == true)
            '`' -> has(MarkdownFeature.INLINE_CODE) || has(MarkdownFeature.CODE_BLOCK)
            '~' -> has(MarkdownFeature.STRIKETHROUGH) && (before == '~' || after == '~')
            '|' -> has(MarkdownFeature.SPOILER) && (before == '|' || after == '|')
            // A bare link before the closing bracket would take in its backslash, so the opening one is escaped
            '[' -> linkLabel || (links && text.indexOf("](", index) >= 0)
            ']' -> linkLabel
            '!' -> has(MarkdownFeature.IMAGE) && after == '['
            '<' -> has(MarkdownFeature.AUTOLINK) && startsAutolink(text, index)
            else -> false
        }
    }

    private fun startsAutolink(text: String, index: Int): Boolean {
        val end = text.indexOf('>', index + 1)
        if (end <= index + 1) return false
        return text.substring(index + 1, end).none { it.isWhitespace() || it == '<' }
    }

    private fun Char?.isBlank() = this == null || isWhitespace()

    private companion object {
        val HEADING_START = Regex("""#{1,6}(?:[ \t]|$)""")
        val THEMATIC_BREAK = Regex("""([-*_])(?:[ \t]*\1){2,}[ \t]*""")
        val ORDERED_LIST_START = Regex("""\d{1,9}([.)])(?:[ \t]|$)""")
    }
}
