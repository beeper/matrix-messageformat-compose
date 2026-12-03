package com.beeper.android.messageformat.markdown

import org.intellij.markdown.parser.LookaheadText
import org.intellij.markdown.parser.constraints.CommonMarkdownConstraints

/** CommonMark block constraints without `+` list markers, gated on the [MarkdownFeature]s for lists and quotes. */
internal class MatrixMarkdownConstraints private constructor(
    private val features: Set<MarkdownFeature>,
    private val root: MatrixMarkdownConstraints?,
    private val indents: IntArray,
    types: CharArray,
    isExplicit: BooleanArray,
    charsEaten: Int,
) : CommonMarkdownConstraints(indents, types, isExplicit, charsEaten) {

    constructor(features: Set<MarkdownFeature>) : this(features, null, IntArray(0), CharArray(0), BooleanArray(0), 0)

    override val base: CommonMarkdownConstraints
        get() = root ?: this

    /** Equal for constraints that [applyToNextLine] continues the same way. */
    val continuationKey: Any
        get() = listOf(indents.asList(), types.asList(), isExplicit.asList())

    override fun createNewConstraints(
        indents: IntArray,
        types: CharArray,
        isExplicit: BooleanArray,
        charsEaten: Int,
    ): CommonMarkdownConstraints =
        MatrixMarkdownConstraints(features, root ?: this, indents, types, isExplicit, charsEaten)

    override fun fetchListMarker(pos: LookaheadText.Position): ListMarkerInfo? = when (pos.char) {
        '*', '-' -> if (MarkdownFeature.UNORDERED_LIST in features) ListMarkerInfo(1, pos.char, 1) else null
        in '0'..'9' -> if (MarkdownFeature.ORDERED_LIST in features) super.fetchListMarker(pos) else null
        else -> null
    }

    override fun addModifierIfNeeded(
        pos: LookaheadText.Position?,
        interruptsParagraph: Boolean,
    ): CommonMarkdownConstraints? {
        if (types.size >= MAX_NESTING_DEPTH) return null
        val result = super.addModifierIfNeeded(pos, interruptsParagraph) ?: return null
        if (MarkdownFeature.BLOCKQUOTE !in features && result.types.lastOrNull() == BQ_CHAR) return null
        return result
    }
}

/**
 * Deepest nesting of block containers, and separately of emphasis-like spans. Deeper markers stay text,
 * which keeps the recursive tree walks off the end of the stack.
 */
internal const val MAX_NESTING_DEPTH = 32
