package com.beeper.android.messageformat.markdown.html

internal const val ASCII_PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

/** Punctuation as jetbrains-markdown reads it around delimiters, which leaves out symbols such as emoji. */
internal fun Char.isMarkdownPunctuation() = this in ASCII_PUNCTUATION || category in UNICODE_PUNCTUATION

private val UNICODE_PUNCTUATION = setOf(
    CharCategory.CONNECTOR_PUNCTUATION,
    CharCategory.DASH_PUNCTUATION,
    CharCategory.START_PUNCTUATION,
    CharCategory.END_PUNCTUATION,
    CharCategory.INITIAL_QUOTE_PUNCTUATION,
    CharCategory.FINAL_QUOTE_PUNCTUATION,
    CharCategory.OTHER_PUNCTUATION,
    CharCategory.MATH_SYMBOL,
)

private fun Char?.isBlankOrPunctuation() = this == null || isWhitespace() || isMarkdownPunctuation()

// CommonMark's rules for delimiter runs between the characters before and after them, null at a line's edges

private fun isLeftFlanking(before: Char?, after: Char?) =
    after != null && !after.isWhitespace() && (!after.isMarkdownPunctuation() || before.isBlankOrPunctuation())

private fun isRightFlanking(before: Char?, after: Char?) =
    before != null && !before.isWhitespace() && (!before.isMarkdownPunctuation() || after.isBlankOrPunctuation())

internal fun canOpen(delimiter: Char, before: Char?, after: Char?) = isLeftFlanking(before, after) &&
    (delimiter != '_' || !isRightFlanking(before, after) || before?.isMarkdownPunctuation() == true)

internal fun canClose(delimiter: Char, before: Char?, after: Char?) = isRightFlanking(before, after) &&
    (delimiter != '_' || !isLeftFlanking(before, after) || after?.isMarkdownPunctuation() == true)
