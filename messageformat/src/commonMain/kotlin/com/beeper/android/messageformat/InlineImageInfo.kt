package com.beeper.android.messageformat

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.Serializable
import org.jsoup.nodes.Element
import kotlin.math.roundToInt
import kotlin.ranges.coerceIn

/**
 * Metadata of expected inline images.
 */
@Serializable
data class InlineImageInfo(
    /** The mxc URL of the inline image */
    val uri: String,
    /** Whether the data-mx-emoticon attribute is set (value doesn't matter) via MSC-2545 */
    val isEmote: Boolean,
    /** Desired width */
    val width: Int?,
    /** Desired height */
    val height: Int?,
    /** Shortcode for custom emotes */
    val title: String?,
    /** Description */
    val alt: String?,
) {
    companion object {
        /** The inline image that an `img` [element] describes. */
        fun fromElement(element: Element) = InlineImageInfo(
            uri = element.attr("src"),
            isEmote = element.hasAttr("data-mx-emoticon"),
            width = element.attr("width").toIntOrNull(),
            height = element.attr("height").toIntOrNull(),
            title = element.attr("title").takeIf(String::isNotBlank),
            alt = element.attr("alt").takeIf(String::isNotBlank),
        )
    }

    /** The key of this image in [MatrixBodyParseResult.inlineImages]. */
    val id: String
        get() = MatrixBodyAnnotations.INLINE_IMAGE_PREFIX + uri

    /** Desired width / height, if both are known */
    val ratio: Float?
        get() {
            val w = width?.takeIf { it > 0 } ?: return null
            val h = height?.takeIf { it > 0 } ?: return null
            return w.toFloat() / h
        }

    /**
     * A custom emote's shortcode: from its [title], as the Matrix spec sends it, unless its [alt] is wrapped in
     * colons like a shortcode, as mautrix's markdown convention sends it. Null for other images.
     */
    val emoteShortcode: String?
        get() {
            if (!isEmote) return null
            val shortcodeAlt = alt?.takeIf { it.length > 2 && it.startsWith(':') && it.endsWith(':') }
            return (shortcodeAlt ?: title)?.removeSurrounding(":")?.takeIf { it.isNotBlank() }
        }

    /** What to show in place of a custom emote: its [emoteShortcode] as `:shortcode:`. */
    val emoteFallbackText: String?
        get() = emoteShortcode?.let { ":$it:" }

    /** What to show in place of this image when it can't be drawn. */
    val fallbackText: String
        get() = emoteFallbackText ?: alt ?: title ?: if (isEmote) "[emote]" else "[IMG]"

    fun placeholder(
        defaultHeight: TextUnit,
        minWidthSp: Int,
        maxWidthSp: Int,
        minHeightSp: Int,
        maxHeightSp: Int,
        placeholderVerticalAlign: PlaceholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
    ): Placeholder {
        return if (isEmote || (width == null && height == null)) {
            Placeholder(defaultHeight, defaultHeight, placeholderVerticalAlign)
        } else {
            Placeholder(
                width = (width ?: height)?.coerceIn(minWidthSp, maxWidthSp)?.sp ?: defaultHeight,
                height = (height ?: width)?.coerceIn(minHeightSp, maxHeightSp)?.sp ?: defaultHeight,
                placeholderVerticalAlign = placeholderVerticalAlign,
            )
        }
    }
}

/**
 * Maps [InlineImageInfo] to actual [InlineTextContent] for use with Text composables,
 * when provided client-specific rendering instructions for each inline image.
 */
fun Map<String, InlineImageInfo>.toInlineContent(
    density: Density,
    defaultHeight: TextUnit,
    minWidth: Dp = 16.dp,
    maxWidth: Dp = 256.dp,
    minHeight: Dp = 16.dp,
    maxHeight: Dp = 256.dp,
    actualImageSizes: Map<String, IntSize> = emptyMap(),
    placeholderVerticalAlign: PlaceholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
    drawContent: @Composable (InlineImageInfo, Modifier) -> Unit
) = mapValues { (_, info) ->
    val rawSize = actualImageSizes[info.uri]?.takeIf { it.width > 0 && it.height > 0 }
    // Actual image size wins over the declared one, in case the event's attributes are wrong
    val emoteRatio = if (info.isEmote) {
        rawSize?.let { it.width.toFloat() / it.height } ?: info.ratio
    } else {
        null
    }
    val emoteRenderSize = emoteRatio?.let { ratio ->
        val renderHeight = density.run { defaultHeight.toDp() }.coerceIn(minHeight, maxHeight)
        val renderWidth = (renderHeight * ratio).coerceIn(minWidth, maxWidth)
        renderWidth to renderHeight
    }
    val placeholder = if (emoteRenderSize != null) {
        Placeholder(
            width = density.run { emoteRenderSize.first.toSp() },
            height = density.run { emoteRenderSize.second.toSp() },
            placeholderVerticalAlign = placeholderVerticalAlign,
        )
    } else if (rawSize != null && !info.isEmote) {
        val ratio = rawSize.width.toFloat() / rawSize.height
        var renderWidth = (info.width ?: rawSize.width).dp.coerceIn(minWidth, maxWidth)
        var renderHeight = (info.height ?: rawSize.height).dp.coerceIn(minHeight, maxHeight)
        if (renderHeight.value < rawSize.height) {
            renderWidth = (renderHeight * ratio).coerceAtMost(maxWidth)
        } else if (renderWidth.value < rawSize.width) {
            renderHeight = (renderWidth / ratio).coerceAtMost(maxHeight)
        } else if (info.width != null && info.height != null) {
            // Still do sanity recalculation to correct possible wrong image ratios
            renderWidth = (renderHeight * ratio).coerceAtMost(maxWidth)
        }
        Placeholder(
            width = density.run { renderWidth.toSp() },
            height = density.run { renderHeight.toSp() },
            placeholderVerticalAlign = placeholderVerticalAlign,
        )
    } else {
        info.placeholder(
            defaultHeight = defaultHeight,
            minWidthSp = density.run { minWidth.toSp().value }.roundToInt(),
            maxWidthSp = density.run { maxWidth.toSp().value }.roundToInt(),
            minHeightSp = density.run { minHeight.toSp().value }.roundToInt(),
            maxHeightSp = density.run { maxHeight.toSp().value }.roundToInt(),
            placeholderVerticalAlign = placeholderVerticalAlign,
        )
    }
    InlineTextContent(placeholder) {
        val modifier = when {
            emoteRenderSize != null -> Modifier.size(emoteRenderSize.first, emoteRenderSize.second)
            info.isEmote -> Modifier.height(density.run { defaultHeight.toDp() })
            info.width != null && info.height != null -> Modifier.size(
                info.width.spAsDp(density).coerceIn(minWidth, maxWidth),
                info.height.spAsDp(density).coerceIn(minHeight, maxHeight)
            )
            info.width != null -> Modifier.width(info.width.spAsDp(density).coerceIn(minWidth, maxWidth))
            info.height != null -> Modifier.height(info.height.spAsDp(density).coerceIn(minHeight, maxHeight))
            else -> Modifier.sizeIn(
                minWidth = minWidth,
                maxWidth = maxWidth,
                minHeight = minHeight,
                maxHeight = maxHeight,
            )
        }
        drawContent(info, modifier)
    }
}

/** Treat this Int as SP but calculate it to DP */
private fun Int.spAsDp(density: Density) = density.run { this@spAsDp.sp.toDp() }
