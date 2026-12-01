package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import com.beeper.android.messageformat.markdown.MatrixMarkdownFlavour
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Converts Matrix HTML into the markdown of [flavour], with mentions and inline images as entities.
 * Formatting that the flavour can't express becomes its plain text. Plain text is escaped where it would read as
 * markdown, unless the flavour keeps backslashes as typed.
 */
internal class HtmlToMarkdown(
    private val flavour: MatrixMarkdownFlavour,
    style: MatrixBodyPreFormatStyle,
    allowRoomMention: Boolean,
) {

    private val features = flavour.features
    private val reader = InlineReader(features, style, allowRoomMention)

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
     * [nodes] as the inline markdown of whole lines, without whitespace around it: read as inline content, written
     * with the delimiters that fit, and then escaped. A [singleLine] has spaces in place of line breaks.
     */
    private fun inline(nodes: List<Node>, singleLine: Boolean = false, tableCell: Boolean = false): Markdown {
        val content = reader.read(nodes, singleLine, tableCell)
        return Markdown().also { InlineWriter(it).write(content) }.trimmed().escaped(escaper(tableCell))
    }

    private fun escaper(tableCell: Boolean = false) = MarkdownEscaper(
        if (flavour.stripEscapeBackslashes) features else emptySet(),
        tableCell = tableCell,
        bareLinkRanges = flavour::bareLinkRanges,
    )

    private companion object {
        const val BLOCK_SEPARATOR = "\n\n"
        const val LINE_SEPARATOR = "\n"
        const val LANGUAGE_CLASS_PREFIX = "language-"
        val TABLE_CELLS = setOf("th", "td")
    }
}

internal val BLOCK_TAGS = setOf(
    "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "ul", "ol", "li", "table", "hr",
    "details", "summary",
)
