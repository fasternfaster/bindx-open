package org.bindx.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceStatsTailTest {
    private class ByteStatsParcel : StatsParcelSink, StatsParcelSource {
        private var buffer = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN)
        private var writeLimit = 0

        override fun writeInt(value: Int) {
            buffer.putInt(value)
            writeLimit = buffer.position()
        }

        override fun writeLong(value: Long) {
            buffer.putLong(value)
            writeLimit = buffer.position()
        }

        override fun writeString(value: String?) {
            val bytes = (value ?: "").toByteArray(Charsets.UTF_8)
            buffer.putInt(bytes.size)
            buffer.put(bytes)
            writeLimit = buffer.position()
        }

        fun flipForRead(truncateTailBytes: Int = 0) {
            val bytes = ByteArray((writeLimit - truncateTailBytes).coerceAtLeast(0))
            buffer.position(0)
            buffer.get(bytes)
            buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            writeLimit = bytes.size
        }

        override fun dataAvail(): Int = buffer.remaining()

        override fun readInt(): Int = buffer.getInt()

        override fun readLong(): Long = buffer.getLong()

        override fun readString(): String? {
            val len = buffer.getInt()
            val bytes = ByteArray(len)
            buffer.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }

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
        assertEquals(0, stats.loadedContextTokens)
        assertEquals(false, stats.contextGrew)
    }

    @Test
    fun legacyParcelStoppingBeforeGrowTailReadsZeroAndFalse() {
        val stats = InferenceStats(
            finishReason = "STOP",
            promptTokens = 12,
            completionTokens = 8,
            apiTimings = true,
            loadedContextTokens = 4096,
            contextGrew = true,
        )
        val parcel = ByteStatsParcel()
        stats.writeToSink(parcel)
        // Drop the trailing 8 bytes (loadedContextTokens + contextGrew ints) to mimic an older parcel.
        parcel.flipForRead(truncateTailBytes = 8)

        val decoded = InferenceStats.readFromSource(parcel)
        assertEquals(12, decoded.promptTokens)
        assertEquals(8, decoded.completionTokens)
        assertTrue(decoded.apiTimings)
        assertEquals(0, decoded.loadedContextTokens)
        assertFalse(decoded.contextGrew)
    }

    @Test
    fun roundTripsLoadedContextTokensAndContextGrew() {
        val stats = InferenceStats(
            finishReason = "LENGTH",
            promptTokens = 512,
            completionTokens = 128,
            contextTokens = 640,
            loadedContextTokens = 4096,
            contextGrew = true,
        )
        val parcel = ByteStatsParcel()
        stats.writeToSink(parcel)
        parcel.flipForRead()

        val decoded = InferenceStats.readFromSource(parcel)
        assertEquals("LENGTH", decoded.finishReason)
        assertEquals(640, decoded.contextTokens)
        assertEquals(4096, decoded.loadedContextTokens)
        assertTrue(decoded.contextGrew)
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
