package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.InlineImageInfo
import com.beeper.android.messageformat.MENTION_ROOM
import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import com.beeper.android.messageformat.MatrixPatterns
import com.beeper.android.messageformat.MatrixToLink
import com.beeper.android.messageformat.markdown.EntityMasking
import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import com.beeper.android.messageformat.markdown.MatrixMarkdownFlavour
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Converts Matrix HTML into the markdown of [features], with mentions and inline images as entities.
 * Formatting that [features] can't express becomes its plain text. Plain text is escaped where it would read as
 * markdown, unless [escapeText] is off because backslashes stay as typed.
 */
internal class HtmlToMarkdown(
    private val flavour: MatrixMarkdownFlavour,
    private val style: MatrixBodyPreFormatStyle,
    private val allowRoomMention: Boolean,
) {

    private val features = flavour.features

    fun convert(html: String): MatrixMarkdownContent {
        val body = Jsoup.parseBodyFragment(html).body()
        body.select("mx-reply").remove()
        val markdown = blocks(body.childNodes(), BLOCK_SEPARATOR)
        return markdown.toContent()
    }

    private fun has(feature: MarkdownFeature) = feature in features

    /** [nodes] as markdown blocks, joined by [separator]. Runs of inline nodes form one paragraph. */
    private fun blocks(nodes: List<Node>, separator: String): Markdown {
        val result = Markdown()
        val paragraph = mutableListOf<Node>()
        fun addBlock(block: Markdown) {
            if (block.text.isBlank()) return
            if (result.text.isNotEmpty()) result.appendSyntax(separator)
            result.append(block)
        }
        fun flushParagraph() {
            if (paragraph.isEmpty()) return
            addBlock(inline(paragraph))
            paragraph.clear()
        }
        for (node in nodes) {
            if (node is Element && node.normalName() in BLOCK_TAGS) {
                flushParagraph()
                addBlock(block(node))
            } else {
                paragraph += node
            }
        }
        flushParagraph()
        return result
    }

    private fun block(element: Element): Markdown = when (element.normalName()) {
        "p", "div", "details", "summary" -> blocks(element.childNodes(), BLOCK_SEPARATOR)
        "h1", "h2", "h3", "h4", "h5", "h6" -> heading(element)
        "blockquote" -> {
            val content = blocks(element.childNodes(), BLOCK_SEPARATOR)
            if (has(MarkdownFeature.BLOCKQUOTE)) content.prefixLines("> ", "> ", emptyLinePrefix = ">") else content
        }
        "pre" -> codeBlock(element)
        "ul" -> list(element, ordered = false)
        "ol" -> list(element, ordered = true)
        "li" -> blocks(element.childNodes(), LINE_SEPARATOR)
        "table" -> table(element)
        "hr" -> Markdown().apply { if (has(MarkdownFeature.HORIZONTAL_RULE)) appendSyntax("---") }
        else -> Markdown()
    }

    private fun heading(element: Element): Markdown {
        val content = inline(element.childNodes(), singleLine = true)
        if (!has(MarkdownFeature.HEADING) || content.text.isBlank()) return content
        val level = element.normalName().removePrefix("h").toInt()
        return Markdown().apply {
            appendSyntax("#".repeat(level) + " ")
            append(content)
        }
    }

    private fun codeBlock(element: Element): Markdown {
        val code = element.children().singleOrNull()?.takeIf { it.normalName() == "code" && element.textNodes().all(TextNode::isBlank) }
        val content = (code ?: element).wholeText().removeSuffix("\n")
        if (!has(MarkdownFeature.CODE_BLOCK)) {
            return Markdown().apply { appendText(content) }.escaped(escaper())
        }
        val language = code?.classNames()?.firstOrNull { it.startsWith(LANGUAGE_CLASS_PREFIX) }?.removePrefix(LANGUAGE_CLASS_PREFIX)
        val fence = "`".repeat(maxOf(3, content.longestRunOf('`') + 1))
        return Markdown().apply { appendSyntax("$fence${language.orEmpty()}\n$content\n$fence") }
    }

    private fun list(element: Element, ordered: Boolean): Markdown {
        val items = element.children().filter { it.normalName() == "li" }
        val loose = items.any { item -> item.children().any { it.normalName() == "p" } }
        var number = element.attr("start").toIntOrNull() ?: 1
        val result = Markdown()
        val enabled = has(if (ordered) MarkdownFeature.ORDERED_LIST else MarkdownFeature.UNORDERED_LIST)
        for (item in items) {
            item.attr("value").toIntOrNull()?.let { number = it }
            val marker = if (ordered) "$number. " else "- "
            number++
            val content = blocks(item.childNodes(), if (loose) BLOCK_SEPARATOR else LINE_SEPARATOR)
            if (result.text.isNotEmpty()) result.appendSyntax(if (loose) BLOCK_SEPARATOR else LINE_SEPARATOR)
            if (enabled) {
                result.append(content.prefixLines(marker, " ".repeat(marker.length)))
            } else {
                result.append(content)
            }
        }
        return result
    }

    private fun table(element: Element): Markdown {
        val rows = element.select("tr").filter { it.closest("table") == element }
        val result = Markdown()
        if (rows.isEmpty()) return result
        if (!has(MarkdownFeature.TABLE)) {
            rows.forEach { row ->
                val cells = row.children().filter { it.normalName() in TABLE_CELLS }
                val line = Markdown()
                cells.forEachIndexed { index, cell ->
                    if (index > 0) line.appendSyntax(" ")
                    line.append(inline(cell.childNodes(), singleLine = true))
                }
                if (result.text.isNotEmpty()) result.appendSyntax(LINE_SEPARATOR)
                result.append(line)
            }
            return result
        }
        val columns = rows.maxOf { row -> row.children().count { it.normalName() in TABLE_CELLS } }
        rows.forEachIndexed { index, row ->
            val cells = row.children().filter { it.normalName() in TABLE_CELLS }
            if (index > 0) result.appendSyntax(LINE_SEPARATOR)
            result.appendSyntax("|")
            for (column in 0 until columns) {
                result.appendSyntax(" ")
                cells.getOrNull(column)?.let { result.append(inline(it.childNodes(), singleLine = true, tableCell = true)) }
                result.appendSyntax(" |")
            }
            if (index == 0) result.appendSyntax("\n|" + " --- |".repeat(columns))
        }
        return result
    }

    /**
     * [nodes] as the inline markdown of whole lines, without whitespace around it. A [singleLine] has spaces in place
     * of line breaks.
     */
    private fun inline(nodes: List<Node>, singleLine: Boolean = false, tableCell: Boolean = false): Markdown {
        val content = inlines(nodes, InlineScope(singleLine, tableCell)).withBlankEdgesOutside()
        val context = InlineContext(linkLabel = false, after = null, afterIsDelimiter = false, mustShareRun = false)
        return Markdown().apply { appendInlines(content, context) }.trimmed().escaped(escaper(tableCell))
    }

    /** Where inline nodes are read. Formatting inside [formatting] of the same kind changes nothing. */
    private data class InlineScope(
        val singleLine: Boolean,
        val tableCell: Boolean,
        val linkLabel: Boolean = false,
        val formatting: Set<String> = emptySet(),
        val roomMentions: Boolean = true,
    )

    /** [nodes] as what they are written as, with adjacent text, code and formatting of the same kind merged. */
    private fun inlines(nodes: List<Node>, scope: InlineScope): List<Inline> = nodes.flatMap { node ->
        when (node) {
            is TextNode -> text(node.wholeText.collapseLineBreaks(), scope)
            is Element -> element(node, scope)
            else -> emptyList()
        }
    }.mergedAdjacent()

    private fun children(element: Element, scope: InlineScope) = inlines(element.childNodes(), scope)

    /** [text] with each `@room` as a room mention, like when rendering. */
    private fun text(text: String, scope: InlineScope): List<Inline> {
        if (!allowRoomMention || !scope.roomMentions) return plainText(text)
        return text.split(MENTION_ROOM).flatMapIndexed { index, part ->
            val mention = if (index > 0) entity(style.formatRoomMention()) { start, end -> MatrixInlineEntity.RoomMention(start, end) } else emptyList()
            mention + plainText(part)
        }
    }

    private fun plainText(text: String): List<Inline> = if (text.isEmpty()) emptyList() else listOf(Inline.Text(text))

    private fun entity(visibleText: String, create: (start: Int, end: Int) -> MatrixInlineEntity): List<Inline> =
        if (visibleText.isEmpty()) emptyList() else listOf(Inline.Entity(visibleText, create))

    private fun element(element: Element, scope: InlineScope): List<Inline> = when (val kind = element.formattingKind()) {
        "code" -> code(element, scope)
        null -> when (element.normalName()) {
            "a" -> link(element, scope)
            "img" -> image(element, scope)
            "br" -> listOf(Inline.Syntax(if (scope.singleLine) " " else LINE_SEPARATOR, outline = " "))
            // Blocks nested in inline content, which only foreign HTML has
            in BLOCK_TAGS -> {
                val content = children(element, scope.copy(roomMentions = scope.roomMentions && element.normalName() != "pre"))
                if (scope.singleLine) content else listOf(Inline.LineStart) + content
            }
            else -> children(element, scope)
        }
        else -> {
            val content = children(element, scope.copy(formatting = scope.formatting + kind))
            val delimiters = delimitersFor(kind)
            if (kind in scope.formatting || delimiters.isEmpty() || content.isEmpty()) {
                content
            } else {
                val reason = element.attr("data-mx-spoiler").replace("|", "").collapseLineBreaks().trim()
                listOf(Inline.Formatted(kind, delimiters, reason, content))
            }
        }
    }

    /** The markdown delimiters that may format [kind], in order of preference. */
    private fun delimitersFor(kind: String): List<String> = when (kind) {
        "strong" -> listOf("**", "__").takeIf { has(MarkdownFeature.BOLD) }
        "em" -> listOf("*", "_").takeIf { has(MarkdownFeature.ITALIC) }
        "del" -> listOf("~~").takeIf { has(MarkdownFeature.STRIKETHROUGH) }
        "spoiler" -> listOf("||").takeIf { has(MarkdownFeature.SPOILER) }
        else -> null
    }.orEmpty()

    private fun code(element: Element, scope: InlineScope): List<Inline> {
        val code = element.wholeText().let { if (scope.singleLine) it.replace('\n', ' ') else it }
        // GFM splits table cells at pipes even inside code spans
        val asCodeSpan = has(MarkdownFeature.INLINE_CODE) && code.isNotBlank() && !(scope.tableCell && '|' in code)
        return if (asCodeSpan) listOf(Inline.Code(code)) else plainText(code)
    }

    private fun link(element: Element, scope: InlineScope): List<Inline> {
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

    private fun image(element: Element, scope: InlineScope): List<Inline> {
        val src = element.attr("src")
        val alt = element.attr("alt").takeIf(String::isNotBlank)?.collapseLineBreaks()
        val title = element.attr("title").takeIf(String::isNotBlank)?.collapseLineBreaks()
        if (src.startsWith(MXC_SCHEME)) {
            val image = InlineImageInfo(
                uri = src,
                isEmote = element.hasAttr("data-mx-emoticon"),
                width = element.attr("width").toIntOrNull(),
                height = element.attr("height").toIntOrNull(),
                title = title,
                alt = alt,
            )
            val visibleText = image.emoteFallbackText ?: alt ?: title ?: src
            return entity(visibleText) { start, end -> MatrixInlineEntity.InlineImage(start, end, image) }
        }
        // Image alt texts are sent as typed, so brackets in them can't be escaped
        val asMarkdown = has(MarkdownFeature.IMAGE) && !scope.linkLabel && src.isNotBlank() && alt?.none { it == '[' || it == ']' } != false
        if (!asMarkdown) return plainText(alt.orEmpty())
        val markdown = "![${alt.orEmpty()}](${linkDestination(src)}${title?.let(::linkTitle).orEmpty()})"
        return listOf(Inline.Syntax(markdown, outline = "!)"))
    }

    /**
     * Where inline content is written. [after] is the character that follows it, null where a line ends, and
     * [afterIsDelimiter] whether it is the closing delimiter of the formatting it is in. Strong or emphasis at one
     * edge of the other [mustShareRun] there if the enclosing delimiters expect it.
     */
    private data class InlineContext(
        val linkLabel: Boolean,
        val after: Char?,
        val afterIsDelimiter: Boolean,
        val mustShareRun: Boolean,
    )

    private fun Markdown.appendInlines(nodes: List<Inline>, context: InlineContext) {
        nodes.forEachIndexed { index, node ->
            val next = nodes.getOrNull(index + 1)?.outline?.first()
            val nodeContext = if (next == null) context else context.copy(after = if (next.isWhitespace()) ' ' else next, afterIsDelimiter = false)
            appendInline(node, nodeContext)
        }
    }

    private fun Markdown.appendInline(node: Inline, context: InlineContext) {
        when (node) {
            is Inline.Text -> appendText(node.text, context.linkLabel)
            is Inline.Syntax -> appendSyntax(node.syntax)
            is Inline.Code -> appendSyntax(node.syntax)
            is Inline.Entity -> appendEntity(node.visibleText, node.create)
            is Inline.LineStart -> if (text.isNotEmpty() && !isAtLineStart()) appendSyntax(LINE_SEPARATOR)
            is Inline.Link -> {
                appendSyntax("[")
                append(Markdown(preceding = '[').apply { appendInlines(node.label, context.copy(linkLabel = true, after = ']', afterIsDelimiter = false)) })
                appendSyntax(node.target)
            }
            is Inline.Formatted -> appendFormatted(node, context)
        }
    }

    /**
     * Wraps the content of [node] in the first of its delimiters that opens and closes where it is. If none does,
     * punctuation at the edges of its text goes outside of the delimiters, and if none does even then, the content
     * stays unformatted.
     */
    private fun Markdown.appendFormatted(node: Inline.Formatted, context: InlineContext) {
        for (punctuationOutside in listOf(false, true)) {
            val (leadingPunctuation, inner, trailingPunctuation) =
                if (punctuationOutside) node.children.splitEdgePunctuation() else Triple("", node.children, "")
            // Removing punctuation may leave whitespace at the edges
            val (leadingBlank, content, trailingBlank) = inner.splitBlankEdges()
            if (content.isEmpty()) continue
            val before = if (leadingBlank.isNotEmpty()) ' ' else leadingPunctuation.lastOrNull() ?: last
            val after = if (trailingBlank.isNotEmpty()) ' ' else trailingPunctuation.firstOrNull() ?: context.after
            val enclosing = listOfNotNull(
                precedingSyntax.takeIf { leadingPunctuation.isEmpty() },
                context.after.takeIf { trailingPunctuation.isEmpty() && context.afterIsDelimiter },
            )
            val candidates = if (context.mustShareRun && node.delimiters.any { it[0] in enclosing }) {
                node.delimiters.filter { it[0] in enclosing }
            } else {
                // A shared run is harder to read
                node.delimiters.sortedBy { it[0] in enclosing }
            }
            val closedBefore = closedRun?.takeIf { it.end == text.length && leadingPunctuation.isEmpty() }
            val (delimiter, shareRuns, outline) = listOf(false, true).firstNotNullOfOrNull { shareRuns ->
                val outline = contentOutline(node.kind, content, shareRuns)
                candidates.firstOrNull {
                    // A delimiter right after closing ones of the same character shares their run
                    val closed = closedBefore?.takeIf { run -> run.delimiter == it[0] }
                    val runPrecededBy = if (closed == null) before else closed.precededBy ?: return@firstOrNull false
                    fits(it[0], runPrecededBy, outline, after, beforeRunCloses = closed != null)
                }?.let { Triple(it, shareRuns, outline) }
            } ?: continue
            val contentContext = context.copy(after = delimiter[0], afterIsDelimiter = true, mustShareRun = shareRuns)
            val written = Markdown(preceding = delimiter[0]).apply { appendInlines(content, contentContext) }
            appendText(leadingPunctuation, context.linkLabel)
            appendInlines(leadingBlank, context)
            appendSyntax(if (node.reason.isEmpty()) delimiter else "$delimiter${node.reason}|")
            append(written)
            appendSyntax(delimiter)
            // A run that already closes nested formatting too can't also open more
            closedRun = ClosedRun(text.length, delimiter[0], outline.last().takeIf { written.text.last() != delimiter[0] })
            appendInlines(trailingBlank, context)
            appendText(trailingPunctuation, context.linkLabel)
            return
        }
        appendInlines(node.children, context)
    }

    /**
     * The outline of [content] in formatting of [kind]. If it [shareRuns], strong or emphasis at an edge of the other
     * shares the delimiter run there, so that its own delimiters aren't seen there. Otherwise, sharing a run only
     * ever makes the delimiters open and close more readily than the outline tells.
     */
    private fun contentOutline(kind: String, content: List<Inline>, shareRuns: Boolean): String =
        content.withIndex().joinToString("") { (index, node) ->
            val atEdge = index == 0 || index == content.lastIndex
            if (shareRuns && atEdge && node is Inline.Formatted && setOf(kind, node.kind) == setOf("strong", "em")) {
                node.children.outline()
            } else {
                node.outline
            }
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

    private fun escaper(tableCell: Boolean = false) = MarkdownEscaper(
        if (flavour.stripEscapeBackslashes) features else emptySet(),
        tableCell = tableCell,
        bareLinkRanges = flavour::bareLinkRanges,
    )

    private companion object {
        const val BLOCK_SEPARATOR = "\n\n"
        const val LINE_SEPARATOR = "\n"
        const val LANGUAGE_CLASS_PREFIX = "language-"
        const val MXC_SCHEME = "mxc://"
        val TABLE_CELLS = setOf("th", "td")
        val BLOCK_TAGS = setOf(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "ul", "ol", "li", "table", "hr",
            "details", "summary",
        )
    }
}

/**
 * Markdown text with the entities in it, in text order. It follows [preceding] markdown syntax, or starts a line
 * if that is null.
 */
private class Markdown(private val preceding: Char? = null) {
    val text = StringBuilder()
    val entities = mutableListOf<MatrixInlineEntity>()
    private val literals = mutableListOf<LiteralText>()

    val last: Char? get() = text.lastOrNull() ?: preceding

    /** The syntax this markdown follows, while it is empty. */
    val precedingSyntax: Char? get() = preceding.takeIf { text.isEmpty() }

    /** The closing delimiters last written, which only stay at the end of this markdown until something follows. */
    var closedRun: ClosedRun? = null

    fun isAtLineStart() = last == null || last == '\n'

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

    /** This markdown, which is all of the lines it is on, with its plain text escaped where it would read as markdown. */
    fun escaped(escaper: MarkdownEscaper): Markdown {
        // Entities are placeholders when markdown is parsed, whatever their text
        val parsedText = StringBuilder(text)
        for (entity in entities) for (index in entity.start until entity.end) parsedText[index] = EntityMasking.PLACEHOLDER
        val escapes = escaper.escapeIndices(parsedText.toString(), literals)
        val result = Markdown(preceding)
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

/** Punctuation as jetbrains-markdown reads it around delimiters, which leaves out symbols such as emoji. */
private fun Char.isMarkdownPunctuation() = this in ASCII_PUNCTUATION || category in UNICODE_PUNCTUATION

private val UNICODE_PUNCTUATION = setOf(
    CharCategory.CONNECTOR_PUNCTUATION,
    CharCategory.DASH_PUNCTUATION,
    CharCategory.START_PUNCTUATION,
    CharCategory.END_PUNCTUATION,
    CharCategory.INITIAL_QUOTE_PUNCTUATION,
    CharCategory.FINAL_QUOTE_PUNCTUATION,
    CharCategory.OTHER_PUNCTUATION,
    CharCategory.MATH_SYMBOL,
)

private fun Char?.isBlankOrPunctuation() = this == null || isWhitespace() || isMarkdownPunctuation()

/** Stands for the delimiters of nested formatting that doesn't share a run with the enclosing ones. */
private const val NESTED_DELIMITER = '.'

/**
 * Whether [delimiter] runs open and close around content with [outline] between [before] and [after], where null is
 * the start or end of a line. If [beforeRunCloses], the opening run also closes formatting before it.
 */
private fun fits(delimiter: Char, before: Char?, outline: String, after: Char?, beforeRunCloses: Boolean): Boolean {
    val first = outline.first()
    val last = outline.last()
    // jetbrains-markdown doesn't close a run right after an escaped character of the same kind
    if (last == delimiter) return false
    return canOpen(delimiter, before, first) && (!beforeRunCloses || canClose(delimiter, before, first)) &&
        canClose(delimiter, last, after)
}

/**
 * The closing [delimiter] run ending at [end] in markdown, and the character [precededBy] as markdown reads it, or
 * null if the run also closes nested formatting.
 */
private data class ClosedRun(val end: Int, val delimiter: Char, val precededBy: Char?)

// CommonMark's rules for delimiter runs between the characters before and after them, null at a line's edges

private fun isLeftFlanking(before: Char?, after: Char?) =
    after != null && !after.isWhitespace() && (!after.isMarkdownPunctuation() || before.isBlankOrPunctuation())

private fun isRightFlanking(before: Char?, after: Char?) =
    before != null && !before.isWhitespace() && (!before.isMarkdownPunctuation() || after.isBlankOrPunctuation())

private fun canOpen(delimiter: Char, before: Char?, after: Char?) = isLeftFlanking(before, after) &&
    (delimiter != '_' || !isRightFlanking(before, after) || before?.isMarkdownPunctuation() == true)

private fun canClose(delimiter: Char, before: Char?, after: Char?) = isRightFlanking(before, after) &&
    (delimiter != '_' || !isLeftFlanking(before, after) || after?.isMarkdownPunctuation() == true)

/** A piece of inline content as it is written. Delimiters next to it see its [outline]. */
private sealed interface Inline {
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
     * [children] in formatting of [kind], which is written with the first of [delimiters] that fits. Its outline has
     * punctuation in place of the delimiters, which differs from enclosing ones.
     */
    data class Formatted(val kind: String, val delimiters: List<String>, val reason: String, val children: List<Inline>) : Inline {
        override val outline: String by lazy {
            val inner = children.outline()
            // Punctuation at the edges of nested formatting may go outside of its delimiters
            val leading = inner.takeWhile { it.isMarkdownPunctuation() }
            val trailing = inner.takeLastWhile { it.isMarkdownPunctuation() }
            "$leading$NESTED_DELIMITER$inner$NESTED_DELIMITER$trailing"
        }
    }
}

private fun List<Inline>.outline(): String = joinToString("") { it.outline }

/** Merges adjacent text and code, and adjacent formatting of the same kind into the first of it. */
private fun List<Inline>.mergedAdjacent(): List<Inline> = fold(mutableListOf()) { result, node ->
    val previous = result.lastOrNull()
    val merged = when {
        previous is Inline.Text && node is Inline.Text -> Inline.Text(previous.text + node.text)
        previous is Inline.Code && node is Inline.Code -> Inline.Code(previous.code + node.code)
        // Adjacent spoilers merge even with different reasons, keeping the first, so that none is lost
        previous is Inline.Formatted && node is Inline.Formatted && previous.kind == node.kind ->
            previous.copy(children = (previous.children + node.children).mergedAdjacent())
        else -> null
    }
    if (merged == null) result += node else result[result.lastIndex] = merged
    result
}

/** Puts whitespace at the edges of formatting outside of it, and leaves out formatting that has nothing else. */
private fun List<Inline>.withBlankEdgesOutside(): List<Inline> = flatMap { node ->
    when (node) {
        is Inline.Formatted -> {
            val (leading, content, trailing) = node.children.withBlankEdgesOutside().splitBlankEdges()
            leading + listOfNotNull(node.copy(children = content).takeIf { content.isNotEmpty() }) + trailing
        }
        is Inline.Link -> listOf(node.copy(label = node.label.withBlankEdgesOutside()))
        else -> listOf(node)
    }
}

/** The whitespace at the start of this content, the content without whitespace at its edges, and that at its end. */
private fun List<Inline>.splitBlankEdges(): Triple<List<Inline>, List<Inline>, List<Inline>> {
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
private fun List<Inline>.splitEdgePunctuation(): Triple<String, List<Inline>, String> {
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

private fun String.collapseLineBreaks() = replace(LINE_BREAK_WHITESPACE, " ")

private val LINE_BREAK_WHITESPACE = Regex("""[ \t]*[\r\n]+[ \t\r\n]*""")

private fun String.longestRunOf(char: Char): Int {
    var longest = 0
    var current = 0
    for (c in this) {
        current = if (c == char) current + 1 else 0
        longest = maxOf(longest, current)
    }
    return longest
}

private fun Element.formattingKind(): String? = when (normalName()) {
    "b", "strong" -> "strong"
    "i", "em" -> "em"
    "s", "del", "strike" -> "del"
    "code" -> "code"
    "span" -> if (hasAttr("data-mx-spoiler")) "spoiler" else null
    else -> null
}
