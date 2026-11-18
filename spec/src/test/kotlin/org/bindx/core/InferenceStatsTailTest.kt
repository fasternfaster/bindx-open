package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Test

class InferenceStatsTailTest {
    @Test
    fun newFieldsDefaultToZero() {
        val stats = InferenceStats(promptTokens = 3, completionTokens = 4)
        assertEquals(0, stats.contextTokens)
        assertEquals(0L, stats.prefillMs)
        assertEquals(0, stats.imageCount)
        assertEquals(0, stats.imageTokens)
        assertEquals(0L, stats.imagePreprocessMs)
        assertEquals(0L, stats.imageEncodeMs)
        assertEquals("", stats.backend)
        assertEquals(0, stats.audioCount)
        assertEquals(0L, stats.audioMs)
        assertEquals(0, stats.audioTokens)
        assertEquals(0L, stats.audioEncodeMs)
        assertEquals(0L, stats.peakRssKb)
        assertEquals(0L, stats.generationMs)
        assertEquals("", stats.toolCallsJson)
        assertEquals(false, stats.apiTimings)
    }

    @Test
    fun omittedStringTailReadsEmpty() {
        assertEquals("", readOptionalString(0) { "GPU" })
        assertEquals("", readOptionalString(3) { "GPU" })
        assertEquals("GPU", readOptionalString(4) { "GPU" })
        assertEquals("", readOptionalString(8) { null })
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
