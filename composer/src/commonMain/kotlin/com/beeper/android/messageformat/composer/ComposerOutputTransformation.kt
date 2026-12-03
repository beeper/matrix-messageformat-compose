package com.beeper.android.messageformat.composer

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer

/**
 * Applies [render] of the text: its markdown formatting, and an [IMAGE_PLACEHOLDER] in place of each inline image's text.
 * Styling the output instead of the edited text keeps the formatting out of the undo history.
 */
internal class ComposerOutputTransformation(
    private val render: (CharSequence) -> ComposerRender,
) : OutputTransformation {

    override fun TextFieldBuffer.transformOutput() {
        val render = render(asCharSequence())
        // Replacing from the back keeps earlier offsets valid
        for (image in render.images.asReversed()) {
            replace(image.range.start, image.range.end, IMAGE_PLACEHOLDER.toString())
        }
        render.spanStyles.forEach {
            addStyle(it.item, render.toDisplayOffset(it.start), render.toDisplayOffset(it.end))
        }
        for (image in render.images) {
            val start = render.toDisplayOffset(image.range.start)
            addStyle(image.style, start, start + 1)
        }
    }
}
