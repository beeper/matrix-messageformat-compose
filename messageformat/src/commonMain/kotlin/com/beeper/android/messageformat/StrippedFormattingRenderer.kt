package com.beeper.android.messageformat

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import co.touchlab.kermit.Logger
import kotlinx.serialization.json.Json

open class MatrixBodyToPlaintextFormatter : MatrixBodyStyledFormatter() {
    override fun formatHeading(attributes: HeadingAttributes, context: FormatContext) = listOf(ParagraphStyle())
    override fun formatSpan(attributes: SpanAttributes, context: FormatContext) = null
    override fun formatInlineCode(context: FormatContext) = null
    override fun formatCodeBlock(context: FormatContext) = null
    override fun formatBlockQuote(depth: Int, context: FormatContext) = listOf(ParagraphStyle())
    override fun formatRoomMention(context: FormatContext) = null
    override fun formatUserMention(mention: MatrixToLink.UserMention, context: FormatContext) = null
    override fun formatRoomLink(roomLink: MatrixToLink.RoomLink, context: FormatContext) = null
    override fun formatMessageLink(messageLink: MatrixToLink.MessageLink, context: FormatContext) = null
    override fun formatWebLink(href: String, context: FormatContext) = null
    override fun formatUnorderedListItem(attributes: ListItemAttributes, context: FormatContext) = listOf(ParagraphStyle())
    override fun formatOrderedListItem(attributes: ListItemAttributes, context: FormatContext) = listOf(ParagraphStyle())
    override fun formatTable(depth: Int, context: FormatContext) = listOf(ParagraphStyle())
    override fun tableIndention(depth: Int): TextUnit = 0.sp
    override fun formatDetailsSummary(attributes: DetailsAttributes, context: FormatContext) = listOf(ParagraphStyle())
    override fun formatDetailsContent(attributes: DetailsAttributes, context: FormatContext) = listOf(ParagraphStyle())
}

object StrippedFormattingRenderer {

    private val STRIP_WHITESPACE_REGEX = "\\s+".toRegex()
    private val STRIP_WHITESPACE_EXCEPT_NEWLINES_REGEX = "[\\s&&[^\\n]]+".toRegex()

    private val ZERO_WIDTH_SPACE_REGEX = "\u200B".toRegex()
    private val REPEATED_NEWLINES_REGEX = "\n{2,}".toRegex()

    fun formattedContentToPlainString(
        parseResult: MatrixBodyParseResult,
        formatter: MatrixBodyStyledFormatter = MatrixBodyToPlaintextFormatter(),
        stripNewlines: Boolean = true,
        spoilerReplacement: (AnnotatedString) -> String = ::defaultSpoilerReplacement,
        inlineImageReplacement: (InlineImageInfo) -> String = ::defaultInlineImageReplacement,
    ): String = stripFormatting(
        parseResult,
        formatter,
        stripNewlines,
        spoilerReplacement,
        inlineImageReplacement,
        keepInlineImages = false,
    ).text

    /**
     * Like [formattedContentToPlainString], but inline images stay inline content over their replacement text, with
     * their [MatrixBodyAnnotations.INLINE_IMAGE] annotation. Whitespace in that text is collapsed, so the image stays
     * one range. The result carries no other annotations, so it renders as a single run of text.
     */
    fun formattedContentToStrippedText(
        parseResult: MatrixBodyParseResult,
        formatter: MatrixBodyStyledFormatter = MatrixBodyToPlaintextFormatter(),
        stripNewlines: Boolean = true,
        spoilerReplacement: (AnnotatedString) -> String = ::defaultSpoilerReplacement,
        inlineImageReplacement: (InlineImageInfo) -> String = ::defaultInlineImageReplacement,
    ): AnnotatedString = stripFormatting(
        parseResult,
        formatter,
        stripNewlines,
        spoilerReplacement,
        inlineImageReplacement,
        keepInlineImages = true,
    )

    private fun stripFormatting(
        parseResult: MatrixBodyParseResult,
        formatter: MatrixBodyStyledFormatter,
        stripNewlines: Boolean,
        spoilerReplacement: (AnnotatedString) -> String,
        inlineImageReplacement: (InlineImageInfo) -> String,
        keepInlineImages: Boolean,
    ): AnnotatedString {
        return stripFormattingKeepingAnnotations(
            parseResult,
            formatter,
            spoilerReplacement,
            inlineImageReplacement,
            keepInlineImages,
        )
            // Zero-width spaces, e.g. leading inline table placeholders for indention purposes
            .replace(ZERO_WIDTH_SPACE_REGEX, "")
            .trim()
            .replace(if (stripNewlines) STRIP_WHITESPACE_REGEX else STRIP_WHITESPACE_EXCEPT_NEWLINES_REGEX, " ")
            .let { if (stripNewlines) it else it.replace(REPEATED_NEWLINES_REGEX, "\n") }
            .keepOnlyInlineImages(parseResult.inlineImages)
    }

    private fun AnnotatedString.keepOnlyInlineImages(inlineImages: Map<String, InlineImageInfo>): AnnotatedString {
        val images = getStringAnnotations(MatrixBodyAnnotations.INLINE_IMAGE, 0, length)
            .filter { it.item in inlineImages && it.start < it.end }
            .sortedBy { it.start }
        return buildAnnotatedString {
            var cursor = 0
            for (image in images) {
                if (image.start < cursor) continue
                append(this@keepOnlyInlineImages.text, cursor, image.start)
                val start = length
                appendInlineContent(image.item, this@keepOnlyInlineImages.text.substring(image.start, image.end))
                addStringAnnotation(MatrixBodyAnnotations.INLINE_IMAGE, image.item, start, length)
                cursor = image.end
            }
            append(this@keepOnlyInlineImages.text, cursor, this@keepOnlyInlineImages.text.length)
        }
    }

    private fun AnnotatedString.trim(): AnnotatedString {
        val start = text.indexOfFirst { !it.isWhitespace() }
        if (start < 0) return AnnotatedString("")
        return subSequence(start, text.indexOfLast { !it.isWhitespace() } + 1)
    }

    /** Replaces each match of [regex] with [replacement], keeping the annotations on the remaining text. */
    private fun AnnotatedString.replace(regex: Regex, replacement: String): AnnotatedString {
        val matches = regex.findAll(text)
            // Replacing a match by itself would only split the annotations around it
            .filter { it.value != replacement }
            .map { AnnotatedString.Range(Unit, it.range.first, it.range.last + 1) }
            .toList()
        return replaceAnnotationContent(matches) { _, _, _ -> AnnotatedString(replacement) }
    }

    private fun defaultInlineImageReplacement(info: InlineImageInfo): String =
        info.emoteFallbackText ?: info.alt ?: info.title ?: if (info.isEmote) "[emote]" else "[IMG]"

    private fun defaultSpoilerReplacement(spoiler: AnnotatedString): String =
        "█".repeat(spoiler.length)

    fun stripFormattingKeepingAnnotations(
        parseResult: MatrixBodyParseResult,
        formatter: MatrixBodyStyledFormatter = MatrixBodyToPlaintextFormatter(),
        spoilerReplacement: (AnnotatedString) -> String = ::defaultSpoilerReplacement,
        inlineImageReplacement: ((InlineImageInfo) -> String)? = ::defaultInlineImageReplacement,
    ) = stripFormattingKeepingAnnotations(parseResult, formatter, spoilerReplacement, inlineImageReplacement, keepInlineImages = false)

    private fun stripFormattingKeepingAnnotations(
        parseResult: MatrixBodyParseResult,
        formatter: MatrixBodyStyledFormatter,
        spoilerReplacement: (AnnotatedString) -> String,
        inlineImageReplacement: ((InlineImageInfo) -> String)?,
        keepInlineImages: Boolean,
    ): AnnotatedString {
        // Strip spoilers, formatting, and unnecessary whitespace
        return formatter
            .applyStyle(parseResult, MatrixFormatInteractionState(parseResult.expandableItems, mutableStateOf(emptySet())))
            .stripDetailsContent()
            .ensureParagraphItemNewlines()
            // Spoilers are redacted first, because replaced images lose the enclosing spoiler annotation.
            .stripMatrixSpoilers(spoilerReplacement)
            .let {
                if (inlineImageReplacement != null) {
                    it.replaceInlineImages(parseResult.inlineImages, inlineImageReplacement, keepInlineImages)
                } else {
                    it
                }
            }
    }

    fun AnnotatedString.stripMatrixSpoilers(
        spoilerReplacement: (AnnotatedString) -> String,
    ) = replaceAnnotationContent(
        tag = MatrixBodyAnnotations.SPAN,
        predicate = {
            try {
                Json.decodeFromString<SpanAttributes>(it.item).isSpoiler
            } catch (e: Exception) {
                Logger.withTag("stripMatrixSpoilers").e("Failed to parse span attributes", e)
                false
            }
        }
    ) { content, _ ->
        AnnotatedString(spoilerReplacement(content))
    }

    fun AnnotatedString.stripDetailsContent() = replaceAnnotationContent(
        tag = MatrixBodyAnnotations.DETAILS_CONTENT,
    ) { _, _ ->
        AnnotatedString("")
    }

    private fun AnnotatedString.replaceInlineImages(
        inlineImages: Map<String, InlineImageInfo>,
        inlineImageReplacement: ((InlineImageInfo) -> String),
        keepInlineImages: Boolean,
    ) = if (inlineImages.isEmpty()) this else replaceAnnotationContent(
        MatrixBodyAnnotations.INLINE_IMAGE,
    ) { content, id ->
        val info = inlineImages[id]
        if (info == null) {
            Logger.withTag("replaceInlineImages").w("Unknown URI: $id")
            return@replaceAnnotationContent content
        }
        val replacement = inlineImageReplacement(info)
        if (keepInlineImages) {
            // The text under an image must not be changed by the whitespace cleanup, which would split the image
            val text = replacement.replace(ZERO_WIDTH_SPACE_REGEX, "").trim().replace(STRIP_WHITESPACE_REGEX, " ")
            buildAnnotatedString {
                append(text)
                if (text.isNotEmpty()) addStringAnnotation(MatrixBodyAnnotations.INLINE_IMAGE, id, 0, length)
            }
        } else {
            AnnotatedString(replacement)
        }
    }

    /** Surrounds the content of every paragraph with newlines, also when paragraphs are nested. */
    private fun AnnotatedString.ensureParagraphItemNewlines(): AnnotatedString {
        val ranges = paragraphStyles.sortedWith(compareBy({ it.start }, { -it.end }))
        if (ranges.isEmpty()) return this
        // Paragraphs that partially overlap their enclosing one, or duplicate its bounds, are ignored
        val open = ArrayDeque<AnnotatedString.Range<ParagraphStyle>>()
        val newlineOffsets = mutableListOf<Int>()
        for (range in ranges) {
            while (open.isNotEmpty() && open.last().end <= range.start) open.removeLast()
            val parent = open.lastOrNull()
            if (parent != null && (range.end > parent.end || (range.start == parent.start && range.end == parent.end))) continue
            open.addLast(range)
            newlineOffsets += range.start
            newlineOffsets += range.end
        }
        newlineOffsets.sort()
        val newText = buildString(length + newlineOffsets.size) {
            var cursor = 0
            for (offset in newlineOffsets) {
                append(text, cursor, offset)
                append('\n')
                cursor = offset
            }
            append(text, cursor, text.length)
        }
        fun newlinesBefore(offset: Int, inclusive: Boolean): Int {
            var low = 0
            var high = newlineOffsets.size
            while (low < high) {
                val mid = (low + high) / 2
                if (newlineOffsets[mid] < offset || (inclusive && newlineOffsets[mid] == offset)) low = mid + 1 else high = mid
            }
            return low
        }
        // Annotations get split at the inserted newlines, so replacing their content later keeps the newlines
        val annotations = mutableListOf<AnnotatedString.Range<out AnnotatedString.Annotation>>()
        for (annotation in allAnnotations()) {
            if (annotation.start == annotation.end) {
                val offset = annotation.start + newlinesBefore(annotation.start, inclusive = true)
                annotations += annotation.copy(start = offset, end = offset)
                continue
            }
            var partStart = annotation.start
            var index = newlinesBefore(annotation.start, inclusive = true)
            while (true) {
                val partEnd = newlineOffsets.getOrNull(index)?.takeIf { it < annotation.end } ?: annotation.end
                annotations += annotation.copy(
                    start = partStart + newlinesBefore(partStart, inclusive = true),
                    end = partEnd + newlinesBefore(partEnd, inclusive = false),
                )
                if (partEnd == annotation.end) break
                partStart = partEnd
                while (index < newlineOffsets.size && newlineOffsets[index] == partEnd) index++
            }
        }
        return AnnotatedString(newText, annotations)
    }

    private fun AnnotatedString.allAnnotations(): List<AnnotatedString.Range<out AnnotatedString.Annotation>> {
        val annotations = mutableListOf<AnnotatedString.Range<out AnnotatedString.Annotation>>()
        flatMapAnnotations {
            annotations += it
            emptyList()
        }
        return annotations
    }

    fun AnnotatedString.replaceAnnotationContent(
        tag: String,
        predicate: (AnnotatedString.Range<String>) -> Boolean = { true },
        replacement: (content: AnnotatedString, annotation: String) -> AnnotatedString,
    ) = replaceAnnotationContent(
        annotationRanges = getStringAnnotations(tag, 0, text.length).filter(predicate),
        replacement = { content, _, annotation -> replacement(content, annotation) },
    )

    /**
     * Replaces the content of each of [annotationRanges], skipping ranges that overlap an earlier one.
     * Other annotations get clipped to the text that is kept.
     */
    fun <T> AnnotatedString.replaceAnnotationContent(
        annotationRanges: List<AnnotatedString.Range<T>>,
        replacement: (content: AnnotatedString, annotationKey: String, annotation: T) -> AnnotatedString,
    ): AnnotatedString {
        val replaced = mutableListOf<AnnotatedString.Range<T>>()
        for (range in annotationRanges.sortedWith(compareBy({ it.start }, { -it.end }))) {
            if (range.start >= (replaced.lastOrNull()?.end ?: 0)) replaced += range
        }
        if (replaced.isEmpty()) return this

        // Split every annotation into the parts outside and inside the replaced ranges
        val keptParts = mutableListOf<Pair<Int, AnnotatedString.Range<out AnnotatedString.Annotation>>>()
        val contentParts = List(replaced.size) { mutableListOf<AnnotatedString.Range<out AnnotatedString.Annotation>>() }
        for (annotation in allAnnotations()) {
            // Index of the first replaced range that ends after the annotation starts
            var index = replaced.binarySearch { if (it.end <= annotation.start) -1 else 1 }.let { -it - 1 }
            var cursor = annotation.start
            while (index < replaced.size && replaced[index].start < annotation.end) {
                val range = replaced[index]
                if (cursor < range.start) keptParts += index to annotation.copy(start = cursor, end = range.start)
                val contentStart = maxOf(annotation.start, range.start)
                val contentEnd = minOf(annotation.end, range.end)
                contentParts[index] += annotation.copy(start = contentStart - range.start, end = contentEnd - range.start)
                cursor = range.end
                index++
            }
            if (cursor < annotation.end || (annotation.start == annotation.end && cursor == annotation.start)) {
                keptParts += index to annotation.copy(start = cursor, end = annotation.end)
            }
        }

        val text = StringBuilder()
        val replacementAnnotations = mutableListOf<AnnotatedString.Range<out AnnotatedString.Annotation>>()
        // shifts[i] is how far the kept text between replaced ranges i - 1 and i moves
        val shifts = IntArray(replaced.size + 1)
        var cursor = 0
        replaced.forEachIndexed { index, range ->
            text.append(this.text, cursor, range.start)
            val content = AnnotatedString(this.text.substring(range.start, range.end), contentParts[index])
            val result = replacement(content, range.tag, range.item)
            val resultStart = text.length
            text.append(result.text)
            result.allAnnotations().mapTo(replacementAnnotations) {
                it.copy(start = it.start + resultStart, end = it.end + resultStart)
            }
            cursor = range.end
            shifts[index + 1] = text.length - cursor
        }
        text.append(this.text, cursor, this.text.length)
        val annotations = keptParts.map { (index, part) ->
            part.copy(start = part.start + shifts[index], end = part.end + shifts[index])
        } + replacementAnnotations
        return AnnotatedString(text.toString(), annotations)
    }
}
