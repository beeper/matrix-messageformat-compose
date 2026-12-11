package com.beeper.android.messageformat.markdown

/** An [entity] pasted into a composer, which shows it as [text]. The position of [entity] doesn't matter. */
data class PastedEntity(val entity: MatrixInlineEntity, val text: String)
