package com.beeper.android.messageformat.composer

import android.content.ClipData
import android.os.PersistableBundle
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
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
    transformation: InputTransformation?,
): Modifier =
    contentReceiver { content ->
        val pasted = content.takeIf { it.source == TransferableContent.Source.Clipboard }
            ?.clipEntry?.readComposerContent(parser, allowRoomMention, resolveEntity)
            ?: return@contentReceiver content
        state.insertContent(pasted, state.selection, transformation)
        null
    }
