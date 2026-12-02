package com.beeper.android.messageformat

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.AnnotatedString.Builder
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withAnnotation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import co.touchlab.kermit.Logger
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

internal const val VERBOSE_DBG = false

// Limits on what a table renders, since the grid composes rows x widest row cells
internal const val MAX_TABLE_ROWS = 100
internal const val MAX_TABLE_COLUMNS = 20
internal const val MAX_TABLE_SLOTS = 1000
// Tables nested deeper render their content as plain text
internal const val MAX_TABLE_NESTING = 2
// Elements nested deeper render their content as plain text, which also bounds how deeply annotations nest
internal const val MAX_ELEMENT_DEPTH = 100
// Code blocks past this many scrolling lines per message wrap instead, since each scrolling line composes its own text
internal const val MAX_SCROLLING_CODE_LINES = 100

const val MENTION_ROOM = "@room"

typealias Lookahead = List<Node>

/**
 * Parse `formatted_body` Matrix HTML into [AnnotatedString] for rendering, first step without any styling that may be
 * theme- or density-related. Second step is handled by [MatrixBodyStyledFormatter].
 * Supported tags as per Matrix spec: https://spec.matrix.org/unstable/client-server-api/#mroommessage-msgtypes
 */
class MatrixHtmlParser(
    private val newlineDbg: Boolean = false,
) {
    private val log = Logger.withTag("MatrixBodyParser")

    // Note, some fields in here may actually mutable (mostly for numbered lists)
    private data class RenderContext(
        val style: MatrixBodyPreFormatStyle,
        val allowRoomMention: Boolean,
        val unorderedListScope: UnorderedListScope? = null,
        val orderedListScope: OrderedListScope? = null,
        val preFormattedText: Boolean = false, // <pre> element
        val linkUrl: String? = null,
        val pendingBlankText: String? = null,
        val indentedBlockDepth: Int = 0,
        val currentAnnotationTags: List<String> = emptyList(),
        val tableDepth: Int = 0,
        val elementDepth: Int = 0,
        val indention: BlockIndention? = null,
        // Shared with table cells, which render in the same message
        val scrollingCodeLines: ScrollingCodeLines = ScrollingCodeLines(),
    ) {
        val shouldIgnoreWhitespace: Boolean
            get() = !preFormattedText && (unorderedListScope != null || orderedListScope != null)
        val inCodeBlock: Boolean
            get() = currentAnnotationTags.any {
                it == MatrixBodyAnnotations.BLOCK_CODE || it == MatrixBodyAnnotations.INLINE_CODE
            }
    }

    private data class RenderResultMeta(
        val inlineImages: MutableMap<String, InlineImageInfo> = mutableMapOf(),
        val inlineTables: MutableMap<String, InlineTableInfo> = mutableMapOf(),
        val inlineCodeBlocks: MutableMap<String, InlineCodeBlockInfo> = mutableMapOf(),
        val expandableItems: MutableSet<Int> = mutableSetOf(),
        // Builder length right after the last appended newline, to check for a trailing newline without copying the text
        var newlineEnd: Int = -1,
    ) {
        fun toResult(text: AnnotatedString) = MatrixBodyParseResult(
            text = text,
            inlineImages = inlineImages.toPersistentMap(),
            inlineTables = inlineTables.toPersistentMap(),
            inlineCodeBlocks = inlineCodeBlocks.toPersistentMap(),
            expandableItems = expandableItems.toPersistentSet(),
        )
    }

    private data class PreviousRenderedInfo(
        val nextShouldTrimBlank: Boolean = false,
        // If MatrixBodyStyledFormatter will add a paragraph style, it will ensure a newline for us,
        // in which case we sometimes may want to omit explicit newlines.
        val hasImplicitNewline: Boolean = false,
    )

    private data class OrderedListScope(
        var nextNumber: Int = 1,
    )

    private class ScrollingCodeLines(
        var remaining: Int = MAX_SCROLLING_CODE_LINES,
    )

    data class UnorderedListScope(
        val bullet: String,
    )

    /** Parse a `formatted_body` assuming `org.matrix.custom.html` format into a pre-processed annotated string, ready for further styling. */
    fun parseHtml(
        input: String,
        style: MatrixBodyPreFormatStyle,
        allowRoomMention: Boolean,
    ): MatrixBodyParseResult {
        val ts = System.currentTimeMillis()
        if (input.isBlank()) return MatrixBodyParseResult(AnnotatedString(""))
        val doc = Jsoup.parseBodyFragment(input.trim())
        val jsoupTs = System.currentTimeMillis()
        return parseHtml(doc, style, allowRoomMention).also {
            if (VERBOSE_DBG) {
                val now = System.currentTimeMillis()
                log.v("Parsed in ${now - ts} (${jsoupTs - ts} + ${now - jsoupTs}) ms; len=${input.length}->${it.text.length}; thread ${Thread.currentThread().name}")
            }
        }
    }

    /** Parse an already parsed jsoup DOM into a pre-processed annotated string, ready for further styling. */
    fun parseHtml(
        doc: Document,
        style: MatrixBodyPreFormatStyle,
        allowRoomMention: Boolean,
    ): MatrixBodyParseResult {
        val body = doc.body()
        val resultMeta = RenderResultMeta()
        val annotatedString = buildAnnotatedString {
            val ctx = RenderContext(style, allowRoomMention)
            appendNodes(body.childNodes(), ctx, resultMeta)
        }
        return resultMeta.toResult(annotatedString)
    }

    /** Similar to [parseHtml] but for `body` plaintext rendering. Still useful for auto-linkification and highlighting @room mentions. */
    fun parsePlaintext(
        input: String,
        style: MatrixBodyPreFormatStyle,
        allowRoomMention: Boolean,
    ): MatrixBodyParseResult {
        val annotatedString = buildAnnotatedString {
            appendTextContent(input, RenderContext(style, allowRoomMention), RenderResultMeta())
        }
        return MatrixBodyParseResult(annotatedString)
    }

    private fun Builder.appendNodes(
        nodes: List<Node>,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
        firstPreviousRenderedInfo: PreviousRenderedInfo? = null,
    ): PreviousRenderedInfo? {
        var previousRenderedInfo: PreviousRenderedInfo? = firstPreviousRenderedInfo
        nodes.forEachIndexed { index, node ->
            previousRenderedInfo = appendNode(node, nodes.subList(index+1, nodes.size), previousRenderedInfo, ctx, resultMeta)
                ?: previousRenderedInfo
        }
        return previousRenderedInfo
    }

    private fun Builder.appendNode(
        node: Node,
        lookahead: Lookahead,
        previousRenderedInfo: PreviousRenderedInfo?,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
    ): PreviousRenderedInfo? {
        return when (node) {
            is TextNode -> appendText(node, lookahead, previousRenderedInfo, ctx, resultMeta)
            is Element -> if (ctx.elementDepth >= MAX_ELEMENT_DEPTH) {
                appendTextContent(if (ctx.preFormattedText) node.wholeText() else node.text(), ctx, resultMeta)
                PreviousRenderedInfo()
            } else {
                appendElement(node, lookahead, previousRenderedInfo, ctx.copy(elementDepth = ctx.elementDepth + 1), resultMeta)
            }
            else -> null
        }
    }

    private fun Builder.appendText(
        node: TextNode,
        lookahead: Lookahead,
        previous: PreviousRenderedInfo?,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
    ): PreviousRenderedInfo? {
        if (ctx.shouldIgnoreWhitespace && node.isBlank) {
            return null
        }
        if (!ctx.preFormattedText && node.isBlank && (lookahead.shouldTrimEncompassingWhitespace() || previous?.nextShouldTrimBlank != false)) {
            return null
        }
        val text = if (ctx.preFormattedText) {
            if (lookahead.isEmpty()) {
                node.wholeText.removeSuffix("\n")
            } else {
                node.wholeText
            }
        } else if (previous?.nextShouldTrimBlank == true) {
            node.text().trimStart()
        } else {
            node.text()
        }.let {
            if (newlineDbg) {
                it.replace("\n", "[T]\n")
            } else {
                it
            }
        }
        appendTextContent(text, ctx, resultMeta)
        return PreviousRenderedInfo()
    }

    private fun Builder.appendTextContent(
        text: String,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
    ) {
        if (ctx.allowRoomMention && !ctx.preFormattedText && !ctx.inCodeBlock) {
            // Replace any occurrence of "@room" in the text with style.formatRoomMention()
            var currentIndex = 0
            var roomMentionIndex = text.indexOf(MENTION_ROOM)
            while (roomMentionIndex >= 0) {
                appendPlaintextWithAutoFormat(text.substring(currentIndex, roomMentionIndex), ctx, resultMeta)
                withAnnotation(MatrixBodyAnnotations.ROOM_MENTION, "") {
                    appendTracked(ctx.style.formatRoomMention(), resultMeta)
                }
                currentIndex = roomMentionIndex + MENTION_ROOM.length
                roomMentionIndex = text.indexOf(MENTION_ROOM, currentIndex)
            }
            appendPlaintextWithAutoFormat(text.substring(currentIndex, text.length), ctx, resultMeta)
        } else {
            appendPlaintextWithAutoFormat(text, ctx, resultMeta)
        }
    }

    private fun applyTabFormat(source: String, ctx: RenderContext): String {
        val formatTab = ctx.style.formatTab ?: return source
        if ('\t' !in source) return source
        return buildString {
            var lineStart = 0
            fun appendSegment(text: CharSequence) {
                val newline = text.lastIndexOf('\n')
                if (newline >= 0) lineStart = length + newline + 1
                append(text)
            }
            var currentSourceIndex = 0
            var tabSourceIndex = source.indexOf('\t')
            while (tabSourceIndex >= 0) {
                appendSegment(source.substring(currentSourceIndex, tabSourceIndex))
                appendSegment(formatTab(ctx.currentAnnotationTags, length - lineStart))
                currentSourceIndex = tabSourceIndex + 1
                tabSourceIndex = source.indexOf('\t', currentSourceIndex)
            }
            append(source, currentSourceIndex, source.length)
        }
    }

    private fun Builder.appendPlaintextWithAutoFormat(source: String, ctx: RenderContext, resultMeta: RenderResultMeta): String {
        val appendStart = length

        // Tab formatting
        val text = applyTabFormat(source, ctx)

        appendTracked(text, resultMeta)

        // Auto-linkification
        if (ctx.linkUrl == null && !ctx.preFormattedText && !ctx.inCodeBlock) {
            addAutoLinkAnnotations(text, appendStart, ctx.style)
        }
        return text
    }

    private fun Builder.appendHeading(
        el: Element,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
    ): PreviousRenderedInfo {
        // No need to add additional newlines when adding a paragraph style!
        val attributes = HeadingAttributes(tag = el.normalName(), indention = ctx.indention)
        withAnnotation(ctx, MatrixBodyAnnotations.HEADING, Json.encodeToString(attributes)) { ctx ->
            appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo(nextShouldTrimBlank = true)
        }
        return PreviousRenderedInfo(nextShouldTrimBlank = true)
    }

    private fun parseNodesToResult(
        nodes: List<Node>,
        style: MatrixBodyPreFormatStyle,
        allowRoomMention: Boolean,
        tableDepth: Int,
        elementDepth: Int,
        scrollingCodeLines: ScrollingCodeLines,
    ): MatrixBodyParseResult {
        val resultMeta = RenderResultMeta()
        val annotatedString = buildAnnotatedString {
            val ctx = RenderContext(
                style,
                allowRoomMention,
                tableDepth = tableDepth,
                elementDepth = elementDepth,
                scrollingCodeLines = scrollingCodeLines,
            )
            appendNodes(nodes, ctx, resultMeta)
        }
        return resultMeta.toResult(annotatedString)
    }

    private fun Element.isScrollableCodeBlock(ctx: RenderContext): Boolean {
        return !newlineDbg &&
            childNodes().all { it is TextNode } &&
            siblingNodes().all { it is TextNode && it.wholeText.all { char -> char == '\n' } } &&
            ctx.currentAnnotationTags.all { it in SCROLLABLE_CODE_BLOCK_PARENT_TAGS } &&
            wholeText().removeSuffix("\n").split('\n').count { it.isNotEmpty() } <= ctx.scrollingCodeLines.remaining
    }

    private fun Builder.appendScrollableCodeBlock(
        el: Element,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
    ) {
        val text = applyTabFormat(el.wholeText().removeSuffix("\n"), ctx)
        val id = "${MatrixBodyAnnotations.INLINE_CODE_BLOCK_PREFIX}${resultMeta.inlineCodeBlocks.size}"
        val lineEndId = "$id:end"
        val lines = mutableListOf<String>()
        text.split('\n').forEachIndexed { index, line ->
            if (index > 0) {
                appendTracked("\n", resultMeta)
            }
            if (line.isNotEmpty()) {
                val lineId = "$id:$index"
                append("\u200B")
                withAnnotation(MatrixBodyAnnotations.BLOCK_CODE_LINE, lineId) {
                    appendInlineContent(lineId, line)
                }
                appendInlineContent(lineEndId, "\u200B")
                lines += lineId
            }
        }
        if (lines.isNotEmpty()) {
            resultMeta.inlineCodeBlocks[id] = InlineCodeBlockInfo(lines = lines, lineEnd = lineEndId)
            ctx.scrollingCodeLines.remaining -= lines.size
        }
    }

    private fun Element.tableRows(): List<Element> {
        return childNodes().flatMap { node ->
            when (node) {
                is Element -> when (node.normalName()) {
                    "thead", "tbody" -> node.children().filter { it.normalName() == "tr" }
                    "tr" -> listOf(node)
                    else -> emptyList()
                }
                else -> emptyList()
            }
        }
    }

    private fun Element.tableCells(): List<Element> {
        return children().filter {
            when (it.normalName()) {
                "th", "td" -> true
                else -> false
            }
        }
    }

    private fun Element.parseTableInfo(
        ctx: RenderContext,
    ): InlineTableInfo {
        val tableDepth = ctx.tableDepth + 1
        val caption = children().firstOrNull { it.normalName() == "caption" }?.let {
            parseNodesToResult(it.childNodes(), ctx.style, ctx.allowRoomMention, tableDepth, ctx.elementDepth, ctx.scrollingCodeLines)
        }
        val rowElements = tableRows()
        val rows = mutableListOf<TableRowInfo>()
        var columns = 0
        var isTruncated = rowElements.size > MAX_TABLE_ROWS
        for (row in rowElements.take(MAX_TABLE_ROWS)) {
            val cellElements = row.tableCells()
            if (cellElements.size > MAX_TABLE_COLUMNS) isTruncated = true
            val keptCells = cellElements.take(MAX_TABLE_COLUMNS)
            if ((rows.size + 1) * maxOf(columns, keptCells.size) > MAX_TABLE_SLOTS) {
                isTruncated = true
                break
            }
            columns = maxOf(columns, keptCells.size)
            rows += TableRowInfo(
                cells = keptCells.map { cell ->
                    TableCellInfo(
                        isHeader = cell.normalName() == "th",
                        content = parseNodesToResult(cell.childNodes(), ctx.style, ctx.allowRoomMention, tableDepth, ctx.elementDepth, ctx.scrollingCodeLines),
                    )
                }
            )
        }
        return InlineTableInfo(
            rows = rows,
            caption = caption,
            indentionDepth = ctx.indentedBlockDepth,
            isTruncated = isTruncated,
        )
    }

    private fun Builder.appendElement(
        el: Element,
        lookahead: Lookahead,
        previousRenderedInfo: PreviousRenderedInfo?,
        ctx: RenderContext,
        resultMeta: RenderResultMeta,
    ): PreviousRenderedInfo? {
        return when (val normalName = el.normalName()) {
            "h1",
            "h2",
            "h3",
            "h4",
            "h5",
            "h6" -> appendHeading(el, ctx, resultMeta)

            // Styling
            "b", "strong" -> {
                if (ctx.style.stripPerMessageProfileFallback &&
                    el.hasAttr("data-mx-profile-fallback")) {
                    previousRenderedInfo
                } else {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
                    }
                }
            }
            "i", "em" -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
            }
            "code" -> {
                val annotation = if (ctx.preFormattedText) MatrixBodyAnnotations.BLOCK_CODE else MatrixBodyAnnotations.INLINE_CODE
                val nextPrevRenderInfo = withAnnotation(ctx, annotation, "") { ctx ->
                    if (ctx.style.scrollCodeBlocks && ctx.preFormattedText && el.isScrollableCodeBlock(ctx)) {
                        appendScrollableCodeBlock(el, ctx, resultMeta)
                        PreviousRenderedInfo()
                    } else {
                        appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
                    }
                }
                if (ctx.preFormattedText) {
                    // Block quote, already handled in paragraph style
                    PreviousRenderedInfo(nextShouldTrimBlank = true)
                } else {
                    nextPrevRenderInfo
                }
            }
            "s", "del" -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
            }
            "sub" -> withStyle(SpanStyle(fontSize = 0.83.em, baselineShift = BaselineShift.Subscript)) {
                appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
            }
            "sup" -> withStyle(SpanStyle(fontSize = 0.83.em, baselineShift = BaselineShift.Superscript)) {
                appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
            }
            "font", // font is deprecated in the spec but easy enough to support the same way as spans
            "span" -> {
                val attributes = SpanAttributes(
                    fgColor = el.attr("data-mx-color").tryParseHexColor() ?: el.attr("color").tryParseHexColor(),
                    bgColor = el.attr("data-mx-bg-color").tryParseHexColor(),
                    isSpoiler = el.hasAttr("data-mx-spoiler"),
                    revealId = length,
                )
                if (attributes.isSpoiler) {
                    resultMeta.expandableItems.add(attributes.revealId)
                }
                withAnnotation(ctx, MatrixBodyAnnotations.SPAN, Json.encodeToString(attributes)) { ctx ->
                    appendNodes(el.childNodes(), ctx, resultMeta) ?: PreviousRenderedInfo()
                }
            }

            // Block containers
            "p", "div" -> {
                if (previousRenderedInfo?.nextShouldTrimBlank == false) {
                    ensureNewlineSeparation("p1", null, resultMeta)
                }
                val start = length
                appendNodes(
                    el.childNodes(),
                    ctx,
                    resultMeta,
                    firstPreviousRenderedInfo = PreviousRenderedInfo(
                        nextShouldTrimBlank = true,
                        hasImplicitNewline = true,
                    )
                )
                val end = length
                if (lookahead.shouldTrimEncompassingWhitespace() || start == end) {
                    PreviousRenderedInfo()
                } else {
                    if (!lookahead.hasImplicitNewline()) {
                        appendNewline("p2", resultMeta)
                        if (normalName == "p" && lookahead.firstNotEmpty()?.normalName() == "p") {
                            appendNewline("p3", resultMeta)
                        }
                    }
                    PreviousRenderedInfo(nextShouldTrimBlank = true)
                }
            }
            "blockquote" -> {
                val blockDepth = ctx.indentedBlockDepth + 1
                val innerCtx = ctx.copy(
                    indentedBlockDepth = blockDepth,
                    indention = BlockIndention(MatrixBodyAnnotations.BLOCK_QUOTE, blockDepth),
                )
                withAnnotation(innerCtx, MatrixBodyAnnotations.BLOCK_QUOTE, blockDepth.toString()) { innerCtx ->
                    appendNodes(el.childNodes(), innerCtx, resultMeta) ?: PreviousRenderedInfo(nextShouldTrimBlank = true)
                }
                PreviousRenderedInfo(nextShouldTrimBlank = true, hasImplicitNewline = true)
            }
            "pre" -> {
                if (previousRenderedInfo?.nextShouldTrimBlank == false) {
                    ensureNewlineSeparation("pre1", null, resultMeta)
                }
                appendNodes(el.childNodes(), ctx.copy(preFormattedText = true), resultMeta) ?: PreviousRenderedInfo(nextShouldTrimBlank = true)
                if (lookahead.shouldTrimEncompassingWhitespace()) {
                    PreviousRenderedInfo()
                } else {
                    ensureNewlineSeparation("pre2", lookahead, resultMeta)
                    PreviousRenderedInfo(nextShouldTrimBlank = true)
                }
            }
            "br" -> {
                if (!lookahead.hasImplicitNewline()) {
                    appendNewline("br", resultMeta)
                } else if (previousRenderedInfo?.hasImplicitNewline == true) {
                    // Somehow two implicit newlines after each other with nothing in between
                    // cancel one of them out, unless we put *anything* in between?
                    // Note that if we added an actual newline here, we would get two out of that.
                    // Test case: (list, br, list) should have a visual separation between both
                    // lists (one empty newline, not two)
                    append(" ")
                }
                PreviousRenderedInfo(nextShouldTrimBlank = true)
            }
            "table" -> if (ctx.tableDepth >= MAX_TABLE_NESTING) {
                appendTracked(ctx.style.formatTableFallback(el.parseTableInfo(ctx)), resultMeta)
                PreviousRenderedInfo()
            } else {
                // No newline separation needed, since we should have a wrapping paragraph style
                val tableInfo = el.parseTableInfo(ctx)
                val fallback = ctx.style.formatTableFallback(tableInfo).ifEmpty { " " }
                val id = "${MatrixBodyAnnotations.INLINE_TABLE_PREFIX}${resultMeta.inlineTables.size}"
                withAnnotation(ctx, MatrixBodyAnnotations.TABLE, ctx.indentedBlockDepth.toString()) { _ ->
                    // Lead with a zero-width space: lines consisting only of an inline content
                    // placeholder do not get paragraph TextIndent applied and report zero line
                    // left/right positions (at least on desktop targets), breaking indention of
                    // tables in block quotes or lists, including their quote bar positioning
                    append("\u200B")
                    appendInlineContentTracked(id, fallback, resultMeta)
                }
                resultMeta.inlineTables[id] = tableInfo
                PreviousRenderedInfo(nextShouldTrimBlank = true, hasImplicitNewline = true)
            }

            // Horizontal divider line
            "hr" -> {
                ensureNewlineSeparation("hr1", null, resultMeta)
                withAnnotation(MatrixBodyAnnotations.HORIZONTAL_RULE, "") {
                    // Ensure we get a bounding box via non-breakable space
                    append("\u00A0")
                }
                if (!lookahead.hasImplicitNewline()) {
                    appendNewline("hr2", resultMeta)
                }
                PreviousRenderedInfo(nextShouldTrimBlank = true)
            }

            // Links
            "a" -> {
                val href = el.attr("href")
                // Handle matrix.to links specifically for user mentions and room / message links
                val matrixLink = MatrixPatterns.parseMatrixLink(href, isAutoLink = false)
                if (matrixLink == null) {
                    withAnnotation(ctx, MatrixBodyAnnotations.WEB_LINK, href) { ctx ->
                        appendNodes(
                            el.childNodes(),
                            ctx.copy(linkUrl = href),
                            resultMeta,
                            firstPreviousRenderedInfo = previousRenderedInfo,
                        ) ?: PreviousRenderedInfo()
                    }
                } else {
                    val (annotation, format) = when (matrixLink) {
                        is MatrixToLink.UserMention -> {
                            Pair(MatrixBodyAnnotations.USER_MENTION) { content: AnnotatedString ->
                                ctx.style.formatUserMention(matrixLink.userId, content)
                            }
                        }
                        is MatrixToLink.RoomLink -> {
                            Pair(MatrixBodyAnnotations.ROOM_LINK) { content: AnnotatedString ->
                                ctx.style.formatRoomLink(matrixLink.roomId, matrixLink.via, content)
                            }
                        }
                        is MatrixToLink.MessageLink -> {
                            Pair(MatrixBodyAnnotations.MESSAGE_LINK) { content: AnnotatedString ->
                                ctx.style.formatMessageLink(matrixLink.roomId, matrixLink.messageId, matrixLink.via, content)
                            }
                        }
                    }
                    withAnnotation(ctx, annotation, Json.encodeToString(matrixLink)) { ctx ->
                        var previousRenderedInfo = PreviousRenderedInfo()
                        val outerNewlineEnd = resultMeta.newlineEnd
                        resultMeta.newlineEnd = -1
                        val content = buildAnnotatedString {
                            previousRenderedInfo = appendNodes(el.childNodes(), ctx.copy(linkUrl = href), resultMeta) ?: previousRenderedInfo
                        }
                        resultMeta.newlineEnd = outerNewlineEnd
                        appendTracked(format(content), resultMeta)
                        previousRenderedInfo
                    }
                }
            }

            // Lists
            "ul" -> {
                // There's withBulletList too for unordered lists, but it is working unreliably with nested indention in combination with blockquotes,
                // and it cannot render numbers, so for simplicity only do one implementation of lists that does not use withBulletList.
                val bullet = ctx.style.listBulletForDepth(ctx.indentedBlockDepth)
                withAnnotation(ctx, MatrixBodyAnnotations.UNORDERED_LIST, ctx.indentedBlockDepth.toString()) { ctx ->
                    appendNodes(
                        el.childNodes(), ctx.copy(
                            unorderedListScope = UnorderedListScope(
                                bullet = bullet,
                            ),
                            orderedListScope = null,
                        ), resultMeta
                    ) ?: PreviousRenderedInfo(nextShouldTrimBlank = true)
                }
                PreviousRenderedInfo(nextShouldTrimBlank = true, hasImplicitNewline = true)
            }
            "ol" -> {
                withAnnotation(ctx, MatrixBodyAnnotations.ORDERED_LIST, ctx.indentedBlockDepth.toString()) { ctx ->
                    appendNodes(
                        el.childNodes(), ctx.copy(
                            orderedListScope = OrderedListScope(
                                nextNumber = el.getIntAttrOrNull("start") ?: 1,
                            ),
                            unorderedListScope = null
                        ), resultMeta
                    ) ?: PreviousRenderedInfo(nextShouldTrimBlank = true)
                }
                PreviousRenderedInfo(nextShouldTrimBlank = true, hasImplicitNewline = true)
            }
            "li" -> {
                val innerCtx = ctx.copy(indentedBlockDepth = ctx.indentedBlockDepth + 1)
                val (bullet, annotation) = if (ctx.orderedListScope != null) {
                    val number = el.getIntAttrOrNull("value")
                        ?: ctx.orderedListScope.nextNumber
                    ctx.orderedListScope.nextNumber = number + 1
                    Pair("${number}.\u00A0", MatrixBodyAnnotations.ORDERED_LIST_ITEM)
                } else if (ctx.unorderedListScope != null) {
                    // Omit the bullet if contents are just a nested list
                    val listTags = setOf("ul", "ol")
                    val wrapsNestedListOnly = el.children().any { it.normalName() in listTags } && el.childNodes().none { node ->
                        when (node) {
                            is TextNode -> node.text().isNotBlank()
                            is Element -> node.normalName() !in listTags && node.text().isNotBlank()
                            else -> false
                        }
                    }
                    if (!wrapsNestedListOnly) {
                        Pair(
                            ctx.unorderedListScope.bullet,
                            MatrixBodyAnnotations.UNORDERED_LIST_ITEM,
                        )
                    } else {
                        Pair("", null)
                    }
                } else {
                    Pair("", null)
                }
                if (annotation == null) {
                    // li outside of a list, sounds like broken HTML, just render contents
                    appendNodes(el.childNodes(), ctx, resultMeta)
                } else {
                    val attributes = ListItemAttributes(
                        depth = ctx.indentedBlockDepth,
                        bullet = bullet,
                    )
                    val itemCtx = if (attributes.depth > 0) {
                        innerCtx.copy(indention = BlockIndention(annotation, attributes.depth, bullet))
                    } else {
                        innerCtx
                    }
                    withAnnotation(itemCtx, annotation, Json.encodeToString(attributes)) { innerCtx ->
                        appendTracked(bullet, resultMeta)
                        appendNodes(el.childNodes(), innerCtx, resultMeta)
                            ?: PreviousRenderedInfo(nextShouldTrimBlank = true)
                    }
                }
            }

            // Inline images
            "img" -> {
                val uri = el.attr("src").takeIf(ctx.style.isValidInlineImageUri)
                if (uri == null) {
                    // Not a valid inline image
                    appendNodes(el.childNodes(), ctx, resultMeta)
                } else {
                    val title = el.attr("title").takeIf(String::isNotBlank)
                    val alt = el.attr("alt").takeIf(String::isNotBlank)
                    val id = "${MatrixBodyAnnotations.INLINE_IMAGE_PREFIX}$uri"
                    val inlineImageInfo = InlineImageInfo(
                        uri = uri,
                        isEmote = el.hasAttr("data-mx-emoticon"),
                        width = el.getIntAttrOrNull("width"),
                        height = el.getIntAttrOrNull("height"),
                        title = title,
                        alt = alt,
                    )
                    val start = length
                    // Actual inline content
                    appendInlineContentTracked(id, ctx.style.formatInlineImageFallback(inlineImageInfo), resultMeta)
                    resultMeta.inlineImages[id] = inlineImageInfo
                    // Allow easy lookup of all inline content via string annotations
                    addStringAnnotation(MatrixBodyAnnotations.INLINE_IMAGE, id, start, length)
                }
                PreviousRenderedInfo()
            }

            // Expandable details tags
            "details" -> {
                val childNodes = el.childNodes()
                val preSummary = childNodes.takeWhile { it.normalName() != "summary" }
                if (preSummary.size >= childNodes.size) {
                    // No summary found, do not treat as details tag
                    appendNodes(childNodes, ctx, resultMeta)
                } else {
                    val summary = childNodes[preSummary.size]
                    val postSummary = if (preSummary.size + 1 < childNodes.size) {
                        childNodes.subList(preSummary.size + 1, childNodes.size)
                    } else {
                        emptyList()
                    }
                    if (preSummary.isEmpty() && postSummary.isEmpty()) {
                        // Nothing to expand found, treat as normal content
                        appendNodes(childNodes, ctx, resultMeta, previousRenderedInfo)
                    } else {
                        val revealId = length
                        resultMeta.expandableItems.add(revealId)
                        val detailsAttributes = Json.encodeToString(DetailsAttributes(revealId, ctx.indention))
                        var innerPrevRenderInfo: PreviousRenderedInfo? = previousRenderedInfo
                        if (preSummary.isNotEmpty()) {
                            withAnnotation(ctx, MatrixBodyAnnotations.DETAILS_CONTENT, detailsAttributes) { ctx ->
                                innerPrevRenderInfo = appendNodes(preSummary, ctx, resultMeta, innerPrevRenderInfo)
                                innerPrevRenderInfo ?: PreviousRenderedInfo()
                            }
                        }
                        withAnnotation(ctx, MatrixBodyAnnotations.DETAILS_SUMMARY, detailsAttributes) { ctx ->
                            appendTracked(ctx.style.detailsSummaryIndicatorPlaceholder, resultMeta)
                            innerPrevRenderInfo = appendNodes(listOf(summary), ctx, resultMeta, innerPrevRenderInfo)
                            innerPrevRenderInfo ?: PreviousRenderedInfo()
                        }
                        // Details summary is commonly handled via paragraph style, so trim blanks
                        innerPrevRenderInfo = PreviousRenderedInfo(nextShouldTrimBlank = true)
                        if (postSummary.isNotEmpty()) {
                            withAnnotation(ctx, MatrixBodyAnnotations.DETAILS_CONTENT, detailsAttributes) { ctx ->
                                innerPrevRenderInfo = appendNodes(postSummary, ctx, resultMeta, innerPrevRenderInfo)
                                innerPrevRenderInfo ?: PreviousRenderedInfo()
                            }
                        }
                        // Details content is commonly handled via paragraph style, so trim blanks
                        PreviousRenderedInfo(nextShouldTrimBlank = true)
                    }
                }
            }

            // Legacy reply fallback, ignore.
            "mx-reply" -> previousRenderedInfo

            // Table structure is handled by <table> itself.
            "thead", "tbody", "tr", "th", "td" -> appendNodes(el.childNodes(), ctx, resultMeta)

            else -> {
                // Unknown tags are ignored but children are parsed to keep text
                appendNodes(el.childNodes(), ctx, resultMeta)
            }
        }
    }

    private fun Lookahead.firstNonBlank(): Node? = firstOrNull { it !is TextNode || !it.isBlank }

    private fun Lookahead.shouldTrimEncompassingWhitespace(): Boolean {
        return when (val it = firstNonBlank()) {
            is Element -> when (it.normalName()) {
                "b", "strong",
                "i", "em",
                "code",
                "s", "del",
                "sub", "sup",
                "font", "span",
                "br",
                "a",
                "p",
                "img" -> false
                else -> true
            }
            null -> true
            else -> false
        }
    }

    /**
     * If an item has an **implicit** newline, that usually means [MatrixBodyStyledFormatter]
     * will render it with a paragraph style (that implies a newline).
     * This does *not* include *explicit* newlines e.g. via <br> or <p> tags.
     */
    private fun Lookahead.hasImplicitNewline(): Boolean {
        return when (val it = firstNonBlank()) {
            is Element -> when (it.normalName()) {
                "ul",
                "ol",
                "blockquote",
                "table" -> true
                else -> false
            }
            else -> false
        }
    }

    // First item that is not a blank text, in order to look ahead to the next rendered item.
    private fun List<Node>.firstNotEmpty(): Node? {
        forEach {
            when (it) {
                is TextNode -> {
                    if (!it.isBlank) {
                        return it
                    }
                }
                is Element -> return it
            }
        }
        return null
    }

    // Append a newline if the builder does not already end with one and is not empty
    private fun Builder.ensureNewlineSeparation(debugStr: String, lookahead: Lookahead?, resultMeta: RenderResultMeta) {
        if (lookahead?.hasImplicitNewline() == true) {
            return
        }
        if (length > 0 && length != resultMeta.newlineEnd) appendNewline(debugStr, resultMeta)
    }

    private fun Builder.appendNewline(debugStr: String, resultMeta: RenderResultMeta) {
        if (newlineDbg) {
            append("[")
            append(debugStr)
            append("]")
        }
        appendTracked("\n", resultMeta)
    }

    private fun Builder.appendTracked(text: String, resultMeta: RenderResultMeta) {
        append(text)
        if (text.endsWith('\n')) resultMeta.newlineEnd = length
    }

    private fun Builder.appendInlineContentTracked(id: String, alternateText: String, resultMeta: RenderResultMeta) {
        appendInlineContent(id, alternateText)
        if (alternateText.endsWith('\n')) resultMeta.newlineEnd = length
    }

    private fun Builder.appendTracked(text: AnnotatedString, resultMeta: RenderResultMeta) {
        append(text)
        if (text.text.endsWith('\n')) resultMeta.newlineEnd = length
    }

    /**
     * Same as normal withAnnotation(), but with the annotation tracked in context.
     */
    private inline fun <R : Any> Builder.withAnnotation(
        ctx: RenderContext,
        tag: String,
        annotation: String,
        crossinline block: Builder.(RenderContext) -> R,
    ): R = withAnnotation(
        tag = tag,
        annotation = annotation,
    ) {
        block(ctx.copy(currentAnnotationTags = ctx.currentAnnotationTags + tag))
    }
}

private val SCROLLABLE_CODE_BLOCK_PARENT_TAGS = setOf(
    MatrixBodyAnnotations.BLOCK_CODE,
    MatrixBodyAnnotations.BLOCK_QUOTE,
    MatrixBodyAnnotations.UNORDERED_LIST,
    MatrixBodyAnnotations.UNORDERED_LIST_ITEM,
    MatrixBodyAnnotations.ORDERED_LIST,
    MatrixBodyAnnotations.ORDERED_LIST_ITEM,
    MatrixBodyAnnotations.DETAILS_CONTENT,
)

private fun Element.getIntAttrOrNull(attributeKey: String) = attr(attributeKey).takeIf(String::isNotEmpty)?.toIntOrNull()

private fun String.tryParseHexColor() = removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.or(0xff000000)?.toInt()

inline fun <R : Any> Builder.withStyleOrDirect(style: SpanStyle?, block: Builder.() -> R): R {
    return if (style == null) {
        block()
    } else {
        withStyle(style, block)
    }
}
