package com.beeper.android.messageformat.markdown

import com.beeper.android.messageformat.markdown.html.MatrixHtmlProviders
import com.beeper.android.messageformat.markdown.spoiler.PipeSplittingLexer
import com.beeper.android.messageformat.markdown.spoiler.SpoilerDelimiterParser
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.MarkdownFlavourDescriptor
import org.intellij.markdown.flavours.gfm.StrikeThroughDelimiterParser
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.lexer._GFMLexer
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.URI
import org.intellij.markdown.lexer.GeneratedLexer
import org.intellij.markdown.lexer.MarkdownLexer
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkerProcessorFactory
import org.intellij.markdown.parser.sequentialparsers.DelimiterParser
import org.intellij.markdown.parser.sequentialparsers.EmphasisLikeParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.impl.AutolinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.BacktickParser
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.impl.ImageParser
import org.intellij.markdown.parser.sequentialparsers.impl.InlineLinkParser

/** The CommonMark and GFM syntax of [features], rendered to the Matrix HTML subset. */
internal class MatrixMarkdownFlavour(
    val features: Set<MarkdownFeature>,
    val stripEscapeBackslashes: Boolean,
) : MarkdownFlavourDescriptor {

    override val markerProcessorFactory: MarkerProcessorFactory = MatrixMarkdownMarkerProcessor.Factory(features)

    override fun createInlinesLexer(): MarkdownLexer {
        val lexer: GeneratedLexer = _GFMLexer()
        return MarkdownLexer(if (MarkdownFeature.SPOILER in features) PipeSplittingLexer(lexer) else lexer)
    }

    /**
     * Where [text] after [previous] has bare links, up to the next whitespace or `<`. The lexer reads a bare link as
     * it is, and would also take in a backslash that escapes the punctuation after it.
     */
    fun bareLinkRanges(text: String, previous: Char?): List<IntRange> = buildList {
        val offset = if (previous == null) 0 else 1
        val lexer = createInlinesLexer()
        lexer.start(previous?.toString().orEmpty() + text)
        while (lexer.type != null) {
            if (lexer.type == GFMTokenTypes.GFM_AUTOLINK) {
                val start = lexer.tokenStart - offset
                val end = (lexer.tokenEnd - offset until text.length).firstOrNull { text[it].isWhitespace() || text[it] == '<' } ?: text.length
                if (start >= 0) add(start until end)
            }
            lexer.advance()
        }
    }

    override val sequentialParserManager: SequentialParserManager = object : SequentialParserManager() {
        override fun getParserSequence(): List<SequentialParser> = buildList {
            if (MarkdownFeature.AUTOLINK in features) {
                add(AutolinkParser(listOf(MarkdownTokenTypes.AUTOLINK, MarkdownTokenTypes.EMAIL_AUTOLINK)))
            }
            if (MarkdownFeature.INLINE_CODE in features) add(BacktickParser())
            if (MarkdownFeature.IMAGE in features) add(ImageParser())
            if (MarkdownFeature.INLINE_LINK in features) add(InlineLinkParser())
            val delimiterParsers = buildList<DelimiterParser> {
                if (MarkdownFeature.BOLD in features || MarkdownFeature.ITALIC in features) {
                    add(EmphStrongDelimiterParser())
                }
                if (MarkdownFeature.STRIKETHROUGH in features) add(StrikeThroughDelimiterParser())
                if (MarkdownFeature.SPOILER in features) add(SpoilerDelimiterParser())
            }
            if (delimiterParsers.isNotEmpty()) add(EmphasisLikeParser(*delimiterParsers.toTypedArray()))
        }
    }

    override fun createHtmlGeneratingProviders(linkMap: LinkMap, baseURI: URI?): Map<IElementType, GeneratingProvider> =
        MatrixHtmlProviders.create(features, stripEscapeBackslashes)
}
