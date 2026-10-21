package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Test

class InferenceStatsTailTest {
    @Test
    fun newFieldsDefaultToZero() {
        val stats = InferenceStats(promptTokens = 3, completionTokens = 4)
        assertEquals(0, stats.contextTokens)
        assertEquals(0L, stats.prefillMs)
    }

    @Test
    fun omittedTailReadsZero() {
        assertEquals(0, readOptionalInt(0) { 9 })
        assertEquals(0, readOptionalInt(3) { 9 })
        assertEquals(9, readOptionalInt(4) { 9 })
        assertEquals(0L, readOptionalLong(0) { 11L })
        assertEquals(0L, readOptionalLong(7) { 11L })
        assertEquals(11L, readOptionalLong(8) { 11L })
    }
}
