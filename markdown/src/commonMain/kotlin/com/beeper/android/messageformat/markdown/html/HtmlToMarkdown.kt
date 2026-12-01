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
        body.unwrapNestedFormatting()
        body.mergeAdjacentFormatting()
        if (allowRoomMention) body.markRoomMentions()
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
    private fun inline(nodes: List<Node>, singleLine: Boolean = false, tableCell: Boolean = false): Markdown =
        Markdown()
            .apply { appendNodes(nodes, InlineContext(singleLine, tableCell, linkLabel = false, after = null, afterIsDelimiter = false, mustShareRun = false)) }
            .trimmed()
            .escaped(escaper(tableCell))

    /**
     * Where inline nodes are written. [after] is the character that follows them, null where a line ends, and
     * [afterIsDelimiter] whether it is the closing delimiter of the formatting they are in. Strong or emphasis at one
     * edge of the other [mustShareRun] there if the enclosing delimiters expect it.
     */
    private data class InlineContext(
        val singleLine: Boolean,
        val tableCell: Boolean,
        val linkLabel: Boolean,
        val after: Char?,
        val afterIsDelimiter: Boolean,
        val mustShareRun: Boolean,
    )

    private fun Markdown.appendNodes(nodes: List<Node>, context: InlineContext) {
        val contexts = arrayOfNulls<InlineContext>(nodes.size)
        var restStart: Char? = null
        var restIsBlank = true
        for (index in nodes.indices.reversed()) {
            // Whitespace at the end of formatted content goes outside of its delimiters
            contexts[index] = if (restIsBlank && context.afterIsDelimiter) context else context.copy(
                after = restStart?.let { if (it.isWhitespace()) ' ' else it } ?: context.after,
                afterIsDelimiter = false,
            )
            val outline = nodes[index].outline(context)
            outline.firstOrNull()?.let { restStart = it }
            if (outline.isNotBlank()) restIsBlank = false
        }
        nodes.forEachIndexed { index, node ->
            when (node) {
                is TextNode -> appendText(node.wholeText.collapseLineBreaks(), context.linkLabel)
                is Element -> appendElement(node, contexts[index]!!)
            }
        }
    }

    private fun Markdown.appendChildren(element: Element, context: InlineContext) = appendNodes(element.childNodes(), context)

    private fun Markdown.appendElement(element: Element, context: InlineContext) {
        when (element.formattingKind()) {
            "code" -> appendCodeSpan(element, context)
            null -> when (element.normalName()) {
                "a" -> appendLink(element, context)
                "img" -> appendImage(element, context)
                ROOM_MENTION_TAG -> appendEntity(style.formatRoomMention()) { start, end -> MatrixInlineEntity.RoomMention(start, end) }
                "br" -> appendSyntax(if (context.singleLine) " " else LINE_SEPARATOR)
                // Blocks nested in inline content, which only foreign HTML has
                in BLOCK_TAGS -> {
                    if (!context.singleLine && text.isNotEmpty() && !isAtLineStart()) appendSyntax(LINE_SEPARATOR)
                    appendChildren(element, context)
                }
                else -> appendChildren(element, context)
            }
            else -> appendFormatted(element, context)
        }
    }

    /** The markdown delimiters that may format [element], in order of preference. */
    private fun delimitersFor(element: Element): List<String> = when (element.formattingKind()) {
        "strong" -> listOf("**", "__").takeIf { has(MarkdownFeature.BOLD) }
        "em" -> listOf("*", "_").takeIf { has(MarkdownFeature.ITALIC) }
        "del" -> listOf("~~").takeIf { has(MarkdownFeature.STRIKETHROUGH) }
        "spoiler" -> listOf("||").takeIf { has(MarkdownFeature.SPOILER) }
        else -> null
    }.orEmpty()

    /**
     * Wraps [element]'s content in the first of its delimiters that opens and closes where it is, with surrounding
     * whitespace outside of them. If none does, punctuation at the edges of the element's text goes outside of the
     * delimiters, and if none does even then, the content stays unformatted.
     */
    private fun Markdown.appendFormatted(element: Element, context: InlineContext) {
        val delimiters = delimitersFor(element)
        for (punctuationOutside in listOf(false, true)) {
            val source = if (punctuationOutside) element.clone() else element
            val leadingPunctuation = if (punctuationOutside) source.edgeText(first = true)?.removeEdgePunctuation(fromStart = true).orEmpty() else ""
            // A text that is all punctuation is all leading
            val trailingPunctuation = if (punctuationOutside) source.edgeText(first = false)?.removeEdgePunctuation(fromStart = false).orEmpty() else ""
            val before = leadingPunctuation.lastOrNull() ?: last
            val after = trailingPunctuation.firstOrNull() ?: context.after
            val enclosing = listOfNotNull(
                precedingSyntax.takeIf { leadingPunctuation.isEmpty() },
                context.after.takeIf { trailingPunctuation.isEmpty() && context.afterIsDelimiter },
            )
            val candidates = if (context.mustShareRun && delimiters.any { it[0] in enclosing }) {
                delimiters.filter { it[0] in enclosing }
            } else {
                // A shared run is harder to read
                delimiters.sortedBy { it[0] in enclosing }
            }
            val closedBefore = closedRun?.takeIf { it.end == text.length && leadingPunctuation.isEmpty() }
            val (delimiter, shareRuns, outline) = listOf(false, true).firstNotNullOfOrNull { shareRuns ->
                val outline = contentOutline(source, context, shareRuns)
                candidates.firstOrNull {
                    // A delimiter right after closing ones of the same character shares their run
                    val closed = closedBefore?.takeIf { run -> run.delimiter == it[0] }
                    val runPrecededBy = if (closed == null) before else closed.precededBy ?: return@firstOrNull false
                    fits(it[0], runPrecededBy, outline, after, beforeRunCloses = closed != null)
                }?.let { Triple(it, shareRuns, outline) }
            } ?: continue
            val reason = element.attr("data-mx-spoiler").replace("|", "").collapseLineBreaks().trim()
            val opening = if (reason.isEmpty()) delimiter else "$delimiter$reason|"
            val contentContext = context.copy(after = delimiter[0], afterIsDelimiter = true, mustShareRun = shareRuns)
            val content = Markdown(preceding = delimiter[0]).apply { appendChildren(source, contentContext) }
            val start = content.text.indexOfFirst { !it.isWhitespace() }
            val end = content.text.indexOfLast { !it.isWhitespace() } + 1
            appendText(leadingPunctuation, context.linkLabel)
            append(content.slice(0, start))
            appendSyntax(opening)
            append(content.slice(start, end))
            appendSyntax(delimiter)
            // A run that already closes nested formatting too can't also open more
            val runPrecededBy = outline.last { !it.isWhitespace() }.takeIf { content.text[end - 1] != delimiter[0] }
            closedRun = ClosedRun(text.length, delimiter[0], runPrecededBy)
            append(content.slice(end, content.text.length))
            appendText(trailingPunctuation, context.linkLabel)
            return
        }
        appendChildren(element, context)
    }

    /**
     * The outline of [element]'s content. If it [shareRuns], strong or emphasis at an edge of the other shares the
     * delimiter run there, so that its own delimiters aren't seen there. Otherwise, sharing a run only ever makes
     * the delimiters open and close more readily than the outline tells.
     */
    private fun contentOutline(element: Element, context: InlineContext, shareRuns: Boolean): String {
        val nodes = element.childNodes()
        if (!shareRuns) return nodes.outline(context)
        val outlines = nodes.map { it.outline(context) }
        val first = outlines.indexOfFirst { it.isNotBlank() }
        val last = outlines.indexOfLast { it.isNotBlank() }
        return outlines.withIndex().joinToString("") { (index, outline) ->
            val node = nodes[index]
            val sharesRun = (index == first || index == last) && node is Element && delimitersFor(node).isNotEmpty() &&
                setOf(element.formattingKind(), node.formattingKind()) == setOf("strong", "em")
            if (sharesRun) node.childNodes().outline(context) else outline
        }
    }

    /**
     * The characters of [this] nodes' markdown as delimiters next to it see them. Entities are the placeholders that
     * stand for them, and nested formatting is punctuation that differs from the enclosing delimiters.
     */
    private fun List<Node>.outline(context: InlineContext): String = joinToString("") { it.outline(context) }

    private fun Node.outline(context: InlineContext): String = when (this) {
        is TextNode -> wholeText.collapseLineBreaks()
        is Element -> when {
            delimitersFor(this).isNotEmpty() -> {
                val content = childNodes().outline(context)
                val inner = content.trim()
                // Blank formatting is written without delimiters
                if (inner.isEmpty()) return content
                // Punctuation at the edges of nested formatting may go outside of its delimiters
                val leading = inner.takeWhile { it.isMarkdownPunctuation() }
                val trailing = inner.takeLastWhile { it.isMarkdownPunctuation() }
                "$leading$NESTED_DELIMITER$inner$NESTED_DELIMITER$trailing"
            }
            formattingKind() == "code" -> if (writesCodeSpan(this, context)) "`" else codeText(this, context)
            normalName() == "a" -> when (linkWriting(this, context)) {
                LinkWriting.MENTION -> EntityMasking.PLACEHOLDER.toString()
                LinkWriting.MARKDOWN -> "[)"
                LinkWriting.TEXT -> childNodes().outline(context)
            }
            normalName() == "img" -> when {
                attr("src").startsWith(MXC_SCHEME) -> EntityMasking.PLACEHOLDER.toString()
                imageMarkdownAlt(this, context) != null -> "!)"
                else -> attr("alt")
            }
            normalName() == ROOM_MENTION_TAG -> EntityMasking.PLACEHOLDER.toString()
            normalName() == "br" || normalName() in BLOCK_TAGS -> " "
            else -> childNodes().outline(context)
        }
        else -> ""
    }

    private fun codeText(element: Element, context: InlineContext) =
        element.wholeText().let { if (context.singleLine) it.replace('\n', ' ') else it }

    // GFM splits table cells at pipes even inside code spans
    private fun writesCodeSpan(element: Element, context: InlineContext): Boolean {
        val code = codeText(element, context)
        return has(MarkdownFeature.INLINE_CODE) && code.isNotBlank() && !(context.tableCell && '|' in code)
    }

    private fun Markdown.appendCodeSpan(element: Element, context: InlineContext) {
        val code = codeText(element, context)
        if (!writesCodeSpan(element, context)) return appendText(code, context.linkLabel)
        val fence = "`".repeat(code.longestRunOf('`') + 1)
        val padding = if (code.startsWith('`') || code.endsWith('`')) " " else ""
        appendSyntax("$fence$padding$code$padding$fence")
    }

    private enum class LinkWriting { MENTION, MARKDOWN, TEXT }

    private fun linkWriting(element: Element, context: InlineContext): LinkWriting {
        val href = element.attr("href")
        val linkText = element.text()
        if (MatrixPatterns.parseMatrixLink(href, isAutoLink = false) is MatrixToLink.UserMention && linkText.isNotBlank()) {
            return LinkWriting.MENTION
        }
        val isBareUrl = href == linkText || href == "https://$linkText" || href == "http://$linkText"
        val asMarkdown = !context.linkLabel && has(MarkdownFeature.INLINE_LINK) && href.isNotBlank() && !isBareUrl
        return if (asMarkdown) LinkWriting.MARKDOWN else LinkWriting.TEXT
    }

    private fun Markdown.appendLink(element: Element, context: InlineContext) {
        val href = element.attr("href")
        when (linkWriting(element, context)) {
            LinkWriting.MENTION -> {
                val userId = (MatrixPatterns.parseMatrixLink(href, isAutoLink = false) as MatrixToLink.UserMention).userId
                appendEntity(element.text()) { start, end -> MatrixInlineEntity.UserMention(start, end, userId) }
            }
            LinkWriting.TEXT -> appendChildren(element, context)
            LinkWriting.MARKDOWN -> {
                appendSyntax("[")
                append(Markdown(preceding = '[').apply { appendChildren(element, context.copy(linkLabel = true, after = ']', afterIsDelimiter = false)) })
                appendSyntax("](${linkDestination(href)}${element.attr("title").takeIf(String::isNotEmpty)?.let(::linkTitle).orEmpty()})")
            }
        }
    }

    /** The alt text a web image is written with as a markdown image, or null if it is written as its alt text. */
    private fun imageMarkdownAlt(element: Element, context: InlineContext): String? {
        val alt = element.attr("alt").takeIf(String::isNotBlank)?.collapseLineBreaks().orEmpty()
        // Image alt texts are sent as typed, so brackets in them can't be escaped
        val writable = has(MarkdownFeature.IMAGE) && !context.linkLabel && element.attr("src").isNotBlank() && '[' !in alt && ']' !in alt
        return alt.takeIf { writable }
    }

    private fun Markdown.appendImage(element: Element, context: InlineContext) {
        val src = element.attr("src")
        val alt = element.attr("alt").takeIf(String::isNotBlank)?.collapseLineBreaks()
        val title = element.attr("title").takeIf(String::isNotBlank)?.collapseLineBreaks()
        if (!src.startsWith(MXC_SCHEME)) {
            val markdownAlt = imageMarkdownAlt(element, context) ?: return alt?.let { appendText(it, context.linkLabel) } ?: Unit
            return appendSyntax("![$markdownAlt](${linkDestination(src)}${title?.let(::linkTitle).orEmpty()})")
        }
        val image = InlineImageInfo(
            uri = src,
            isEmote = element.hasAttr("data-mx-emoticon"),
            width = element.attr("width").toIntOrNull(),
            height = element.attr("height").toIntOrNull(),
            title = title,
            alt = alt,
        )
        val visibleText = image.emoteFallbackText ?: alt ?: title ?: src
        appendEntity(visibleText) { start, end -> MatrixInlineEntity.InlineImage(start, end, image) }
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

    /** The syntax this markdown follows, if all of it is whitespace, which goes outside of enclosing delimiters. */
    val precedingSyntax: Char? get() = preceding.takeIf { text.isBlank() }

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
 * the start or end of a line. Whitespace at the content's edges goes outside of the delimiters. If [beforeRunCloses],
 * the opening run also closes formatting before it.
 */
private fun fits(delimiter: Char, before: Char?, outline: String, after: Char?, beforeRunCloses: Boolean): Boolean {
    val first = outline.firstOrNull { !it.isWhitespace() } ?: return false
    val last = outline.last { !it.isWhitespace() }
    val opensAfter = if (outline.first().isWhitespace()) ' ' else before
    val closesBefore = if (outline.last().isWhitespace()) ' ' else after
    // jetbrains-markdown doesn't close a run right after an escaped character of the same kind
    if (last == delimiter) return false
    return canOpen(delimiter, opensAfter, first) && (!beforeRunCloses || canClose(delimiter, opensAfter, first)) &&
        canClose(delimiter, last, closesBefore)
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

/** The child text node at the start or end of this element, if it starts or ends with text. */
private fun Element.edgeText(first: Boolean): TextNode? = (if (first) childNodes().firstOrNull() else childNodes().lastOrNull()) as? TextNode

/** Removes the punctuation at the start or end of this text and returns it. */
private fun TextNode.removeEdgePunctuation(fromStart: Boolean): String {
    val text = wholeText
    val punctuation = if (fromStart) text.takeWhile { it.isMarkdownPunctuation() } else text.takeLastWhile { it.isMarkdownPunctuation() }
    text(if (fromStart) text.removePrefix(punctuation) else text.removeSuffix(punctuation))
    return punctuation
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

/** Stands for a room mention in the HTML being converted. */
private const val ROOM_MENTION_TAG = "mx-room-mention"

/** Puts each `@room` outside of code into its own element, which is a room mention like when rendering. */
private fun Element.markRoomMentions() {
    for (text in getAllElements().filter { it.closest("code, pre") == null }.flatMap { it.textNodes() }) {
        val parts = text.wholeText.split(MENTION_ROOM)
        if (parts.size == 1) continue
        parts.forEachIndexed { index, part ->
            if (index > 0) text.before(Element(ROOM_MENTION_TAG))
            if (part.isNotEmpty()) text.before(TextNode(part))
        }
        text.remove()
    }
}

/** Unwraps formatting inside formatting of the same kind, which changes nothing. */
private fun Element.unwrapNestedFormatting() {
    for (element in getAllElements()) {
        val kind = element.formattingKind() ?: continue
        if (element.parents().any { it.formattingKind() == kind }) element.unwrap()
    }
}

/** Merges each run of adjacent formatting elements of the same kind and attributes into its first element. */
private fun Element.mergeAdjacentFormatting() {
    for (element in getAllElements()) {
        val kind = element.formattingKind() ?: continue
        while (true) {
            val next = element.nextSibling() as? Element ?: break
            // Adjacent spoilers merge even with different reasons, keeping the first, so that none is lost
            if (next.formattingKind() != kind || (kind != "spoiler" && next.attributes() != element.attributes())) break
            element.appendChildren(next.childNodes())
            next.remove()
        }
    }
}

private fun Element.formattingKind(): String? = when (normalName()) {
    "b", "strong" -> "strong"
    "i", "em" -> "em"
    "s", "del", "strike" -> "del"
    "code" -> "code"
    "span" -> if (hasAttr("data-mx-spoiler")) "spoiler" else null
    else -> null
}
