@file:OptIn(ExperimentalComposeUiApi::class)

package com.beeper.android.messageformat.composer

import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.Ref
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalLocalization
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.asAwtTransferable
import com.beeper.android.messageformat.markdown.MatrixMarkdownParser
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable

private fun extraFlavor(key: String) = DataFlavor("application/x-$key;class=java.lang.String")

private class ClipTransferable(text: String, private val data: Map<DataFlavor, String>) : Transferable {
    private val plainText = StringSelection(text)

    override fun getTransferDataFlavors() = plainText.transferDataFlavors + data.keys

    override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in data || plainText.isDataFlavorSupported(flavor)

    override fun getTransferData(flavor: DataFlavor): Any = data[flavor] ?: plainText.getTransferData(flavor)
}

internal actual fun clipEntry(text: String, html: String?, extras: Map<String, String>): ClipEntry {
    val data = buildMap {
        if (html != null) put(DataFlavor.fragmentHtmlFlavor, html)
        extras.forEach { (key, value) -> put(extraFlavor(key), value) }
    }
    return ClipEntry(if (data.isEmpty()) StringSelection(text) else ClipTransferable(text, data))
}

private fun ClipEntry.readString(flavor: DataFlavor): String? = asAwtTransferable
    ?.takeIf { it.isDataFlavorSupported(flavor) }
    ?.let { runCatching { it.getTransferData(flavor) as? String }.getOrNull() }

internal actual fun ClipEntry.readText(): String? = readString(DataFlavor.stringFlavor)

internal actual fun ClipEntry.readHtml(): String? =
    sequenceOf(DataFlavor.fragmentHtmlFlavor, DataFlavor.selectionHtmlFlavor, DataFlavor.allHtmlFlavor)
        .firstNotNullOfOrNull { readString(it) }

internal actual fun ClipEntry.readExtra(key: String): String? = readString(extraFlavor(key))

internal actual fun transformingClipboard(base: Clipboard, transform: (ClipEntry?) -> ClipEntry?): Clipboard =
    object : Clipboard {
        override suspend fun getClipEntry() = base.getClipEntry()
        override suspend fun setClipEntry(clipEntry: ClipEntry?) = base.setClipEntry(transform(clipEntry))

        // The text field reads the AWT clipboard from here to decide whether it can paste
        @Suppress("DEPRECATION")
        @Deprecated("Use platform-specific extension to get platform reference")
        override val nativeClipboard: NativeClipboard get() = base.nativeClipboard
    }

// Compose Desktop fails a paste into a field with a content receiver, as it has no ClipEntry.clipMetadata,
// so the context menu's Paste item is replaced instead, for clips that paste as composer content
@Composable
internal actual fun Modifier.composerPaste(
    state: MatrixMarkdownTextFieldState,
    parser: MatrixMarkdownParser,
    allowRoomMention: Boolean,
): Modifier {
    val label = LocalLocalization.current.paste
    // Builders run before filters each time the menu opens, so this is current when the filter reads it
    val replacesPaste = remember { Ref<Boolean>() }
    fun readContent() = runCatching { Toolkit.getDefaultToolkit().systemClipboard.getContents(null) }.getOrNull()
        ?.let { ClipEntry(it).readComposerContent(parser, allowRoomMention) }
    return appendTextContextMenuComponents {
        val shown = readContent()
        replacesPaste.value = shown != null
        if (shown != null) {
            item(MatrixMarkdownTextFieldDefaults.FormattedPasteKey, label) {
                state.insertContent(readContent() ?: shown)
                close()
            }
        }
    }.filterTextContextMenuComponents { it.key != TextContextMenuKeys.PasteKey || replacesPaste.value != true }
}
