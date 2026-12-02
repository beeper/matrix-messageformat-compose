package com.beeper.android.messageformat

/**
 * Metadata for rendering tables as inline text content.
 */
data class InlineTableInfo(
    val rows: List<TableRowInfo>,
    val caption: MatrixBodyParseResult? = null,
    val indentionDepth: Int = 0,
    /** Whether rows or cells beyond the table size limits were dropped. */
    val isTruncated: Boolean = false,
)

data class TableRowInfo(
    val cells: List<TableCellInfo>,
)

data class TableCellInfo(
    val isHeader: Boolean,
    val content: MatrixBodyParseResult,
)

internal expect fun defaultTableFallback(table: InlineTableInfo): String
