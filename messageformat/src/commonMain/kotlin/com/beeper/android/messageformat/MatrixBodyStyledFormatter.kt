package com.beeper.android.messageformat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.StringAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import co.touchlab.kermit.Logger
import com.beeper.android.messageformat.markdown.MarkdownFeature
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.plus

/**
 * Prepare an [androidx.compose.ui.text.AnnotatedString] output by [MatrixHtmlParser]
 * for final rendering, taking into account theme, style, screen density, and state (for spoilers and details tags).
 */
abstract class MatrixBodyStyledFormatter {
    private val log = Logger.withTag("MatrixBodyFormatter")

    abstract fun formatHeading(tag: String, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatSpan(attributes: SpanAttributes, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatInlineCode(context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatCodeBlock(context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatBlockQuote(depth: Int, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatRoomMention(context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatUserMention(mention: MatrixToLink.UserMention, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatRoomLink(roomLink: MatrixToLink.RoomLink, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatMessageLink(messageLink: MatrixToLink.MessageLink, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatWebLink(href: String, context: FormatContext): List<AnnotatedString.Annotation>?
    open fun formatMailAddress(address: String, context: FormatContext): List<AnnotatedString.Annotation>? = formatWebLink("mailto:$address", context)
    abstract fun formatUnorderedListItem(attributes: ListItemAttributes, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatOrderedListItem(attributes: ListItemAttributes, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatTable(depth: Int, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun tableIndention(depth: Int): TextUnit
    abstract fun formatDetailsSummary(revealId: Int, context: FormatContext): List<AnnotatedString.Annotation>?
    abstract fun formatDetailsContent(revealId: Int, context: FormatContext): List<AnnotatedString.Annotation>?
    /**
     * Styles the markup characters of a formatting syntax when the source is shown unrendered, e.g. markdown delimiters in a composer.
     * [feature] is the syntax the characters belong to.
     */
    open fun formatSyntaxMarker(feature: MarkdownFeature, context: FormatContext): List<AnnotatedString.Annotation>? = null
    /** Styles the text standing in for an inline image where images cannot be shown, e.g. a custom emote shortcode in a composer. */
    open fun formatInlineImageText(image: InlineImageInfo, context: FormatContext): List<AnnotatedString.Annotation>? = null

    data class FormatContext(
        val input: MatrixBodyParseResult,
        val state: MatrixFormatInteractionState,
        val start: Int,
        val end: Int,
    )

    open fun mapAnnotation(
        range: AnnotatedString.Range<out AnnotatedString.Annotation>,
        context: FormatContext,
    ): List<AnnotatedString.Range<out AnnotatedString.Annotation>> {
        val annotation = range.item
        fun List<AnnotatedString.Annotation>.toRanges() = map {
            AnnotatedString.Range(
                item = it,
                start = range.start,
                end = range.end,
            )
        }
        return if (annotation is StringAnnotation) {
            when (range.tag) {
                MatrixBodyAnnotations.HEADING -> {
                    formatHeading(annotation.value, context)
                }
                MatrixBodyAnnotations.ROOM_MENTION -> formatRoomMention(context)
                MatrixBodyAnnotations.USER_MENTION -> {
                    try {
                        val link = Json.decodeFromString<MatrixToLink>(annotation.value) as MatrixToLink.UserMention
                        formatUserMention(link, context)
                    } catch (e: Exception) {
                        log.e("User mention data parsing error", e)
                        null
                    }
                }
                MatrixBodyAnnotations.ROOM_LINK -> {
                    try {
                        val link = Json.decodeFromString<MatrixToLink>(annotation.value) as MatrixToLink.RoomLink
                        formatRoomLink(link, context)
                    } catch (e: Exception) {
                        log.e("Room link data parsing error", e)
                        null
                    }
                }
                MatrixBodyAnnotations.MESSAGE_LINK -> {
                    try {
                        val link = Json.decodeFromString<MatrixToLink>(annotation.value) as MatrixToLink.MessageLink
                        formatMessageLink(link, context)
                    } catch (e: Exception) {
                        log.e("Message link data parsing error", e)
                        null
                    }
                }
                MatrixBodyAnnotations.WEB_LINK -> formatWebLink(annotation.value, context)
                MatrixBodyAnnotations.MAIL_ADDRESS -> formatMailAddress(annotation.value, context)
                MatrixBodyAnnotations.BLOCK_QUOTE -> {
                    val depth = annotation.value.toIntOrNull()
                    if (depth == null) {
                        log.e("Block quote data parsing error, is not an int depth: ${annotation.value}")
                        null
                    } else {
                        formatBlockQuote(depth, context)
                    }
                }
                MatrixBodyAnnotations.INLINE_CODE -> formatInlineCode(context)
                MatrixBodyAnnotations.BLOCK_CODE -> formatCodeBlock(context)
                MatrixBodyAnnotations.SPAN -> {
                    val attributes = try {
                        Json.decodeFromString<SpanAttributes>(annotation.value)
                    } catch (e: Exception) {
                        log.e("Span data parsing error", e)
                        return listOf(range)
                    }
                    formatSpan(attributes, context)
                }

                MatrixBodyAnnotations.UNORDERED_LIST_ITEM,
                MatrixBodyAnnotations.ORDERED_LIST_ITEM -> {
                    val attributes = try {
                        Json.decodeFromString<ListItemAttributes>(annotation.value)
                    } catch (e: Exception) {
                        log.e("List item data parsing error", e)
                        null
                    }
                    attributes?.let {
                        if (range.tag == MatrixBodyAnnotations.ORDERED_LIST_ITEM) {
                            formatOrderedListItem(it, context)
                        } else {
                            formatUnorderedListItem(it, context)
                        }
                    }
                }
                MatrixBodyAnnotations.TABLE -> {
                    val depth = annotation.value.toIntOrNull()
                    if (depth == null) {
                        log.e("Table data parsing error, is not an int depth: ${annotation.value}")
                        null
                    } else {
                        formatTable(depth, context)
                    }
                }

                MatrixBodyAnnotations.DETAILS_SUMMARY -> {
                    val revealId = annotation.value.toIntOrNull()
                    if (revealId == null) {
                        log.e("Details summary item data parsing error, is not an int ID: ${annotation.value}")
                        null
                    } else {
                        formatDetailsSummary(revealId, context)
                    }
                }
                MatrixBodyAnnotations.DETAILS_CONTENT -> {
                    val revealId = annotation.value.toIntOrNull()
                    if (revealId == null) {
                        log.e("Details content item data parsing error, is not an int ID: ${annotation.value}")
                        null
                    } else {
                        formatDetailsContent(revealId, context)
                    }
                }
                MatrixBodyAnnotations.SYNTAX_MARKER -> {
                    val feature = MarkdownFeature.entries.firstOrNull { it.name == annotation.value }
                    if (feature == null) {
                        log.e("Syntax marker parsing error, unknown feature: ${annotation.value}")
                        null
                    } else {
                        formatSyntaxMarker(feature, context)
                    }
                }
                MatrixBodyAnnotations.INLINE_IMAGE -> context.input.inlineImages[annotation.value]?.let { formatInlineImageText(it, context) }

                else -> {
                    // Not ours or not necessary to process
                    null
                }
            }?.toRanges() ?: emptyList()
        } else {
            // Not ours
            emptyList()
        }
    }

    fun applyStyle(
        input: MatrixBodyParseResult,
        state: MatrixFormatInteractionState,
    ): AnnotatedString {
        val ts = System.currentTimeMillis()
        return input.text.flatMapAnnotations {
            val context = FormatContext(
                input = input,
                state = state,
                start = it.start,
                end = it.end,
            )
            val mapped = mapAnnotation(it, context)
            // Ensure we do not remove the original annotation, so we can do further post processing on it (for drawing behind spans)
            if (it in mapped) {
                mapped
            } else {
                mapped + it
            }
        }.also {
            if (VERBOSE_DBG) {
                val now = System.currentTimeMillis()
                log.v("Processed in ${now - ts} ms; len=${input.text.length}->${it.length}")
            }
        }
    }
}

/**
 * Implementation of [MatrixBodyStyledFormatter] with some sensible defaults based on provided measure information.
 */
open class DefaultMatrixBodyStyledFormatter(
    private val density: Density,
    private val textMeasurer: TextMeasurer,
    private val textStyle: TextStyle,
    private val blockIndention: TextUnit = 16.sp,
    private val listBulletForDepth: (depth: Int) -> String = { DEFAULT_UNORDERED_BULLET_STRING },
    private val urlStyle: TextLinkStyles? = TextLinkStyles(style = SpanStyle(color = Color.Blue, textDecoration = TextDecoration.Underline)),
    private val clickToRevealStyle: TextLinkStyles? = TextLinkStyles(),
    private val handleWebLinkClick: (String) -> Unit,
) : MatrixBodyStyledFormatter() {

    private val log = Logger.withTag("MatrixBodyDefaultFormat")

    init {
        if (!blockIndention.isSp) {
            throw IllegalArgumentException("DefaultMatrixHtmlAnnotatedStringFormatter: Indention must be in SP")
        }
    }

    private val cachedBulletSizes = ConcurrentHashMap<String, TextUnit>()

    /**
     * Get the [ParagraphStyle] applicable for block quotes for a provided [depth].
     */
    open fun blockQuoteParagraphStyle(depth: Int): ParagraphStyle {
        val indent = blockIndention * depth
        return ParagraphStyle(
            textIndent = TextIndent(firstLine = indent, restLine = indent)
        )
    }

    /**
     * Get the [ParagraphStyle] applicable for list items for a provided [depth] and [bulletWidth].
     */
    open fun listItemParagraphStyle(
        depth: Int,
        bulletWidth: TextUnit,
    ): ParagraphStyle {
        val baseDepth = blockIndention * depth
        return ParagraphStyle(
            textIndent = TextIndent(
                firstLine = baseDepth,
                restLine = (baseDepth.value + bulletWidth.value).sp,
            )
        )
    }

    /**
     * Look up indention depth for [baseParagraphStyle].
     */
    open fun paragraphIndentionDepthFor(tag: String, value: String): Int {
        return when (tag) {
            MatrixBodyAnnotations.UNORDERED_LIST_ITEM,
            MatrixBodyAnnotations.ORDERED_LIST_ITEM -> {
                runCatching { Json.decodeFromString<ListItemAttributes>(value) }.getOrNull()?.depth ?: 0
            }
            MatrixBodyAnnotations.BLOCK_QUOTE,
            MatrixBodyAnnotations.TABLE -> value.toIntOrNull() ?: 0
            else -> 0
        }
    }

    /**
     * Look up paragraph styles for given depth for [baseParagraphStyle].
     */
    open fun baseParagraphStyleFor(tag: String, depth: Int, bullet: String? = null): ParagraphStyle {
        return when (tag) {
            MatrixBodyAnnotations.ORDERED_LIST_ITEM,
            MatrixBodyAnnotations.UNORDERED_LIST_ITEM -> {
                listItemParagraphStyle(depth, bulletWidth(depth, bullet))
            }
            else -> blockQuoteParagraphStyle(depth)
        }
    }

    open fun bulletWidth(depth: Int, bullet: String? = null): TextUnit {
        return measureBulletWidth(bullet ?: listBulletForDepth(depth))
    }

    protected fun measureBulletWidth(bullet: String): TextUnit {
        return cachedBulletSizes.getOrPut(bullet) {
            density.run {
                textMeasurer.measure(bullet, textStyle).size.width.toSp()
            }
        }
    }

    /**
     * When handling link clicks, these are invoked based on the smallest annotation, but in case
     * of clickable spoiler tags, we must intercept this, such that clicking a link hidden in a
     * spoiler still reveals the spoiler, rather than clicking it without the user even seeing it.
     *
     * @return true if the link was consumed, false if not and downstream implementations should
     *  continue with their link click logic.
     */
    open fun interceptLinkClicks(context: FormatContext, ownRevealId: Int? = null): Boolean {
        val encompassingSpans = context.input.text.getStringAnnotations(
            MatrixBodyAnnotations.SPAN,
            context.start,
            context.end,
        ).filter {
            // Not partial spoilers, only fully encompassing ones are interesting here
            it.start <= context.start && it.end >= context.end
        }
        val conflictingSpoilers = encompassingSpans.mapNotNull {
            val attributes = try {
                Json.decodeFromString<SpanAttributes>(it.item)
            } catch (e: Exception) {
                log.e("Span data parsing error", e)
                return@mapNotNull null
            }
            if (ownRevealId == attributes.revealId) {
                // We only want to check *encompassing* spans, not the span itself recursively
                return@mapNotNull null
            }
            // Only allow links within spoilers, if the spoiler has already been revealed
            if (attributes.isSpoiler && attributes.revealId !in context.state.expandedItems.value) {
                Pair(it, attributes)
            } else {
                null
            }
        }
        return if (conflictingSpoilers.isEmpty()) {
            false
        } else {
            val spoilerToTrigger = conflictingSpoilers.maxBy { it.first.end - it.first.start }
            context.state.expandedItems.value += spoilerToTrigger.second.revealId
            true
        }
    }

    /**
     * When nesting paragraphs within paragraphs, by default we do not inherit the parent style,
     * but rather overwrite it. So in order to respect block indention, we need to lookup the
     * current parent's paragraph style.
     */
    open fun baseParagraphStyle(context: FormatContext): ParagraphStyle {
        val annotations =
            context.input.text.getStringAnnotations(context.start, context.end).mapNotNull {
                val attributes = when (it.tag) {
                    MatrixBodyAnnotations.ORDERED_LIST_ITEM,
                    MatrixBodyAnnotations.UNORDERED_LIST_ITEM -> {
                        runCatching { Json.decodeFromString<ListItemAttributes>(it.item) }
                            .getOrNull() ?: return@mapNotNull null
                    }
                    else -> null
                }
                val depth = attributes?.depth ?: paragraphIndentionDepthFor(it.tag, it.item)
                if (depth > 0) {
                    Triple(it.tag, depth, attributes?.bullet)
                } else {
                    null
                }
            }
        if (annotations.isEmpty()) {
            return ParagraphStyle()
        }
        val (tag, depth, bullet) = annotations.maxBy { it.second }
        return baseParagraphStyleFor(tag, depth, bullet)
    }

    open fun formatHeadingScaled(
        scale: Float,
        context: FormatContext,
    ) = listOf(
        baseParagraphStyle(context).let {
            if (textStyle.lineHeight.isSpecified) {
                it.copy(lineHeight = textStyle.lineHeight * scale)
            } else {
                it
            }
        },
        SpanStyle(
            fontWeight = FontWeight.Bold,
            fontSize = textStyle.fontSize * scale,
            //textDecoration = TextDecoration.Underline,
        ),
    )

    override fun formatHeading(tag: String, context: FormatContext): List<AnnotatedString.Annotation>? {
        return when (tag) {
            // Font sizes relative to regular text size matching https://www.w3schools.com/tags/tag_hn.asp
            "h1" -> formatHeadingScaled(2f, context)
            "h2" -> formatHeadingScaled(1.5f, context)
            "h3" -> formatHeadingScaled(1.17f, context)
            "h4" -> formatHeadingScaled(1f, context)
            "h5" -> formatHeadingScaled(0.83f, context)
            "h6" -> formatHeadingScaled(0.67f, context)
            // Hu, I don't know that one, keep it unchanged
            else -> null
        }
    }

    open fun clickToRevealAnnotation(
        context: FormatContext,
        revealId: Int
    ) = LinkAnnotation.Clickable(MatrixBodyAnnotations.CLICK_TO_REVEAL, clickToRevealStyle) {
        if (interceptLinkClicks(context, revealId)) {
            return@Clickable
        }
        if (revealId in context.state.expandedItems.value) {
            context.state.expandedItems.value -= revealId
        } else {
            context.state.expandedItems.value += revealId
        }
    }

    override fun formatSpan(attributes: SpanAttributes, context: FormatContext): List<AnnotatedString.Annotation> {
        return listOfNotNull(
            attributes.fgColor?.let { SpanStyle(color = Color(it)) },
            if (attributes.isSpoiler) {
                clickToRevealAnnotation(context, attributes.revealId)
            } else {
                null
            }
        )
    }

    open fun getCodeSpanStyle() = SpanStyle(
        fontFamily = FontFamily.Monospace,
        color = Color.White,
    )

    override fun formatInlineCode(context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(getCodeSpanStyle())
    }

    override fun formatCodeBlock(context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(getCodeSpanStyle())
    }

    override fun formatBlockQuote(depth: Int, context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(blockQuoteParagraphStyle(depth))
    }

    override fun formatRoomMention(context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(
            SpanStyle(color = Color.Red, fontWeight = FontWeight.Bold)
        )
    }

    override fun formatUserMention(mention: MatrixToLink.UserMention, context: FormatContext): List<AnnotatedString.Annotation>? {
        return if (mention.isAutoLink) {
            formatWebLink(mention.rawUrl, context)
        } else {
            listOf(
                SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)
            )
        }
    }

    override fun formatRoomLink(roomLink: MatrixToLink.RoomLink, context: FormatContext): List<AnnotatedString.Annotation>? {
        // Best overridden downstream to follow room links
        return formatWebLink(roomLink.rawUrl, context)
    }

    override fun formatMessageLink(messageLink: MatrixToLink.MessageLink, context: FormatContext): List<AnnotatedString.Annotation>? {
        // Best overridden downstream to follow message links
        return formatWebLink(messageLink.rawUrl, context)
    }

    override fun formatWebLink(href: String, context: FormatContext): List<AnnotatedString.Annotation>? {
        val url = webLinkUrl(href)
        return listOf(
            LinkAnnotation.Url(url, urlStyle) {
                if (interceptLinkClicks(context)) {
                    return@Url
                }
                try {
                    handleWebLinkClick(url)
                } catch (e: Exception) {
                    log.w("Failed to open link", e)
                }
            },
        )
    }

    override fun formatUnorderedListItem(attributes: ListItemAttributes, context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(listItemParagraphStyle(attributes.depth, bulletWidth(attributes.depth, attributes.bullet)))
    }

    override fun formatOrderedListItem(attributes: ListItemAttributes, context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(listItemParagraphStyle(attributes.depth, bulletWidth(attributes.depth, attributes.bullet)))
    }

    override fun formatTable(depth: Int, context: FormatContext): List<AnnotatedString.Annotation>? {
        return listOf(blockQuoteParagraphStyle(depth))
    }

    override fun tableIndention(depth: Int): TextUnit {
        return blockQuoteParagraphStyle(depth).textIndent?.firstLine ?: 0.sp
    }

    override fun formatDetailsSummary(
        revealId: Int,
        context: FormatContext,
    ): List<AnnotatedString.Annotation>? {
        return listOf(
            baseParagraphStyle(context),
            clickToRevealAnnotation(context, revealId)
        )
    }

    override fun formatDetailsContent(
        revealId: Int,
        context: FormatContext,
    ): List<AnnotatedString.Annotation>? {
        return listOf(
            baseParagraphStyle(context),
        )
    }
}

private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

// A dotted host with a port, like example.com:8080/path, looks like a scheme but isn't one
private val HOST_WITH_PORT_REGEX = Regex("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+:[0-9]+([/?#]|$)")

internal fun webLinkUrl(href: String): String {
    val hasScheme = SCHEME_REGEX.containsMatchIn(href) && !HOST_WITH_PORT_REGEX.containsMatchIn(href)
    return if (hasScheme) href else "http://$href"
}
