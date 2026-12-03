package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.InlineImageInfo
import com.beeper.android.messageformat.MENTION_ROOM
import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import com.beeper.android.messageformat.MatrixPatterns
import com.beeper.android.messageformat.MatrixToLink
import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Reads inline HTML as what markdown of [features] writes it as. Formatting that [features] can't express becomes
 * its content. Each `@room` outside of code is a room mention if [allowRoomMention], like when rendering.
 */
internal class InlineReader(
    private val features: Set<MarkdownFeature>,
    private val style: MatrixBodyPreFormatStyle,
    private val allowRoomMention: Boolean,
) {

    /**
     * [nodes] as inline content with adjacent text, code and formatting of the same kind merged, and no whitespace
     * at the edges of formatting. A [singleLine] has spaces in place of line breaks.
     */
    fun read(nodes: List<Node>, singleLine: Boolean, tableCell: Boolean, elementDepth: Int = 0): List<Inline> =
        inlines(nodes, Scope(singleLine, tableCell, elementDepth = elementDepth)).withBlankEdgesOutside()

    private fun has(feature: MarkdownFeature) = feature in features

    /** Where nodes are read. Formatting inside [formatting] of the same kind changes nothing. */
    private data class Scope(
        val singleLine: Boolean,
        val tableCell: Boolean,
        val linkLabel: Boolean = false,
        val formatting: Set<Formatting> = emptySet(),
        val roomMentions: Boolean = true,
        val elementDepth: Int = 0,
    )

    private fun inlines(nodes: List<Node>, scope: Scope): List<Inline> = nodes.flatMap { node ->
        when (node) {
            is TextNode -> text(node.wholeText.collapseLineBreaks(), scope)
            is Element -> if (scope.elementDepth >= MAX_ELEMENT_DEPTH) {
                text(node.text(), scope)
            } else {
                element(node, scope.copy(elementDepth = scope.elementDepth + 1))
            }
            else -> emptyList()
        }
    }.mergedAdjacent()

    private fun children(element: Element, scope: Scope) = inlines(element.childNodes(), scope)

    private fun text(text: String, scope: Scope): List<Inline> {
        if (!allowRoomMention || !scope.roomMentions) return plainText(text)
        return text.split(MENTION_ROOM).flatMapIndexed { index, part ->
            val mention = if (index > 0) entity(style.formatRoomMention()) { start, end -> MatrixInlineEntity.RoomMention(start, end) } else emptyList()
            mention + plainText(part)
        }
    }

    private fun plainText(text: String): List<Inline> = if (text.isEmpty()) emptyList() else listOf(Inline.Text(text))

    private fun entity(visibleText: String, create: (start: Int, end: Int) -> MatrixInlineEntity): List<Inline> =
        if (visibleText.isEmpty()) emptyList() else listOf(Inline.Entity(visibleText, create))

    private fun element(element: Element, scope: Scope): List<Inline> = when (element.normalName()) {
        "b", "strong" -> formatted(Formatting.STRONG, element, scope)
        "i", "em" -> formatted(Formatting.EMPHASIS, element, scope)
        "s", "del" -> formatted(Formatting.STRIKETHROUGH, element, scope)
        "span" -> if (element.hasAttr(SPOILER_ATTRIBUTE)) formatted(Formatting.SPOILER, element, scope) else children(element, scope)
        "code" -> code(element, scope)
        "a" -> link(element, scope)
        "img" -> image(element, scope)
        "br" -> listOf(Inline.Syntax(if (scope.singleLine) " " else "\n", outline = " "))
        // Blocks nested in inline content, which only foreign HTML has
        in BLOCK_TAGS -> {
            val content = children(element, scope.copy(roomMentions = scope.roomMentions && element.normalName() != "pre"))
            if (scope.singleLine) content else listOf(Inline.LineStart) + content
        }
        else -> children(element, scope)
    }

    private fun formatted(kind: Formatting, element: Element, scope: Scope): List<Inline> {
        val content = children(element, scope.copy(formatting = scope.formatting + kind))
        if (kind in scope.formatting || !has(kind.feature) || content.isEmpty()) return content
        val reason = element.attr(SPOILER_ATTRIBUTE).replace("|", "").collapseLineBreaks().trim()
        return listOf(Inline.Formatted(kind, reason, content))
    }

    private fun code(element: Element, scope: Scope): List<Inline> {
        val code = element.wholeText().let { if (scope.singleLine) it.replace('\n', ' ') else it }
        // GFM splits table cells at pipes even inside code spans
        val asCodeSpan = has(MarkdownFeature.INLINE_CODE) && code.isNotBlank() && !(scope.tableCell && '|' in code)
        return if (asCodeSpan) listOf(Inline.Code(code)) else plainText(code)
    }

    private fun link(element: Element, scope: Scope): List<Inline> {
        val href = element.attr("href")
        val linkText = element.text()
        val mention = MatrixPatterns.parseMatrixLink(href, isAutoLink = false) as? MatrixToLink.UserMention
        if (mention != null && linkText.isNotBlank()) {
            return entity(linkText) { start, end -> MatrixInlineEntity.UserMention(start, end, mention.userId) }
        }
        val isBareUrl = href == linkText || href == "https://$linkText" || href == "http://$linkText"
        val asMarkdown = !scope.linkLabel && has(MarkdownFeature.INLINE_LINK) && href.isNotBlank() && !isBareUrl
        if (!asMarkdown) return children(element, scope)
        val title = element.attr("title").takeIf(String::isNotEmpty)?.let(::linkTitle).orEmpty()
        return listOf(Inline.Link(children(element, scope.copy(linkLabel = true)), "](${linkDestination(href)}$title)"))
    }

    private fun image(element: Element, scope: Scope): List<Inline> {
        val src = element.attr("src")
        val alt = element.attr("alt").takeIf(String::isNotBlank)?.collapseLineBreaks()
        val title = element.attr("title").takeIf(String::isNotBlank)?.collapseLineBreaks()
        if (style.isValidInlineImageUri(src)) {
            val image = InlineImageInfo.fromElement(element)
            val visibleText = image.emoteFallbackText?.collapseLineBreaks() ?: alt ?: title ?: src
            return entity(visibleText) { start, end -> MatrixInlineEntity.InlineImage(start, end, image) }
        }
        // Image alt texts are sent as typed, so brackets in them can't be escaped
        val asMarkdown = has(MarkdownFeature.IMAGE) && !scope.linkLabel && src.isNotBlank() && alt?.none { it == '[' || it == ']' } != false
        if (!asMarkdown) return plainText(alt.orEmpty())
        val markdown = "![${alt.orEmpty()}](${linkDestination(src)}${title?.let(::linkTitle).orEmpty()})"
        return listOf(Inline.Syntax(markdown, outline = "!)"))
    }

    private fun linkDestination(href: String): String = buildString {
        for (char in href) {
            when {
                char == '\\' || char == '(' || char == ')' -> append('\\').append(char)
                char == '<' || char == '>' || char.isWhitespace() -> append("%" + char.code.toString(16).uppercase().padStart(2, '0'))
                else -> append(char)
            }
        }
    }

    private fun linkTitle(title: String) = " \"" + title.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private companion object {
        const val SPOILER_ATTRIBUTE = "data-mx-spoiler"
    }
}

/** Replaces each run of whitespace that has a line break with one space. A regex would backtrack quadratically on long runs. */
private fun String.collapseLineBreaks(): String {
    if (none { it == '\n' || it == '\r' }) return this
    val result = StringBuilder(length)
    var index = 0
    while (index < length) {
        if (!this[index].isLineWhitespace()) {
            result.append(this[index++])
            continue
        }
        val start = index
        var hasLineBreak = false
        while (index < length && this[index].isLineWhitespace()) {
            if (this[index] == '\n' || this[index] == '\r') hasLineBreak = true
            index++
        }
        if (hasLineBreak) result.append(' ') else result.append(this, start, index)
    }
    return result.toString()
}

private fun Char.isLineWhitespace() = this == ' ' || this == '\t' || this == '\n' || this == '\r'
