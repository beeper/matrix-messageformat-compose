package com.beeper.android.messageformat.markdown.html

import com.beeper.android.messageformat.markdown.ATX_HEADINGS
import com.beeper.android.messageformat.markdown.MatrixMarkdownElementTypes
import com.beeper.android.messageformat.markdown.MatrixMarkdownTokenTypes
import com.beeper.android.messageformat.markdown.MarkdownFeature
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.LeafASTNode
import org.intellij.markdown.ast.accept
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.ast.impl.ListCompositeNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.html.InlineLinkGeneratingProvider
import org.intellij.markdown.html.LinkGeneratingProvider
import org.intellij.markdown.html.SimpleTagProvider
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.html.makeXssSafeDestination
import org.intellij.markdown.parser.LinkMap

/** [GeneratingProvider]s for the Matrix HTML subset, with every newline inside a paragraph rendered as `<br>`. */
internal object MatrixHtmlProviders {

    fun create(
        features: Set<MarkdownFeature>,
        stripEscapeBackslashes: Boolean,
        sentEntityText: (CharSequence) -> CharSequence = { it },
    ): Map<IElementType, GeneratingProvider> = buildMap {
        val blockQuotes = MarkdownFeature.BLOCKQUOTE in features
        val inline = InlineRenderer(blockQuoteMarkersAreSyntax = blockQuotes, stripEscapeBackslashes)
        put(MarkdownElementTypes.PARAGRAPH, InlineTagProvider(inline, "p"))
        put(MarkdownTokenTypes.HARD_LINE_BREAK, RawHtmlProvider(LINE_BREAK))
        put(MarkdownTokenTypes.HTML_TAG, EscapedTextProvider)
        if (!blockQuotes) put(MarkdownTokenTypes.BLOCK_QUOTE, EscapedTextProvider)
        val italic = MarkdownFeature.ITALIC in features
        val bold = MarkdownFeature.BOLD in features
        put(MarkdownElementTypes.EMPH, inline.tagOrLiteral("em", italic, markerTokens = 1))
        put(MarkdownElementTypes.STRONG, inline.tagOrLiteral("strong", bold, markerTokens = 2))
        // Only `~~text~~` is strikethrough. The parser also matches `~text~`, which stays plain text
        put(GFMElementTypes.STRIKETHROUGH, InlineTagProvider(inline, "del", markerTokens = 2, GFMTokenTypes.TILDE))
        put(MatrixMarkdownElementTypes.SPOILER, SpoilerProvider(inline, sentEntityText))
        put(MarkdownElementTypes.CODE_SPAN, CodeSpanProvider(sentEntityText))
        put(MarkdownElementTypes.CODE_FENCE, CodeFenceProvider(sentEntityText))
        put(MarkdownElementTypes.BLOCK_QUOTE, SimpleTagProvider("blockquote"))
        put(MarkdownElementTypes.UNORDERED_LIST, SimpleTagProvider("ul"))
        put(MarkdownElementTypes.ORDERED_LIST, OrderedListProvider)
        put(MarkdownElementTypes.LIST_ITEM, ListItemProvider(inline))
        put(MarkdownTokenTypes.ATX_CONTENT, InlineTagProvider(inline, tagName = null))
        ATX_HEADINGS.forEachIndexed { index, type -> put(type, SimpleTagProvider("h${index + 1}")) }
        put(MarkdownElementTypes.INLINE_LINK, InlineLinkProvider(inline, sentEntityText))
        put(MarkdownElementTypes.AUTOLINK, AutolinkProvider)
        put(MarkdownElementTypes.IMAGE, ImageProvider(sentEntityText))
        put(MarkdownTokenTypes.HORIZONTAL_RULE, RawHtmlProvider("<hr>"))
        put(GFMElementTypes.TABLE, TableProvider)
        put(GFMTokenTypes.CELL, InlineTagProvider(inline, tagName = null))
    }

    private fun InlineRenderer.tagOrLiteral(tagName: String, enabled: Boolean, markerTokens: Int) =
        if (enabled) InlineTagProvider(this, tagName, markerTokens) else InlineTagProvider(this, tagName = null)
}

private const val LINE_BREAK = "<br>"

internal fun escapeHtml(text: CharSequence): String =
    EntityConverter.replaceEntities(text, processEntities = false, processEscapes = false)

private val NUMERIC_CHARACTER_REFERENCE_REGEX = Regex("&#(?:[xX]([0-9a-fA-F]{1,8})|([0-9]{1,8}));")

/** Keeps references to code points beyond Unicode as literal text, since [EntityConverter] can't decode them. */
private fun escapeInvalidCharacterReferences(text: CharSequence): CharSequence {
    if (!text.contains("&#")) return text
    return NUMERIC_CHARACTER_REFERENCE_REGEX.replace(text) { match ->
        val (hex, decimal) = match.destructured
        val codePoint = if (hex.isNotEmpty()) hex.toLong(16) else decimal.toLong()
        if (codePoint > Character.MAX_CODE_POINT) "&amp;${match.value.substring(1)}" else match.value
    }
}

internal fun decodeEntities(text: CharSequence): String =
    EntityConverter.replaceEntities(escapeInvalidCharacterReferences(text), processEntities = true, processEscapes = false)

internal fun normalizeLinkDestination(destination: CharSequence, processEscapes: Boolean): CharSequence =
    LinkMap.normalizeDestination(escapeInvalidCharacterReferences(destination), processEscapes)

internal fun normalizeLinkTitle(title: CharSequence): CharSequence =
    LinkMap.normalizeTitle(escapeInvalidCharacterReferences(title))

/** Renders inline children with newlines as `<br>`, dropping continuation indentation and surrounding whitespace. */
private class InlineRenderer(
    private val blockQuoteMarkersAreSyntax: Boolean,
    private val stripEscapeBackslashes: Boolean,
) {

    /** HTML-escapes the text of [leaf]. Entities like `&copy;` are not decoded, so they show up as typed. */
    private fun leafHtml(text: String, leaf: ASTNode): String = EntityConverter.replaceEntities(
        leaf.getTextInNode(text),
        processEntities = false,
        processEscapes = stripEscapeBackslashes && leaf.type !in LITERAL_TOKENS,
    )

    fun render(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, children: List<ASTNode>) {
        var from = 0
        var to = children.size
        while (from < to && children[from].type == MarkdownTokenTypes.WHITE_SPACE) from++
        while (to > from && children[to - 1].type == MarkdownTokenTypes.WHITE_SPACE) to--

        var afterLineBreak = false
        for (child in children.subList(from, to)) {
            val isLineBreak = child.type == MarkdownTokenTypes.EOL || child.type == MarkdownTokenTypes.HARD_LINE_BREAK
            val isQuoteMarker = blockQuoteMarkersAreSyntax && child.type == MarkdownTokenTypes.BLOCK_QUOTE
            val isBackslashBreak = child.type == MarkdownTokenTypes.HARD_LINE_BREAK && text[child.startOffset] == '\\'
            if (isBackslashBreak && !stripEscapeBackslashes) visitor.consumeHtml("\\")
            when {
                isQuoteMarker -> Unit
                isLineBreak && afterLineBreak -> Unit
                isLineBreak -> visitor.consumeHtml(LINE_BREAK)
                afterLineBreak && child.type == MarkdownTokenTypes.WHITE_SPACE -> Unit
                child is LeafASTNode -> visitor.consumeHtml(leafHtml(text, child))
                else -> child.accept(visitor)
            }
            val continuesLineStart = child.type == MarkdownTokenTypes.WHITE_SPACE || isQuoteMarker
            afterLineBreak = isLineBreak || (afterLineBreak && continuesLineStart)
        }
    }

    private companion object {
        val LITERAL_TOKENS = setOf(MarkdownTokenTypes.HTML_TAG, MarkdownTokenTypes.BLOCK_QUOTE)
    }
}

/**
 * True if the node starts and ends with [markerTokens] delimiter tokens and has content in between.
 * If [marker] is given, each of those delimiter tokens must be of that type.
 */
internal fun ASTNode.hasMarkers(markerTokens: Int, marker: IElementType?): Boolean {
    if (children.size <= 2 * markerTokens) return false
    if (marker == null) return true
    return (children.take(markerTokens) + children.takeLast(markerTokens)).all { it.type == marker }
}

/** Wraps the inline content of a node in [tagName], dropping [markerTokens] delimiter tokens on each side. */
private class InlineTagProvider(
    private val inline: InlineRenderer,
    private val tagName: String?,
    private val markerTokens: Int = 0,
    private val marker: IElementType? = null,
) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        if (!node.hasMarkers(markerTokens, marker)) return inline.render(visitor, text, node.children)
        tagName?.let { visitor.consumeTagOpen(node, it) }
        inline.render(visitor, text, node.children.subList(markerTokens, node.children.size - markerTokens))
        tagName?.let { visitor.consumeTagClose(it) }
    }
}

private class RawHtmlProvider(private val html: String) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        visitor.consumeHtml(html)
    }
}

private object EscapedTextProvider : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        visitor.consumeHtml(escapeHtml(node.getTextInNode(text)))
    }
}

private class SpoilerProvider(
    private val inline: InlineRenderer,
    private val sentEntityText: (CharSequence) -> CharSequence,
) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val inner = node.children.subList(2, node.children.size - 2)
        val separator = inner.indexOfFirst { it.type == MatrixMarkdownTokenTypes.PIPE }
        val content = if (separator < 0) inner else inner.subList(separator + 1, inner.size)
        val reason =
            if (separator < 0) "" else text.substring(inner.first().startOffset, inner[separator].startOffset).trim()
        val attribute =
            if (reason.isEmpty()) "data-mx-spoiler" else "data-mx-spoiler=\"${sentEntityText(escapeHtml(reason))}\""
        visitor.consumeTagOpen(node, "span", attribute)
        inline.render(visitor, text, content)
        visitor.consumeTagClose("span")
    }
}

private class CodeSpanProvider(private val sentEntityText: (CharSequence) -> CharSequence) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val content = node.children.subList(1, node.children.size - 1)
            .joinToString(separator = "") { HtmlGenerator.leafText(text, it, replaceEscapesAndEntities = false) }
            .trim()
        visitor.consumeTagOpen(node, "code")
        visitor.consumeHtml(sentEntityText(content))
        visitor.consumeTagClose("code")
    }
}

private class CodeFenceProvider(private val sentEntityText: (CharSequence) -> CharSequence) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val indent = node.getTextInNode(text).commonPrefixWith(" ".repeat(10)).length
        val language = node.findChildOfType(MarkdownTokenTypes.FENCE_LANG)
            ?.let { HtmlGenerator.leafText(text, it).toString().trim().substringBefore(' ') }
            ?.takeIf { it.isNotEmpty() }
        visitor.consumeHtml("<pre>")
        visitor.consumeTagOpen(node, "code", language?.let { "class=\"language-$it\"" })
        // The line break ending the opening fence line is not content, every later one is
        var openingLineDone = false
        var lastWasContent = false
        for (child in node.children) {
            when (child.type) {
                MarkdownTokenTypes.CODE_FENCE_CONTENT -> {
                    val line = HtmlGenerator.leafText(text, child, replaceEscapesAndEntities = false)
                    visitor.consumeHtml(sentEntityText(HtmlGenerator.trimIndents(line, indent)))
                    openingLineDone = true
                    lastWasContent = true
                }
                MarkdownTokenTypes.EOL -> {
                    if (openingLineDone) visitor.consumeHtml("\n")
                    openingLineDone = true
                    lastWasContent = false
                }
            }
        }
        if (lastWasContent) visitor.consumeHtml("\n")
        visitor.consumeTagClose("code")
        visitor.consumeHtml("</pre>")
    }
}

private fun ASTNode.listItemNumber(text: String): Int? =
    findChildOfType(MarkdownTokenTypes.LIST_NUMBER)?.getTextInNode(text)?.toString()?.trim()?.dropLast(1)?.toIntOrNull()

private object OrderedListProvider : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val start = node.findChildOfType(MarkdownElementTypes.LIST_ITEM)?.listItemNumber(text)
        visitor.consumeTagOpen(node, "ol", start?.takeIf { it != 1 }?.let { "start=\"$it\"" })
        node.children.forEach { it.accept(visitor) }
        visitor.consumeTagClose("ol")
    }
}

private class ListItemProvider(private val inline: InlineRenderer) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val list = node.parent
        val tight = (list as? ListCompositeNode)?.loose == false
        visitor.consumeTagOpen(node, "li", jumpValueAttribute(list, node, text))
        for (child in node.children) {
            if (tight && child.type == MarkdownElementTypes.PARAGRAPH) {
                inline.render(visitor, text, child.children)
            } else {
                child.accept(visitor)
            }
        }
        visitor.consumeTagClose("li")
    }

    // Matrix clients display jumps in list numbering, which CommonMark would discard
    private fun jumpValueAttribute(list: ASTNode?, item: ASTNode, text: String): String? {
        if (list?.type != MarkdownElementTypes.ORDERED_LIST) return null
        val items = list.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }
        val index = items.indexOf(item)
        if (index <= 0) return null
        val number = item.listItemNumber(text) ?: return null
        val previous = items[index - 1].listItemNumber(text) ?: return null
        return if (number == previous + 1) null else "value=\"$number\""
    }
}

private class InlineLinkProvider(
    private val inline: InlineRenderer,
    private val sentEntityText: (CharSequence) -> CharSequence,
) : InlineLinkGeneratingProvider(baseURI = null) {
    override fun getRenderInfo(text: String, node: ASTNode): LinkGeneratingProvider.RenderInfo? {
        val label = node.findChildOfType(MarkdownElementTypes.LINK_TEXT) ?: return null
        return LinkGeneratingProvider.RenderInfo(
            label = label,
            destination = node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getTextInNode(text)
                ?.let { normalizeLinkDestination(it, true) } ?: "",
            title = node.findChildOfType(MarkdownElementTypes.LINK_TITLE)?.getTextInNode(text)
                ?.let { normalizeLinkTitle(it) },
        )
    }

    override fun renderLink(
        visitor: HtmlGenerator.HtmlGeneratingVisitor,
        text: String,
        node: ASTNode,
        info: LinkGeneratingProvider.RenderInfo,
    ) {
        val destination = makeXssSafeDestination(makeAbsoluteUrl(info.destination))
        val titleAttribute = info.title?.let { "title=\"${sentEntityText(it)}\"" }
        visitor.consumeTagOpen(node, "a", "href=\"$destination\"", titleAttribute)
        inline.render(visitor, text, info.label.children.subList(1, info.label.children.size - 1))
        visitor.consumeTagClose("a")
    }
}

private object AutolinkProvider : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val linkText = node.getTextInNode(text)
        // Decode entities in the label because the href decodes them too, and both should show the same URL
        val label = decodeEntities(linkText.subSequence(1, linkText.length - 1))
        val isEmail = node.findChildOfType(MarkdownTokenTypes.EMAIL_AUTOLINK) != null
        val destination =
            if (isEmail) "mailto:$label" else makeXssSafeDestination(normalizeLinkDestination(linkText, false))
        visitor.consumeTagOpen(node, "a", "href=\"$destination\"")
        visitor.consumeHtml(label)
        visitor.consumeTagClose("a")
    }
}

private object TableProvider : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val header = node.findChildOfType(GFMElementTypes.HEADER)
        val columns = header?.children?.count { it.type == GFMTokenTypes.CELL } ?: 0
        visitor.consumeTagOpen(node, "table")
        // Padding every row to the header width would make the output grow quadratically with the input
        var paddingBudget = node.endOffset - node.startOffset
        var bodyOpen = false
        for (child in node.children) {
            when (child.type) {
                GFMElementTypes.HEADER -> {
                    visitor.consumeHtml("<thead>")
                    paddingBudget -= renderRow(visitor, child, "th", columns, paddingBudget)
                    visitor.consumeHtml("</thead>")
                }
                GFMElementTypes.ROW -> {
                    if (!bodyOpen) {
                        visitor.consumeHtml("<tbody>")
                        bodyOpen = true
                    }
                    paddingBudget -= renderRow(visitor, child, "td", columns, paddingBudget)
                }
            }
        }
        if (bodyOpen) visitor.consumeHtml("</tbody>")
        visitor.consumeTagClose("table")
    }

    /** Returns the number of empty cells added to pad the row to [columns], at most [paddingBudget]. */
    private fun renderRow(
        visitor: HtmlGenerator.HtmlGeneratingVisitor,
        row: ASTNode,
        cellTag: String,
        columns: Int,
        paddingBudget: Int,
    ): Int {
        visitor.consumeTagOpen(row, "tr")
        val cells = row.children.filter { it.type == GFMTokenTypes.CELL }
        for (cell in cells.take(columns)) {
            visitor.consumeTagOpen(cell, cellTag)
            visitor.visitNode(cell)
            visitor.consumeTagClose(cellTag)
        }
        val padding = (columns - cells.size).coerceIn(0, paddingBudget.coerceAtLeast(0))
        repeat(padding) { visitor.consumeHtml("<$cellTag></$cellTag>") }
        visitor.consumeTagClose("tr")
        return padding
    }
}

/** Every value is HTML-escaped exactly once, as the destination and title already are when parsed. */
private class ImageProvider(private val sentEntityText: (CharSequence) -> CharSequence) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
        val link = node.findChildOfType(MarkdownElementTypes.INLINE_LINK)
            ?: return visitor.consumeHtml(escapeHtml(node.getTextInNode(text)))
        val label = link.findChildOfType(MarkdownElementTypes.LINK_TEXT)?.getTextInNode(text)
            ?.let { it.subSequence(1, it.length - 1) }?.toString() ?: ""
        val source = link.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getTextInNode(text)
            ?.let { makeXssSafeDestination(normalizeLinkDestination(it, true)) } ?: ""
        val title = link.findChildOfType(MarkdownElementTypes.LINK_TITLE)?.getTextInNode(text)
            ?.let { sentEntityText(normalizeLinkTitle(it)).toString() }
        val escapedLabel = sentEntityText(escapeHtml(label)).toString()
        if (title != null && title.startsWith(EMOTE_TITLE_PREFIX)) {
            // The mautrix convention for custom emotes in markdown: `![:shortcode:](mxc "Emoji: body")`
            val body = title.removePrefix(EMOTE_TITLE_PREFIX).takeIf { it != escapedLabel }
            return visitor.consumeHtml(customEmoteHtml(source, escapedLabel.removeSurrounding(":"), body))
        }
        val titleAttribute = title?.let { "title=\"$it\"" }
        visitor.consumeTagOpen(node, "img", "src=\"$source\"", "alt=\"$escapedLabel\"", titleAttribute)
    }

    private companion object {
        const val EMOTE_TITLE_PREFIX = "Emoji: "
    }
}
