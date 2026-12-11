package com.beeper.android.messageformat.composer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.Ref
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.TextRange
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import com.beeper.android.messageformat.markdown.MatrixMarkdownParser
import com.beeper.android.messageformat.markdown.PastedEntity
import kotlinx.serialization.json.Json

internal const val ENTITIES_KEY = "com.beeper.android.messageformat.entities.v1"
internal const val ROOM_MENTION_KEY = "com.beeper.android.messageformat.room_mention.v1"

// Android passes the whole clip through one Binder transaction
private const val MAX_CLIP_DATA_LENGTH = 64 * 1024

private val json = Json { ignoreUnknownKeys = true }

/** A clip of composer [content]: its markdown as plain text, with its entities for pasting into a composer. */
fun composerClipEntry(content: MatrixMarkdownContent): ClipEntry {
    val entities = content.entities.takeIf { it.isNotEmpty() }
        ?.let { json.encodeToString(it) }
        ?.takeIf { it.length <= MAX_CLIP_DATA_LENGTH }
    return clipEntry(content.text, html = null, extras = entities?.let { mapOf(ENTITIES_KEY to it) }.orEmpty())
}

/**
 * A clip of a message: its plain [body] as the app shows it, with room mentions as the composer shows them, and its
 * [html], if it has any, which a composer pastes as markdown.
 * [roomMention] is whether the message mentions the room, so that a composer keeps such a mention.
 */
fun messageClipEntry(body: String, html: String?, roomMention: Boolean = false): ClipEntry =
    clipEntry(body, html?.takeIf { it.length <= MAX_CLIP_DATA_LENGTH }, mapOf(ROOM_MENTION_KEY to roomMention.toString()))

/**
 * What a composer pastes for this clip as markdown in what [parser] supports: a composer clip with its entities, or
 * a message clip from [messageClipEntry]. Null for any other clip, which is pasted as plain text.
 * Any app can write such a clip, so its entities go through [MatrixMarkdownParser.resolvePasted].
 */
fun ClipEntry.readComposerContent(
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean = true,
    resolveEntity: (PastedEntity) -> PastedEntity? = { it },
): MatrixMarkdownContent? {
    val content = readComposerEntities() ?: readMessage(parser) ?: return null
    return parser.resolvePasted(content, allowRoomMention, resolveEntity)
}

/**
 * What a composer pastes for this clip in place of [committed], the text that a keyboard pasted from it, if the clip
 * is formatted and [committed] is all of its text.
 */
internal fun ClipEntry.readCommittedPaste(
    committed: String,
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean,
    resolveEntity: (PastedEntity) -> PastedEntity?,
): MatrixMarkdownContent? {
    if (readText() != committed) return null
    return readComposerContent(parser, allowRoomMention, resolveEntity)
        ?.takeIf { it.entities.isNotEmpty() || it.text != committed }
}

private fun ClipEntry.readMessage(parser: MatrixMarkdownParser): MatrixMarkdownContent? {
    // Only clips from messageClipEntry carry this key, so only their HTML is known to be Matrix HTML
    val roomMention = readExtra(ROOM_MENTION_KEY)?.toBooleanStrictOrNull() ?: return null
    // Larger HTML than messageClipEntry writes would only slow down the paste, so its plain text is pasted instead
    val html = readHtml()?.takeIf { it.isNotBlank() && it.length <= MAX_CLIP_DATA_LENGTH }
    return runCatching {
        if (html != null) {
            parser.fromHtml(html, allowRoomMention = roomMention)
        } else {
            readText()?.let { parser.fromPlainText(it, allowRoomMention = roomMention) }
        }
    }.getOrNull()
}

private fun ClipEntry.readComposerEntities(): MatrixMarkdownContent? {
    val payload = readExtra(ENTITIES_KEY)?.takeIf { it.length <= MAX_CLIP_DATA_LENGTH } ?: return null
    val text = readText() ?: return null
    val entities = runCatching { json.decodeFromString<List<MatrixInlineEntity>>(payload) }.getOrNull() ?: return null
    // Entities that no longer fit the text mean that something else changed the clip
    return MatrixMarkdownContent(text, entities).takeIf { it.entities.size == entities.size }
}

internal expect fun clipEntry(text: String, html: String?, extras: Map<String, String>): ClipEntry

internal expect fun ClipEntry.readText(): String?

internal expect fun ClipEntry.readHtml(): String?

internal expect fun ClipEntry.readExtra(key: String): String?

/** [base], but with [transform] applied to each clip that is set. */
internal expect fun transformingClipboard(base: Clipboard, transform: (ClipEntry?) -> ClipEntry?): Clipboard

/** Pastes [readComposerContent] of a clip into [state], where the platform's paste allows it. */
internal expect fun Modifier.composerPaste(
    state: MatrixMarkdownTextFieldState,
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean,
    resolveEntity: (PastedEntity) -> PastedEntity?,
): Modifier

/**
 * Reads [readCommittedPaste] of the current clip, where keyboards can paste text that the field's paste doesn't see.
 * Null where they can't.
 */
@Composable
internal expect fun rememberCommittedPasteReader(
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean,
    resolveEntity: (PastedEntity) -> PastedEntity?,
): ((String) -> MatrixMarkdownContent?)?

/** The clipboard for the text field of [state], which adds the entities to what the field copies or cuts. */
@Composable
internal fun rememberComposerClipboard(state: MatrixMarkdownTextFieldState, renderer: ComposerRenderer): Clipboard {
    // Copying collapses the selection and cutting deletes the text before the field sets the clip
    val selected = remember(state) { Ref<Pair<MatrixMarkdownContent, TextRange>>() }
    LaunchedEffect(state) {
        snapshotFlow { state.content to state.selection }.collect { if (!it.second.collapsed) selected.value = it }
    }
    val base = LocalClipboard.current
    return remember(base, state, renderer) {
        transformingClipboard(base) { clip ->
            val (content, selection) = selected.value ?: return@transformingClipboard clip
            val copied = content.slice(selection)
            if (copied.entities.isEmpty()) return@transformingClipboard clip
            val render = renderer.render(content)
            val shown = render.displayText.text.substring(
                render.toDisplayOffset(selection.min),
                render.toDisplayOffset(selection.max),
            )
            // Only a clip of what the field showed selected is the field's copy
            if (clip?.readText() == shown) composerClipEntry(copied) else clip
        }
    }
}
