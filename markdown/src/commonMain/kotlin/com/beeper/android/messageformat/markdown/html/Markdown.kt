package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.markdown.EntityMasking
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent

/** Markdown text with the entities in it, in text order. */
internal class Markdown {
    val text = StringBuilder()
    val entities = mutableListOf<MatrixInlineEntity>()
    private val literals = mutableListOf<LiteralText>()

    fun toContent() = MatrixMarkdownContent(text.toString(), entities)

    fun appendSyntax(syntax: String) {
        text.append(syntax)
    }

    /** Appends [raw] plain text, which stays unescaped until this markdown is [escaped]. */
    fun appendText(raw: String, linkLabel: Boolean = false) {
        if (raw.isEmpty()) return
        literals += LiteralText(text.length, text.length + raw.length, linkLabel)
        text.append(raw)
    }

    fun appendEntity(visibleText: String, create: (start: Int, end: Int) -> MatrixInlineEntity) {
        if (visibleText.isEmpty()) return
        val start = text.length
        text.append(visibleText)
        entities += create(start, text.length)
    }

    fun append(other: Markdown) {
        val offset = text.length
        text.append(other.text)
        other.entities.mapTo(entities) { it.moved(it.start + offset, it.end + offset) }
        other.literals.mapTo(literals) { it.copy(start = it.start + offset, end = it.end + offset) }
    }

    /** This markdown, which is all of the lines it is on, with its plain text escaped where it would read as markdown. */
    fun escaped(escaper: MarkdownEscaper): Markdown {
        // Entities are placeholders when markdown is parsed, whatever their text
        val parsedText = StringBuilder(text)
        for (entity in entities) for (index in entity.start until entity.end) parsedText[index] = EntityMasking.PLACEHOLDER
        val escapes = escaper.escapeIndices(parsedText.toString(), literals)
        val result = Markdown()
        var from = 0
        for (index in escapes) {
            result.text.append(text, from, index).append('\\')
            from = index
        }
        result.text.append(text, from, text.length)
        fun shifted(offset: Int) = offset + escapes.countLessThan(offset)
        entities.mapTo(result.entities) { it.moved(shifted(it.start), shifted(it.end)) }
        return result
    }

    fun slice(start: Int, end: Int) = Markdown().also { slice ->
        slice.text.append(text, start, end)
        entities.filter { it.start >= start && it.end <= end }.mapTo(slice.entities) { it.moved(it.start - start, it.end - start) }
        literals.filter { it.start < end && it.end > start }
            .mapTo(slice.literals) { it.copy(start = maxOf(it.start, start) - start, end = minOf(it.end, end) - start) }
    }

    /** Without leading and trailing whitespace. */
    fun trimmed(): Markdown {
        val start = text.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: return Markdown()
        val end = text.indexOfLast { !it.isWhitespace() } + 1
        return slice(start, end)
    }

    /** Puts [first] before the first line, and [rest] before every later one that isn't empty. */
    fun prefixLines(first: String, rest: String, emptyLinePrefix: String = ""): Markdown {
        val result = Markdown()
        // Where each line starts in this markdown, and how far it moves in the result
        val lineStarts = mutableListOf<Int>()
        val shifts = mutableListOf<Int>()
        var lineStart = 0
        while (true) {
            val lineEnd = text.indexOf('\n', lineStart).takeIf { it >= 0 } ?: text.length
            val prefix = when {
                lineStart == 0 -> first
                lineEnd == lineStart -> emptyLinePrefix
                else -> rest
            }
            lineStarts += lineStart
            shifts += result.text.length + prefix.length - lineStart
            result.text.append(prefix).append(text, lineStart, lineEnd)
            if (lineEnd == text.length) break
            result.text.append('\n')
            lineStart = lineEnd + 1
        }
        // A line's end moves with the line, not with the next one
        fun shiftedStart(offset: Int) = offset + shifts[lineStarts.countLessThan(offset + 1) - 1]
        fun shiftedEnd(offset: Int) = offset + shifts[maxOf(lineStarts.countLessThan(offset), 1) - 1]
        entities.mapTo(result.entities) { it.moved(shiftedStart(it.start), shiftedEnd(it.end)) }
        // Plain text that spans lines doesn't take in the prefixes between them
        for (literal in literals) {
            var start = literal.start
            while (start < literal.end) {
                val lineBreak = lineStarts.getOrNull(lineStarts.countLessThan(start + 1))?.minus(1)
                val end = lineBreak?.takeIf { it < literal.end } ?: literal.end
                if (end > start) result.literals += literal.copy(start = shiftedStart(start), end = shiftedEnd(end))
                start = end + 1
            }
        }
        return result
    }
}

/** How many of these sorted values are less than [value]. */
internal fun List<Int>.countLessThan(value: Int): Int {
    val index = binarySearch(value)
    if (index < 0) return -(index + 1)
    var first = index
    while (first > 0 && this[first - 1] == value) first--
    return first
}
