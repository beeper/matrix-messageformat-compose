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
    // Find room mention bounding boxes if we want to post-process them
    val roomMentions = text.flatMapAnnotationsIfSet(style.drawBehindRoomMention, MatrixBodyAnnotations.ROOM_MENTION) { annotation ->
        layoutResult.perLineBoundingBoxesForRange(annotation.start, annotation.end)
    }
    // Find user mention bounding boxes if we want to post-process them
    val userMentions = text.flatMapAnnotationsIfSet(style.drawBehindUserMention, MatrixBodyAnnotations.USER_MENTION) { annotation ->
        val mention = try {
            Json.decodeFromString<MatrixToLink>(annotation.item) as MatrixToLink.UserMention
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Mention data parsing error", e)
            return@flatMapAnnotationsIfSet emptyList()
        }
        layoutResult.perLineBoundingBoxesForRange(annotation.start, annotation.end).map {
            Pair(mention, it)
        }
    }
    // Find block quotes
    val blockQuotes = text.mapAnnotationsIfSet(style.drawBehindBlockQuote, MatrixBodyAnnotations.BLOCK_QUOTE) { annotation ->
        annotation.item.toIntOrNull()?.let { indention ->
            layoutResult.blockBoundingBox(annotation.start, annotation.end)?.let { rect ->
                Pair(indention, rect)
            }
        }
    }
    // Find code blocks
    val inlineCode = text.flatMapAnnotationsIfSet(style.drawBehindInlineCode, MatrixBodyAnnotations.INLINE_CODE) { annotation ->
        layoutResult.perLineBoundingBoxesForRange(annotation.start, annotation.end)
    }
    val blockCode = text.mapAnnotationsIfSet(style.drawBehindBlockCode, MatrixBodyAnnotations.BLOCK_CODE) { annotation ->
        layoutResult.blockBoundingBox(annotation.start, annotation.end)
    }
    // Find spans
    val spans = text.flatMapAnnotationsIfSet(style.drawBehindSpan, MatrixBodyAnnotations.SPAN) { annotation ->
        val attributes = try {
            Json.decodeFromString<SpanAttributes>(annotation.item)
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Span data parsing error", e)
            return@flatMapAnnotationsIfSet emptyList()
        }
        layoutResult.perLineBoundingBoxesForRange(annotation.start, annotation.end).map {
            Pair(attributes, it)
        }
    }
    // Find details tags spans
    val fullDetailsSummaries = text.mapAnnotationsIfSet(style.drawBehindDetailsSummary, MatrixBodyAnnotations.DETAILS_SUMMARY) { annotation ->
        val revealId = try {
            Json.decodeFromString<DetailsAttributes>(annotation.item).revealId
        } catch (e: Exception) {
            Logger.withTag("MatrixBodyDrawBehind").e("Details data parsing error", e)
            return@mapAnnotationsIfSet null
        }
        layoutResult.blockBoundingBox(annotation.start, annotation.end)?.let { rect ->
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
        layoutResult.perLineBoundingBoxesForRange(annotation.start, annotation.end).firstOrNull()?.let { rect ->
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
        layoutResult.blockBoundingBox(annotation.start, annotation.end)?.let { rect ->
            Pair(revealId, rect)
        }
    }
    val horizontalRules = text.flatMapAnnotationsIfSet(style.drawBehindHorizontalRule, MatrixBodyAnnotations.HORIZONTAL_RULE) { annotation ->
        layoutResult.perLineBoundingBoxesForRange(annotation.start, annotation.end)
    }
    return MatrixFormatOnTextRenderResult(
        textLayoutResult = layoutResult,
        userMentions = userMentions,
        roomMentions = roomMentions,
        blockQuotes = blockQuotes,
        inlineCode = inlineCode,
        blockCode = blockCode,
        spans = spans,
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
    drawFor(state.style.drawAboveSpan, result.spans, interactionState)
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
    drawFor(style.drawBehindSpan, result.spans, interactionState)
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
fun TextLayoutResult.perLineBoundingBoxesForRange(start: Int, end: Int): List<DrawPosition.InLine> {
    return try {
        val firstLine = getLineForOffset(start)
        val lastLine = lastNonEmptyLineForRange(firstLine, end)
        (firstLine..lastLine).flatMap { line ->
            try {
                val currentLineStart = getLineStart(line)
                val startInLine = if (line == firstLine) {
                    start
                } else {
                    currentLineStart
                }
                val endInLine = if (line == lastLine) {
                    end
                } else {
                    getLineEnd(line)
                }
                val perLetterBoundingBoxes = (startInLine..<endInLine).mapNotNull { index ->
                    try {
                        Pair(
                            getBoundingBox(index),
                            getBidiRunDirection(index),
                        )
                    } catch (_: Exception) {
                        null
                    }
                }
                if (perLetterBoundingBoxes.isEmpty()) {
                    return@flatMap emptyList()
                }
                // We need to split up different layout directions in the same line to
                // yield accurate bounding boxes. E.g. force RTL text and have a
                // "Spoiler <span>alert!</span>", then it will have the exclamation mark split of from the rest...
                val partitionedBoundingBoxes = buildList {
                    var currentDirection: ResolvedTextDirection? = null
                    val currentList = mutableListOf<Rect>()
                    perLetterBoundingBoxes.forEach {
                        if (it.second == currentDirection) {
                            currentList.add(it.first)
                        } else {
                            if (currentList.isNotEmpty() && currentDirection != null) {
                                add(Pair(currentDirection, currentList.toPersistentList()))
                                currentList.clear()
                            }
                            currentList.add(it.first)
                            currentDirection = it.second
                        }
                    }
                    if (currentList.isNotEmpty() && currentDirection != null) {
                        add(Pair(currentDirection, currentList.toPersistentList()))
                        currentList.clear()
                    }
                }
                partitionedBoundingBoxes.mapIndexed { index, (direction, boxes) ->
                    val isRtl = direction == ResolvedTextDirection.Rtl
                    DrawPosition.InLine(
                        Rect(
                            // Left and right usually suffice checking the first/last element
                            left = if (isRtl) {
                                boxes.last().left
                            } else {
                                boxes.first().left
                            },
                            right = if (isRtl) {
                                boxes.first().right
                            } else {
                                boxes.last().right
                            },
                            top = boxes.minOf { it.top },
                            bottom = boxes.maxOf { it.bottom },
                        ),
                        start = startInLine,
                        end = endInLine,
                        line = line,
                        textDirection = direction,
                        lineIndexInAnnotation = line - firstLine,
                        totalLinesInAnnotation = lastLine - firstLine + 1,
                        indexInLine = index,
                        totalInLine = partitionedBoundingBoxes.size,
                    )
                }
            } catch (_: IllegalArgumentException) {
                emptyList()
            }
        }
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}

/**
 * Finds the bounding box for paragraphs.
 */
fun TextLayoutResult.blockBoundingBox(start: Int, end: Int): DrawPosition.Block? {
    return try {
        val firstLine = getLineForOffset(start)
        val lastLine = lastNonEmptyLineForRange(firstLine, end)
        DrawPosition.Block(
            Rect(
                top = getLineTop(firstLine),
                bottom = getLineBottom(lastLine),
                left = (firstLine..lastLine).minOf { getLineLeft(it) },
                right = (firstLine..lastLine).maxOf { getLineRight(it) },
            ),
            start = start,
            end = end,
            textDirection = getParagraphDirection(start),
        )
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun TextLayoutResult.lastNonEmptyLineForRange(firstLine: Int, end: Int): Int {
    val lastLine = getLineForOffset(end)
    return if (lastLine > firstLine && getLineStart(lastLine) == end) {
        lastLine - 1
    } else {
        lastLine
    }
}
