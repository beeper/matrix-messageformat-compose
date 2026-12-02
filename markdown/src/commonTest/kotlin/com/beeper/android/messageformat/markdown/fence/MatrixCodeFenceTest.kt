package com.beeper.android.messageformat.markdown.fence

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.test.assertTrue

class MatrixCodeFenceTest {
    @Test
    fun longTildeRunWithBacktickIsRejectedQuickly() {
        val line = "~".repeat(100_000) + "`"
        val duration = measureTime { assertNull(MatrixCodeFence.opening(line)) }
        assertTrue(duration < 1.seconds, "took $duration")
    }

    @Test
    fun openingKeepsDelimiterAndInfo() {
        val tilde = MatrixCodeFence.opening("   ~~~~ kotlin ~x")!!
        assertEquals("~~~~", tilde.delimiter)
        assertEquals(" kotlin ~x", tilde.info)
        val backtick = MatrixCodeFence.opening("```kotlin")!!
        assertEquals("```", backtick.delimiter)
        assertEquals("kotlin", backtick.info)
        assertNull(MatrixCodeFence.opening("    ~~~"))
        assertNull(MatrixCodeFence.opening("``"))
    }
}
