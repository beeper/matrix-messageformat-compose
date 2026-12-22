package com.beeper.android.messageformat.markdown.fence

import com.beeper.android.messageformat.markdown.MatrixMarkdownConstraints
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.parser.LookaheadText
import org.intellij.markdown.parser.MarkerProcessor
import org.intellij.markdown.parser.ProductionHolder
import org.intellij.markdown.parser.constraints.MarkdownConstraints
import org.intellij.markdown.parser.constraints.eatItselfFromString
import org.intellij.markdown.parser.constraints.extendsPrev
import org.intellij.markdown.parser.markerblocks.MarkerBlock
import org.intellij.markdown.parser.markerblocks.MarkerBlockProvider
import org.intellij.markdown.parser.sequentialparsers.SequentialParser

/**
 * Opens code fences. Text after the opening fence is a language only when it is a single word,
 * otherwise it is the first line of code. An unclosed fence is a code block only if [allowUnclosed] is set
 * and there is text on the lines after it.
 */
internal class MatrixCodeFenceProvider(
    private val allowUnclosed: Boolean,
) : MarkerBlockProvider<MarkerProcessor.StateInfo> {

    override fun createMarkerBlocks(
        pos: LookaheadText.Position,
        productionHolder: ProductionHolder,
        stateInfo: MarkerProcessor.StateInfo,
    ): List<MarkerBlock> {
        val opening = opening(pos, stateInfo.currentConstraints) ?: return emptyList()
        addOpeningNodes(pos, opening, productionHolder)
        return listOf(MatrixCodeFenceMarkerBlock(stateInfo.currentConstraints, productionHolder, opening.delimiter))
    }

    override fun interruptsParagraph(pos: LookaheadText.Position, constraints: MarkdownConstraints): Boolean =
        opening(pos, constraints) != null

    private fun opening(pos: LookaheadText.Position, constraints: MarkdownConstraints): MatrixCodeFence.Opening? {
        if (!MarkerBlockProvider.isStartOfLineWithConstraints(pos, constraints)) return null
        val opening = MatrixCodeFence.opening(pos.currentLineFromPosition) ?: return null
        val canBeUnclosed = allowUnclosed && hasTextOnLaterLines(pos, constraints)
        if (!canBeUnclosed && !hasClosingFence(pos, constraints, opening.delimiter)) return null
        return opening
    }

    private fun hasTextOnLaterLines(pos: LookaheadText.Position, constraints: MarkdownConstraints): Boolean {
        var current = pos.nextLinePosition()
        while (current != null) {
            val lineConstraints = constraints.applyToNextLine(current)
            if (!lineConstraints.extendsPrev(constraints)) return false
            if (lineConstraints.eatItselfFromString(current.currentLine).isNotBlank()) return true
            current = current.nextLinePosition()
        }
        return false
    }

    /**
     * Scans of the text being parsed (a provider lives for one parse), by the constraints they continue.
     * Later openings under the same constraints reuse them instead of each rescanning the rest of the text.
     */
    private val closingRuns = HashMap<Any, ClosingRuns>()

    private fun hasClosingFence(
        pos: LookaheadText.Position,
        constraints: MarkdownConstraints,
        delimiter: String,
    ): Boolean {
        val next = pos.nextLinePosition() ?: return false
        val key = (constraints as MatrixMarkdownConstraints).continuationKey
        val runs = closingRuns[key]?.takeIf { next.offset in it }
            ?: ClosingRuns.scan(next, constraints).also { closingRuns[key] = it }
        return runs.longestFrom(next.offset, delimiter[0]) >= delimiter.length
    }

    /** For each line until [constraints] end, the longest closing fence of each kind on that line or after it. */
    private class ClosingRuns(
        private val lineOffsets: IntArray,
        private val backticks: IntArray,
        private val tildes: IntArray,
    ) {
        operator fun contains(lineOffset: Int): Boolean = lineOffsets.binarySearch(lineOffset) >= 0

        fun longestFrom(lineOffset: Int, fenceChar: Char): Int {
            val index = lineOffsets.binarySearch(lineOffset)
            if (index < 0) return 0
            return if (fenceChar == '`') backticks[index] else tildes[index]
        }

        companion object {
            fun scan(first: LookaheadText.Position, constraints: MarkdownConstraints): ClosingRuns {
                val lineOffsets = ArrayList<Int>()
                val backticks = ArrayList<Int>()
                val tildes = ArrayList<Int>()
                var current: LookaheadText.Position? = first
                while (current != null) {
                    val lineConstraints = constraints.applyToNextLine(current)
                    if (!lineConstraints.extendsPrev(constraints)) break
                    val line = lineConstraints.eatItselfFromString(current.currentLine)
                    lineOffsets += current.offset
                    backticks += MatrixCodeFence.closingRunLength(line, '`')
                    tildes += MatrixCodeFence.closingRunLength(line, '~')
                    current = current.nextLinePosition()
                }
                for (i in lineOffsets.size - 2 downTo 0) {
                    backticks[i] = maxOf(backticks[i], backticks[i + 1])
                    tildes[i] = maxOf(tildes[i], tildes[i + 1])
                }
                return ClosingRuns(lineOffsets.toIntArray(), backticks.toIntArray(), tildes.toIntArray())
            }
        }
    }

    private fun addOpeningNodes(
        pos: LookaheadText.Position,
        opening: MatrixCodeFence.Opening,
        productionHolder: ProductionHolder,
    ) {
        val delimiterEnd = pos.offset + opening.delimiterEnd
        val lineEnd = pos.nextLineOrEofOffset
        val fenceStart = SequentialParser.Node(pos.offset..delimiterEnd, MarkdownTokenTypes.CODE_FENCE_START)
        productionHolder.addProduction(listOf(fenceStart))
        if (delimiterEnd == lineEnd) return
        val infoType =
            if (opening.infoIsLanguage) MarkdownTokenTypes.FENCE_LANG else MarkdownTokenTypes.CODE_FENCE_CONTENT
        productionHolder.addProduction(listOf(SequentialParser.Node(delimiterEnd..lineEnd, infoType)))
    }
}
