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
        fun shifted(offset: Int) = offset + escapes.count { it < offset }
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
        val lines = text.split('\n')
        var lineStart = 0
        lines.forEachIndexed { index, line ->
            if (index > 0) result.appendSyntax("\n")
            val prefix = when {
                index == 0 -> first
                line.isEmpty() -> emptyLinePrefix
                else -> rest
            }
            result.appendSyntax(prefix)
            result.append(slice(lineStart, lineStart + line.length))
            lineStart += line.length + 1
        }
        return result
    }
}
