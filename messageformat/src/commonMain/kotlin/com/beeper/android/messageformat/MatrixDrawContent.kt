package com.beeper.android.messageformat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import co.touchlab.kermit.Logger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.serialization.json.Json

sealed interface DrawPosition {
    val rect: Rect
    val start: Int
    val end: Int
    val textDirection: ResolvedTextDirection

    val isRtl: Boolean
        get() = textDirection == ResolvedTextDirection.Rtl

    data class Block(
        override val rect: Rect,
        override val start: Int,
        override val end: Int,
        override val textDirection: ResolvedTextDirection,
    ) : DrawPosition

    data class InLine(
        override val rect: Rect,
        override val start: Int,
        override val end: Int,
        val line: Int,
        override val textDirection: ResolvedTextDirection,
        val lineIndexInAnnotation: Int,
        val totalLinesInAnnotation: Int,
        val indexInLine: Int,
        val totalInLine: Int,
    ) : DrawPosition {
        /** Whether this is the first line for the given span */
        val isFirstLine: Boolean
            get() = lineIndexInAnnotation == 0
        /** Whether this is the last line for the given span */
        val isLastLine: Boolean
            get() = lineIndexInAnnotation == totalLinesInAnnotation - 1
        /** Whether the left side is a line wrap from the previous or to the next line. */
        val leftHasContinuation: Boolean
            get() = when (textDirection) {
                ResolvedTextDirection.Ltr -> !isFirstLine
                ResolvedTextDirection.Rtl -> !isLastLine
            }
        /** Whether the right side is a line wrap from the previous or to the next line. */
        val rightHasContinuation: Boolean
            get() = when (textDirection) {
                ResolvedTextDirection.Ltr -> !isLastLine
                ResolvedTextDirection.Rtl -> !isFirstLine
            }
    }
}

/**
 * Call in your Text composable onTextLayout in order to update the [TextLayoutResult] with information to consume in
 * [drawWithContent].
 */
fun MatrixBodyRenderState.onMatrixBodyLayout(
    layoutResult: TextLayoutResult,
) {
    renderResult.value = matrixFormatOnTextRenderResult(text, style, layoutResult)
}

/** The draw positions of everything in [text] that [style] draws, for a [TextLayoutResult] of that text. */
fun matrixFormatOnTextRenderResult(
    text: AnnotatedString,
    style: MatrixBodyDrawStyle,
    layoutResult: TextLayoutResult,
): MatrixFormatOnTextRenderResult {
    val measurer = DrawPositionMeasurer(layoutResult, MAX_DRAW_POSITIONS)
    // Find room mention bounding boxes if we want to post-process them
    val roomMentions = text.flatMapAnnotationsIfSet(style.drawBehindRoomMention, MatrixBodyAnnotations.ROOM_MENTION) { annotation ->
        measurer.perLine(annotation.start, annotation.end)
    }
    // Find user mention bounding boxes if we want to post-process them
    val userMentions = text.flatMapAnnotationsIfSet(style.drawBehindUserMention, MatrixBodyAnnotations.USER_MENTION) { annotation ->
        val mention = try {
            Json.decodeFromString<MatrixToLink>(annotation.item) as MatrixToLink.UserMention
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Mention data parsing error", e)
            return@flatMapAnnotationsIfSet emptyList()
        }
        measurer.perLine(annotation.start, annotation.end).map {
            Pair(mention, it)
        }
    }
    // Find block quotes
    val blockQuotes = text.mapAnnotationsIfSet(style.drawBehindBlockQuote, MatrixBodyAnnotations.BLOCK_QUOTE) { annotation ->
        annotation.item.toIntOrNull()?.let { indention ->
            measurer.block(annotation.start, annotation.end)?.let { rect ->
                Pair(indention, rect)
            }
        }
    }
    // Find code blocks
    val inlineCode = text.flatMapAnnotationsIfSet(style.drawBehindInlineCode, MatrixBodyAnnotations.INLINE_CODE) { annotation ->
        measurer.perLine(annotation.start, annotation.end)
    }
    val blockCode = text.mapAnnotationsIfSet(style.drawBehindBlockCode, MatrixBodyAnnotations.BLOCK_CODE) { annotation ->
        measurer.block(annotation.start, annotation.end)
    }
    // Find spans, only those with something to draw: most only set a text color, which the text style already shows
    fun spans(draw: Any?, paints: (SpanAttributes) -> Boolean) = text.flatMapAnnotationsIfSet(draw, MatrixBodyAnnotations.SPAN) { annotation ->
        val attributes = try {
            Json.decodeFromString<SpanAttributes>(annotation.item)
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Span data parsing error", e)
            return@flatMapAnnotationsIfSet emptyList()
        }
        if (!paints(attributes)) {
            return@flatMapAnnotationsIfSet emptyList()
        }
        measurer.perLine(annotation.start, annotation.end).map {
            Pair(attributes, it)
        }
    }
    val backgroundSpans = spans(style.drawBehindSpan) { it.bgColor != null }
    val spoilers = spans(style.drawAboveSpan) { it.isSpoiler }
    // Find details tags spans
    val fullDetailsSummaries = text.mapAnnotationsIfSet(style.drawBehindDetailsSummary, MatrixBodyAnnotations.DETAILS_SUMMARY) { annotation ->
        val revealId = try {
            Json.decodeFromString<DetailsAttributes>(annotation.item).revealId
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Details data parsing error", e)
            return@mapAnnotationsIfSet null
        }
        measurer.block(annotation.start, annotation.end)?.let { rect ->
            Pair(revealId, rect)
        }
    }
    val detailsSummariesFirstLines = text.mapAnnotationsIfSet(style.drawBehindDetailsSummaryFirstLine, MatrixBodyAnnotations.DETAILS_SUMMARY) { annotation ->
        val revealId = try {
            Json.decodeFromString<DetailsAttributes>(annotation.item).revealId
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Details data parsing error", e)
            return@mapAnnotationsIfSet null
        }
        measurer.perLine(annotation.start, annotation.end).firstOrNull()?.let { rect ->
            Pair(revealId, rect)
        }
    }
    val detailsContents = text.mapAnnotationsIfSet(style.drawBehindDetailsContent, MatrixBodyAnnotations.DETAILS_CONTENT) { annotation ->
        val revealId = try {
            Json.decodeFromString<DetailsAttributes>(annotation.item).revealId
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Details data parsing error", e)
            return@mapAnnotationsIfSet null
        }
        measurer.block(annotation.start, annotation.end)?.let { rect ->
            Pair(revealId, rect)
        }
    }
    val horizontalRules = text.flatMapAnnotationsIfSet(style.drawBehindHorizontalRule, MatrixBodyAnnotations.HORIZONTAL_RULE) { annotation ->
        measurer.perLine(annotation.start, annotation.end)
    }
    return MatrixFormatOnTextRenderResult(
        textLayoutResult = layoutResult,
        userMentions = userMentions,
        roomMentions = roomMentions,
        blockQuotes = blockQuotes,
        inlineCode = inlineCode,
        blockCode = blockCode,
        backgroundSpans = backgroundSpans,
        spoilers = spoilers,
        fullDetailsSummaries = fullDetailsSummaries,
        detailsSummariesFirstLines = detailsSummariesFirstLines,
        detailsContents = detailsContents,
        horizontalRules = horizontalRules,
    )
}

private fun <T> AnnotatedString.mapAnnotationsIfSet(function: Any?, tag: String, map: (AnnotatedString.Range<String>) -> T?): ImmutableList<T> {
    return if (function == null) {
        persistentListOf()
    } else {
        getStringAnnotations(tag, 0, length).mapNotNull(map).toPersistentList()
    }
}

private fun <T> AnnotatedString.flatMapAnnotationsIfSet(function: Any?, tag: String, map: (AnnotatedString.Range<String>) -> List<T>): ImmutableList<T> {
    return if (function == null) {
        persistentListOf()
    } else {
        getStringAnnotations(tag, 0, length).flatMap(map).toPersistentList()
    }
}

/**
 * Handles styling applicable after the text layout has happened, taking into account the [MatrixFormatInteractionState] for expandable items,
 * and the provided [MatrixBodyDrawStyle] from [MatrixBodyRenderState.style].
 */
@Composable
fun Modifier.matrixBodyDrawWithContent(
    state: MatrixBodyRenderState,
    interactionState: MatrixFormatInteractionState,
) = drawWithContent {
    val result = state.renderResult.value ?: run {
        drawContent()
        return@drawWithContent
    }
    drawMatrixBodyBackgrounds(state.style, result, interactionState)
    drawContent()
    drawFor(state.style.drawAboveSpan, result.spoilers, interactionState)
}

/** Draws what [style] draws behind the text, with positions taken from [result]. */
fun DrawScope.drawMatrixBodyBackgrounds(
    style: MatrixBodyDrawStyle,
    result: MatrixFormatOnTextRenderResult,
    interactionState: MatrixFormatInteractionState,
) {
    drawFor(style.drawBehindBlockCode, result.blockCode)
    drawFor(style.drawBehindInlineCode, result.inlineCode)
    drawFor(style.drawBehindRoomMention, result.roomMentions)
    drawFor(style.drawBehindUserMention, result.userMentions)
    drawFor(style.drawBehindSpan, result.backgroundSpans, interactionState)
    drawFor(style.drawBehindDetailsSummary, result.fullDetailsSummaries, interactionState)
    drawFor(style.drawBehindDetailsSummaryFirstLine, result.detailsSummariesFirstLines, interactionState)
    drawFor(style.drawBehindDetailsContent, result.detailsContents, interactionState)
    drawFor(style.drawBehindBlockQuote, result.blockQuotes)
    drawFor(style.drawBehindHorizontalRule, result.horizontalRules)
}

private fun <T>DrawScope.drawFor(function: (DrawScope.(T) -> Unit)?, items: List<T>) {
    if (function != null) {
        items.forEach {
            function(it)
        }
    }
}

private fun <T, U>DrawScope.drawFor(function: (DrawScope.(T, U) -> Unit)?, items: List<Pair<T, U>>) {
    if (function != null) {
        items.forEach { (a, b) ->
            function(a, b)
        }
    }
}

private fun <T, U, S>DrawScope.drawFor(function: (DrawScope.(T, U, S) -> Unit)?, items: List<Pair<T, U>>, state: S) {
    if (function != null) {
        items.forEach { (a, b) ->
            function(a, b, state)
        }
    }
}

/**
 * Finds bounding boxes for the given text range, one box per line in case the text spans multiple lines.
 */
fun TextLayoutResult.perLineBoundingBoxesForRange(start: Int, end: Int): List<DrawPosition.InLine> =
    DrawPositionMeasurer(this).perLine(start, end)

/**
 * Finds the bounding box for paragraphs.
 */
fun TextLayoutResult.blockBoundingBox(start: Int, end: Int): DrawPosition.Block? =
    DrawPositionMeasurer(this).block(start, end)

/** How many draw positions one text layout keeps at most, however much formatting its text has. */
internal const val MAX_DRAW_POSITIONS = 2000

/**
 * Measures draw positions on [layout], at most [maxPositions] of them.
 * Ranges end where the visible text ends, so text hidden by truncation is never measured.
 */
internal class DrawPositionMeasurer(
    private val layout: TextLayoutResult,
    maxPositions: Int = Int.MAX_VALUE,
) {
    private class DirectionRun(val start: Int, val end: Int, val direction: ResolvedTextDirection)

    private var remainingPositions = maxPositions
    private val visibleEnd = (layout.lineCount - 1).let { lastLine ->
        layout.getLineEnd(lastLine, visibleEnd = layout.isLineEllipsized(lastLine))
    }
    // Text direction per visible character, queried from the layout on first use
    private val directions by lazy(LazyThreadSafetyMode.NONE) { arrayOfNulls<ResolvedTextDirection>(visibleEnd) }

    fun perLine(start: Int, rangeEnd: Int): List<DrawPosition.InLine> {
        val end = minOf(rangeEnd, visibleEnd)
        if (start >= end || remainingPositions <= 0) {
            return emptyList()
        }
        return try {
            val firstLine = layout.getLineForOffset(start)
            val lastLine = layout.lastNonEmptyLineForRange(firstLine, end)
            buildList {
                for (line in firstLine..lastLine) {
                    val startInLine = if (line == firstLine) start else layout.getLineStart(line)
                    val endInLine = if (line == lastLine) end else layout.getLineEnd(line)
                    // We need to split up different layout directions in the same line to
                    // yield accurate bounding boxes. E.g. force RTL text and have a
                    // "Spoiler <span>alert!</span>", then it will have the exclamation mark split of from the rest...
                    val runs = directionRuns(startInLine, endInLine)
                    runs.forEachIndexed { index, run ->
                        if (remainingPositions <= 0) {
                            return@buildList
                        }
                        remainingPositions--
                        add(
                            DrawPosition.InLine(
                                runRect(line, maxOf(run.start, startInLine), minOf(run.end, endInLine), run.direction),
                                start = startInLine,
                                end = endInLine,
                                line = line,
                                textDirection = run.direction,
                                lineIndexInAnnotation = line - firstLine,
                                totalLinesInAnnotation = lastLine - firstLine + 1,
                                indexInLine = index,
                                totalInLine = runs.size,
                            )
                        )
                    }
                }
            }
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    fun block(start: Int, rangeEnd: Int): DrawPosition.Block? {
        val end = minOf(rangeEnd, visibleEnd)
        if (remainingPositions <= 0) {
            return null
        }
        return try {
            val firstLine = layout.getLineForOffset(start)
            val lastLine = layout.lastNonEmptyLineForRange(firstLine, end)
            remainingPositions--
            DrawPosition.Block(
                Rect(
                    top = layout.getLineTop(firstLine),
                    bottom = layout.getLineBottom(lastLine),
                    left = (firstLine..lastLine).minOf { layout.getLineLeft(it) },
                    right = (firstLine..lastLine).maxOf { layout.getLineRight(it) },
                ),
                start = start,
                end = rangeEnd,
                textDirection = layout.getParagraphDirection(start),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** The runs of one text direction from [start] to [end] within one line, in logical order. */
    private fun directionRuns(start: Int, end: Int): List<DirectionRun> = buildList {
        var runStart = start
        while (runStart < end) {
            val direction = direction(runStart)
            var runEnd = runStart + 1
            while (runEnd < end && direction(runEnd) == direction) {
                runEnd++
            }
            add(DirectionRun(runStart, runEnd, direction))
            runStart = runEnd
        }
    }

    private fun direction(offset: Int): ResolvedTextDirection =
        directions[offset] ?: layout.getBidiRunDirection(offset).also { directions[offset] = it }

    /** The bounds of the characters from [start] to [end] in [line], which all have [direction]. */
    private fun runRect(line: Int, start: Int, end: Int, direction: ResolvedTextDirection): Rect {
        val first = layout.getBoundingBox(start)
        val last = layout.getBoundingBox(end - 1)
        val isRtl = direction == ResolvedTextDirection.Rtl
        return Rect(
            left = if (isRtl) last.left else first.left,
            right = if (isRtl) first.right else last.right,
            top = layout.getLineTop(line),
            bottom = layout.getLineBottom(line),
        )
    }
}

// The line of the last character, since [end] itself may begin a line that maxLines left out of the layout
private fun TextLayoutResult.lastNonEmptyLineForRange(firstLine: Int, end: Int): Int =
    maxOf(firstLine, getLineForOffset(maxOf(end - 1, 0)))
