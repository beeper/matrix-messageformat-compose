package com.beeper.android.messageformat.composer

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import co.touchlab.kermit.Logger
import com.beeper.android.messageformat.MatrixBodyParseResult
import com.beeper.android.messageformat.MatrixBodyStyledFormatter
import com.beeper.android.messageformat.MatrixFormatInteractionState
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import com.beeper.android.messageformat.markdown.MatrixMarkdownParser

/**
 * U+2007 FIGURE SPACE placeholder for inline images, to work around lack of real inline content
 * in text fields.
 */
internal const val IMAGE_PLACEHOLDER = ' '

/** An inline image the field shows over one [IMAGE_PLACEHOLDER] in [style]. */
internal data class ComposerImage(val entity: MatrixInlineEntity.InlineImage, val style: SpanStyle) {
    val range: TextRange get() = TextRange(entity.start, entity.end)
}

/**
 * Everything the field shows for [content]. [spanStyles] and [images] use the offsets of the content's text,
 * which [toDisplayOffset] maps to [displayText].
 */
internal class ComposerRender(
    val content: MatrixMarkdownContent,
    val images: List<ComposerImage>,
    val spanStyles: List<AnnotatedString.Range<SpanStyle>>,
    parseResult: MatrixBodyParseResult,
    val interactionState: MatrixFormatInteractionState,
) {
    private val offsets = TransformedOffsets(images.map { it.range })

    /** The text as the field lays it out, with the annotations that backgrounds are drawn from. */
    val displayText: AnnotatedString = offsets.transform(parseResult.text)

    fun toDisplayOffset(offset: Int): Int = offsets.toTransformed(offset)

    /** Whether [layout] can be this render's, so that display offsets are safe to look up in it. */
    fun fits(layout: TextLayoutResult): Boolean = layout.layoutInput.text.length == displayText.length
}

/**
 * Renders composer content: its markdown formatting as span styles from [formatter], and as images the
 * inline images that [imageStyle] has a placeholder style for.
 * The last render is kept, because the output transformation, the background drawing and the image layout
 * each ask for the render of the same content.
 */
internal class ComposerRenderer(
    private val parser: MatrixMarkdownParser,
    private val formatter: MatrixBodyStyledFormatter,
    private val imageStyle: (MatrixInlineEntity.InlineImage) -> SpanStyle?,
) {
    private val log = Logger.withTag("ComposerRenderer")
    private var last: ComposerRender? = null

    fun render(content: MatrixMarkdownContent): ComposerRender {
        val images = content.entities.mapNotNull { entity ->
            (entity as? MatrixInlineEntity.InlineImage)?.let { image ->
                imageStyle(image)?.let { ComposerImage(image, it) }
            }
        }
        last?.takeIf { it.content == content && it.images == images }?.let { return it }
        // A parser failure must not break typing
        val parseResult = runCatching { parser.annotateSource(content) }.getOrElse {
            log.e("Formatting failed, showing plain text", it)
            MatrixBodyParseResult(content.text)
        }
        // Spoilers are never hidden while typing
        val interactionState =
            MatrixFormatInteractionState(parseResult.expandableItems, mutableStateOf(parseResult.expandableItems))
        val styled = formatter.applyStyle(parseResult, interactionState)
        // Links are not clickable while typing, only styled
        val linkStyles = styled.getLinkAnnotations(0, styled.length).mapNotNull { link ->
            link.item.linkStyles?.style?.let { AnnotatedString.Range(it, link.start, link.end) }
        }
        // Paragraph styles would split lines into separate paragraphs
        val spanStyles = styled.spanStyles + linkStyles
        return ComposerRender(content, images, spanStyles, parseResult, interactionState).also { last = it }
    }
}

/** Sizes one [IMAGE_PLACEHOLDER] to [size]. */
internal fun imagePlaceholderStyle(
    size: MatrixComposerImageSize,
    textStyle: TextStyle,
    textMeasurer: TextMeasurer,
    density: Density,
): SpanStyle {
    val baseFontSize = textStyle.fontSize.takeIf { it.isSpecified } ?: DEFAULT_FONT_SIZE
    val height = size.height.resolve(baseFontSize)
    val width = size.width.resolve(baseFontSize)
    val glyphStyle = textStyle.copy(fontSize = height, letterSpacing = 0.sp, textGeometricTransform = null)
    val advance = textMeasurer.measure(IMAGE_PLACEHOLDER.toString(), glyphStyle).getBoundingBox(0).width
    val widthPx = density.run { width.toPx() }
    return SpanStyle(fontSize = height).merge(glyphWidthStyle(advance, widthPx, textStyle, density))
}

private fun TextUnit.resolve(fontSize: TextUnit): TextUnit = if (isEm) fontSize * value else this

private val DEFAULT_FONT_SIZE = 16.sp

private val LinkAnnotation.linkStyles
    get() = when (this) {
        is LinkAnnotation.Url -> styles
        is LinkAnnotation.Clickable -> styles
        else -> null
    }

/** A span style that makes one glyph of [naturalWidthPx] in [textStyle] [targetWidthPx] wide. */
internal expect fun glyphWidthStyle(
    naturalWidthPx: Float,
    targetWidthPx: Float,
    textStyle: TextStyle,
    density: Density,
): SpanStyle
