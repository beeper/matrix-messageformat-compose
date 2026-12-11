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
import kotlinx.serialization.json.Json

private const val ENTITIES_KEY = "com.beeper.android.messageformat.entities.v1"
private const val ROOM_MENTION_KEY = "com.beeper.android.messageformat.room_mention.v1"
// The body for a composer, when other apps get it with its room mention renamed
private const val UNRENDERED_BODY_KEY = "com.beeper.android.messageformat.unrendered_body.v1"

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
 * A clip of a message: its plain [body] and its [html], if it has any, which a composer pastes as markdown.
 * [roomMention] is whether the message mentions the room, so that a composer keeps such a mention.
 * Other apps paste [renderedText], such as the body with its room mention shown as the app shows it.
 */
fun messageClipEntry(body: String, html: String?, roomMention: Boolean = false, renderedText: String = body): ClipEntry {
    val usableHtml = html?.takeIf { it.length <= MAX_CLIP_DATA_LENGTH }
    val storedBody = body.takeIf { usableHtml == null && renderedText != body && it.length <= MAX_CLIP_DATA_LENGTH }
    // Without HTML or the body, a composer could only paste the text that other apps get
    if (usableHtml == null && renderedText != body && storedBody == null) {
        return clipEntry(renderedText, html = null, extras = emptyMap())
    }
    val extras = buildMap {
        put(ROOM_MENTION_KEY, roomMention.toString())
        if (storedBody != null) put(UNRENDERED_BODY_KEY, storedBody)
    }
    return clipEntry(renderedText, usableHtml, extras)
}

/**
 * What a composer pastes for this clip as markdown in what [parser] supports: a composer clip with its entities, or
 * a message clip from [messageClipEntry]. Null for any other clip, which is pasted as plain text.
 * Room mentions are kept only if [allowRoomMention], such as when the user may mention the room.
 */
fun ClipEntry.readComposerContent(parser: MatrixMarkdownParser, allowRoomMention: Boolean = true): MatrixMarkdownContent? {
    readComposerEntities()?.let { content ->
        return if (allowRoomMention) content
        else MatrixMarkdownContent(content.text, content.entities.filter { it !is MatrixInlineEntity.RoomMention })
    }
    // Other apps' HTML can rely on CSS, such as code that keeps its indentation only through white-space
    val roomMention = (readExtra(ROOM_MENTION_KEY)?.toBooleanStrictOrNull() ?: return null) && allowRoomMention
    val html = readHtml()?.takeIf { it.isNotBlank() }
    return runCatching {
        if (html != null) {
            parser.fromHtml(html, allowRoomMention = roomMention)
        } else {
            (readExtra(UNRENDERED_BODY_KEY) ?: readText())?.let { parser.fromPlainText(it, allowRoomMention = roomMention) }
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
): Modifier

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
