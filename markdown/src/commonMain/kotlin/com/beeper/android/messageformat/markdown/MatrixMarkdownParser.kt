package com.beeper.android.messageformat.markdown

import androidx.compose.ui.text.buildAnnotatedString
import com.beeper.android.messageformat.InlineImageInfo
import com.beeper.android.messageformat.MatrixBodyAnnotations
import com.beeper.android.messageformat.MatrixBodyParseResult
import com.beeper.android.messageformat.MatrixBodyPreFormatStyle
import com.beeper.android.messageformat.MatrixToLink
import com.beeper.android.messageformat.markdown.html.HtmlToMarkdown
import com.beeper.android.messageformat.markdown.html.Markdown
import com.beeper.android.messageformat.markdown.html.MarkdownEscaper
import com.beeper.android.messageformat.markdown.html.MatrixHtmlProviders
import com.beeper.android.messageformat.markdown.html.MatrixInlineEntityTagRenderer
import com.beeper.android.messageformat.markdown.html.escapeHtml
import kotlinx.serialization.json.Json
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

/**
 * Parses the markdown of [features] into Matrix HTML or into formatting of the source text itself.
 * [MatrixInlineEntity]s in the text are never parsed as markdown.
 *
 * If [stripEscapeBackslashes] is set, an escape like `\*` becomes `*` in the HTML. It defaults to off
 * when [features] is empty: without markdown there is nothing to escape, so backslashes are kept as typed.
 */
class MatrixMarkdownParser(
    features: Set<MarkdownFeature>,
    private val preFormatStyle: MatrixBodyPreFormatStyle = MatrixBodyPreFormatStyle(),
    stripEscapeBackslashes: Boolean = features.isNotEmpty(),
) {

    private val flavour = MatrixMarkdownFlavour(features, stripEscapeBackslashes)
    private val parser = MarkdownParser(flavour, false, CancellationToken.NonCancellable)
    private val sourceAnnotator = MarkdownSourceAnnotator(features, preFormatStyle)

    internal fun parse(markdown: CharSequence): ASTNode = parser.buildMarkdownTreeFromString(markdown)

    fun toHtml(markdown: String, entities: List<MatrixInlineEntity> = emptyList()): String =
        toHtml(MatrixMarkdownContent(markdown, entities))

    fun toHtml(content: MatrixMarkdownContent): String {
        val markdown = content.text
        val valid = content.entities
        if (valid.isEmpty()) {
            return HtmlGenerator(markdown, parse(markdown), flavour).generateHtml().unwrapSingleParagraph()
        }
        val masking = EntityMasking.mask(markdown, valid) ?: return escapeHtml(sentBody(markdown, valid))
        val providers = MatrixHtmlProviders.create(flavour.features, flavour.stripEscapeBackslashes) { html ->
            masking.unmask(html) { entity -> escapeHtml(entity.sentText(markdown.substring(entity.start, entity.end))) }
        }
        return HtmlGenerator(masking.text, parse(masking.text), providers)
            .generateHtml(MatrixInlineEntityTagRenderer(markdown, masking))
            .unwrapSingleParagraph()
    }

    /**
     * Converts [html] into composer content: markdown using this parser's features, with user mentions and inline
     * images as entities. Formatting the markdown can't express is dropped, but its text is kept.
     *
     * If [allowRoomMention] is true, each `@room` outside of code becomes a room mention entity, showing the text of
     * `formatRoomMention` of this parser's preFormatStyle, the same as [com.beeper.android.messageformat.MatrixHtmlParser.parseHtml] does.
     */
    fun fromHtml(html: String, allowRoomMention: Boolean = false): MatrixMarkdownContent =
        HtmlToMarkdown(flavour, preFormatStyle, allowRoomMention).convert(html)

    /**
     * Converts the plain [text] of a message without HTML into composer content: the text as it is. If
     * [allowRoomMention], each occurrence of the text that [fromHtml] shows for a room mention becomes a room mention.
     */
    fun fromPlainText(text: String, allowRoomMention: Boolean = false): MatrixMarkdownContent {
        if (!allowRoomMention) return MatrixMarkdownContent(text)
        val entities = Regex.escape(preFormatStyle.formatRoomMention()).toRegex().findAll(text)
            .map { MatrixInlineEntity.RoomMention(it.range.first, it.range.last + 1) }
            .toList()
        return MatrixMarkdownContent(text, entities)
    }

    /**
     * [content] as pasted into a composer. [resolveEntity] decides what each entity becomes, and an entity it returns
     * null for pastes as its text, escaped so it doesn't read as markdown. Room mentions that [allowRoomMention] forbids
     * or that don't show as [fromHtml] shows one, and inline images whose URI this parser's preFormatStyle rejects,
     * paste as their text without reaching [resolveEntity].
     */
    fun resolvePasted(
        content: MatrixMarkdownContent,
        allowRoomMention: Boolean,
        resolveEntity: (PastedEntity) -> PastedEntity? = { it },
    ): MatrixMarkdownContent {
        val result = Markdown()
        var copied = 0
        for (entity in content.entities) {
            val before = content.text.substring(copied, entity.start)
            result.appendSyntax(before)
            copied = entity.end
            val visible = content.text.substring(entity.start, entity.end)
            val valid = when (entity) {
                is MatrixInlineEntity.UserMention -> true
                is MatrixInlineEntity.RoomMention -> allowRoomMention && visible == preFormatStyle.formatRoomMention()
                is MatrixInlineEntity.InlineImage -> preFormatStyle.isValidInlineImageUri(entity.image.uri)
            }
            val resolved = PastedEntity(entity, visible).takeIf { valid }?.let(resolveEntity)
            if (resolved == null) {
                // A backslash before the entity was literal, but would escape the text that replaces it
                val backslashes = before.takeLastWhile { it == '\\' }.length
                if (flavour.features.isNotEmpty() && backslashes % 2 == 1) result.appendSyntax("\\")
                result.appendText(visible)
            } else {
                result.appendEntity(resolved.text) { start, end -> resolved.entity.moved(start, end) }
            }
        }
        result.appendSyntax(content.text.substring(copied))
        return result.escaped(MarkdownEscaper(flavour.features, bareLinkRanges = flavour::bareLinkRanges)).toContent()
    }

    fun toDraft(markdown: String, entities: List<MatrixInlineEntity> = emptyList()): MatrixFormattedMessageDraft =
        toDraft(MatrixMarkdownContent(markdown, entities))

    fun toDraft(content: MatrixMarkdownContent): MatrixFormattedMessageDraft {
        val valid = content.entities
        val html = toHtml(content)
        val body = sentBody(content.text, valid)
        return MatrixFormattedMessageDraft(
            body = body,
            formattedBody = html.takeIf { it != escapeHtml(body) },
            mentionedUserIds = valid.filterIsInstance<MatrixInlineEntity.UserMention>().map { it.userId }.distinct(),
            mentionsRoom = valid.any { it is MatrixInlineEntity.RoomMention },
        )
    }

    /** Formats the markdown source itself, keeping every character in place. */
    fun annotateSource(markdown: String, entities: List<MatrixInlineEntity> = emptyList()): MatrixBodyParseResult =
        annotateSource(MatrixMarkdownContent(markdown, entities))

    fun annotateSource(content: MatrixMarkdownContent): MatrixBodyParseResult {
        val markdown = content.text
        val valid = content.entities
        if (valid.isEmpty()) return sourceAnnotator.annotate(markdown, parse(markdown))
        // Without placeholders left, entity text is parsed as markdown like the rest
        val masked = EntityMasking.mask(markdown, valid)?.text ?: markdown
        val result = sourceAnnotator.annotate(markdown, parse(masked), parsed = masked, entities = valid)
        val inlineImages = mutableMapOf<String, InlineImageInfo>()
        val text = buildAnnotatedString {
            append(result.text)
            valid.forEachIndexed { index, entity ->
                when (entity) {
                    is MatrixInlineEntity.UserMention -> {
                        val link: MatrixToLink = entity.toMatrixToLink()
                        val json = Json.encodeToString(link)
                        addStringAnnotation(MatrixBodyAnnotations.USER_MENTION, json, entity.start, entity.end)
                    }
                    is MatrixInlineEntity.RoomMention ->
                        addStringAnnotation(MatrixBodyAnnotations.ROOM_MENTION, "", entity.start, entity.end)
                    is MatrixInlineEntity.InlineImage -> {
                        val id = "${MatrixBodyAnnotations.INLINE_IMAGE_PREFIX}$index"
                        inlineImages[id] = entity.image
                        addStringAnnotation(MatrixBodyAnnotations.INLINE_IMAGE, id, entity.start, entity.end)
                    }
                }
            }
        }
        return result.copy(text = text, inlineImages = inlineImages)
    }

    /** [markdown] with each of [entities], in text order, replaced by its [MatrixInlineEntity.sentText]. */
    private fun sentBody(markdown: String, entities: List<MatrixInlineEntity>): String {
        val body = StringBuilder(markdown)
        for (entity in entities.asReversed()) {
            body.replace(entity.start, entity.end, entity.sentText(markdown.substring(entity.start, entity.end)))
        }
        return body.toString()
    }

    private fun String.unwrapSingleParagraph(): String {
        if (!startsWith(PARAGRAPH_START) || !endsWith(PARAGRAPH_END)) return this
        val body = substring(PARAGRAPH_START.length, length - PARAGRAPH_END.length)
        return if (body.contains(PARAGRAPH_START)) this else body
    }

    private companion object {
        const val PARAGRAPH_START = "<p>"
        const val PARAGRAPH_END = "</p>"
    }
}
