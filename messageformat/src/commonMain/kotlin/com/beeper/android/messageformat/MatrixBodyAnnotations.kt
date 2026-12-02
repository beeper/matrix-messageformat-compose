package com.beeper.android.messageformat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * String annotation tag names that are applied in the first processing pass,
 * in order to do further post processing later.
 */
object MatrixBodyAnnotations {
    const val HEADING = "mx:HEADING"
    const val USER_MENTION = "mx:USER_MENTION"
    const val ROOM_MENTION = "mx:ROOM_MENTION"
    const val ROOM_LINK = "mx:ROOM_LINK"
    const val MESSAGE_LINK = "mx:MESSAGE_LINK"
    const val WEB_LINK = "mx:WEB_LINK"
    const val MAIL_ADDRESS = "mx:MAIL_ADDRESS"
    const val BLOCK_QUOTE = "mx:BLOCK_QUOTE"
    const val UNORDERED_LIST = "mx:UNORDERED_LIST"
    const val UNORDERED_LIST_ITEM = "mx:UNORDERED_LIST_ITEM"
    const val ORDERED_LIST = "mx:ORDERED_LIST"
    const val ORDERED_LIST_ITEM = "mx:ORDERED_LIST_ITEM"
    const val INLINE_CODE = "mx:INLINE_CODE"
    const val BLOCK_CODE = "mx:BLOCK_CODE"
    const val BLOCK_CODE_LINE = "mx:BLOCK_CODE_LINE"
    const val SPAN = "mx:SPAN"
    const val DETAILS_SUMMARY = "mx:DETAILS_SUMMARY"
    const val DETAILS_CONTENT = "mx:DETAILS_CONTENT"
    const val TABLE = "mx:TABLE"
    const val HORIZONTAL_RULE = "mx:HR"
    const val INLINE_IMAGE = "mx:IMG"
    const val INLINE_IMAGE_PREFIX = "mx:IMG:"
    const val INLINE_TABLE_PREFIX = "mx:TABLE:"
    const val INLINE_CODE_BLOCK_PREFIX = "mx:CODE:"
    const val CLICK_TO_REVEAL = "mx:CLICK_TO_REVEAL"
    /** Markup characters of a formatting syntax, e.g. markdown delimiters, when the source is shown unrendered. */
    const val SYNTAX_MARKER = "mx:SYNTAX_MARKER"
}

/**
 * Holder of supported attributes in Matrix span tags.
 */
@Serializable
data class SpanAttributes(
    val fgColor: Int?,
    val bgColor: Int?,
    val isSpoiler: Boolean,
    val revealId: Int,
)

@Serializable
data class ListItemAttributes(
    val depth: Int,
    val bullet: String? = null,
)

/** The innermost indented block (block quote or list item) around a heading or details tag. */
@Serializable
data class BlockIndention(
    val tag: String,
    val depth: Int,
    val bullet: String? = null,
)

@Serializable
data class HeadingAttributes(
    /** The HTML tag, h1 to h6. */
    val tag: String,
    val indention: BlockIndention? = null,
)

@Serializable
data class DetailsAttributes(
    val revealId: Int,
    val indention: BlockIndention? = null,
)

internal fun String.toDetailsAttributesOrNull(): DetailsAttributes? =
    runCatching { Json.decodeFromString<DetailsAttributes>(this) }.getOrNull()

/** Holders of parsed matrix.to links. */
@Serializable
sealed interface MatrixToLink {
    val rawUrl: String
    @Serializable
    data class UserMention(val userId: String, override val rawUrl: String, val isAutoLink: Boolean, val action: String? = null) : MatrixToLink
    @Serializable
    data class RoomLink(val roomId: String, val via: List<String>?, override val rawUrl: String, val action: String? = null) : MatrixToLink
    @Serializable
    data class MessageLink(val roomId: String, val messageId: String, val via: List<String>?, override val rawUrl: String, val action: String? = null) : MatrixToLink
}
