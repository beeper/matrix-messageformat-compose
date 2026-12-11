package com.beeper.android.messageformat.composer

import android.content.ClipData
import android.os.PersistableBundle
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import com.beeper.android.messageformat.markdown.MatrixMarkdownParser
import com.beeper.android.messageformat.markdown.PastedEntity

internal actual fun clipEntry(text: String, html: String?, extras: Map<String, String>): ClipEntry {
    val clip = if (html != null) ClipData.newHtmlText(null, text, html) else ClipData.newPlainText(null, text)
    if (extras.isNotEmpty()) {
        clip.description.extras = PersistableBundle().apply { extras.forEach { (key, value) -> putString(key, value) } }
    }
    return ClipEntry(clip)
}

private val ClipEntry.singleItem: ClipData.Item? get() = clipData.takeIf { it.itemCount == 1 }?.getItemAt(0)

internal actual fun ClipEntry.readText(): String? = singleItem?.text?.toString()

internal actual fun ClipEntry.readHtml(): String? = singleItem?.htmlText

internal actual fun ClipEntry.readExtra(key: String): String? =
    clipData.description.extras?.getString(key)?.takeIf { clipData.itemCount == 1 }

internal actual fun transformingClipboard(base: Clipboard, transform: (ClipEntry?) -> ClipEntry?): Clipboard =
    // The text field reads the native clipboard of an AndroidClipboard to decide whether it can paste
    if (base is AndroidClipboard) {
        object : AndroidClipboard {
            override val clipboardManager get() = base.clipboardManager
            override suspend fun getClipEntry() = base.getClipEntry()
            override suspend fun setClipEntry(clipEntry: ClipEntry?) = base.setClipEntry(transform(clipEntry))
        }
    } else {
        object : Clipboard {
            override suspend fun getClipEntry() = base.getClipEntry()
            override suspend fun setClipEntry(clipEntry: ClipEntry?) = base.setClipEntry(transform(clipEntry))
        }
    }

internal actual fun Modifier.composerPaste(
    state: MatrixMarkdownTextFieldState,
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean,
    resolveEntity: (PastedEntity) -> PastedEntity?,
): Modifier =
    contentReceiver { content ->
        val pasted = content.takeIf { it.source == TransferableContent.Source.Clipboard }
            ?.clipEntry?.readComposerContent(parser, allowRoomMention, resolveEntity)
            ?: return@contentReceiver content
        state.insertContent(pasted)
        null
    }

@Composable
internal actual fun rememberCommittedPasteReader(
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean,
    resolveEntity: (PastedEntity) -> PastedEntity?,
): ((String) -> MatrixMarkdownContent?)? {
    val clipboardManager = (LocalClipboard.current as? AndroidClipboard)?.clipboardManager ?: return null
    val currentAllowRoomMention by rememberUpdatedState(allowRoomMention)
    val currentResolveEntity by rememberUpdatedState(resolveEntity)
    return remember(clipboardManager, parser) {
        { committed ->
            // Swiped words are committed like a paste, and reading another app's clip shows a toast, so only the
            // description is read for those
            val extras = clipboardManager.primaryClipDescription?.extras
            if (extras != null && (extras.containsKey(ENTITIES_KEY) || extras.containsKey(ROOM_MENTION_KEY))) {
                clipboardManager.primaryClip?.let(::ClipEntry)
                    ?.readCommittedPaste(committed, parser, currentAllowRoomMention, currentResolveEntity)
            } else {
                null
            }
        }
    }
}
