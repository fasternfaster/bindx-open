package org.bindx.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRingMemoryHelperTest {

    @Test
    fun testCreateAndMapReadWrite() {
        val memory = AudioRingMemoryHelper.createRegion()
        AudioRingMemoryHelper.mapReadWrite(memory).use { mapped ->
            assertTrue(mapped.byteBuffer.isDirect)
            assertEquals(AudioRingMemoryHelper.BUFFER_SIZE, mapped.byteBuffer.capacity())
        }
        AudioRingMemoryHelper.discard(memory)
    }

    @Test
    fun testCircularWriteAndReadWithoutWrap() {
        val memory = AudioRingMemoryHelper.createRegion()
        AudioRingMemoryHelper.mapReadWrite(memory).use { mapped ->
            val testData = byteArrayOf(10, 20, 30, 40, 50)
            val newWriteOffset = AudioRingMemoryHelper.writeCircular(
                buffer = mapped.byteBuffer,
                pcmData = testData,
                writeOffset = 0L,
            )
            assertEquals(5L, newWriteOffset)

            val dest = ByteArray(5)
            val newReadOffset = AudioRingMemoryHelper.readCircular(
                buffer = mapped.byteBuffer,
                dest = dest,
                length = 5,
                readOffset = 0L,
            )
            assertEquals(5L, newReadOffset)
            assertArrayEquals(testData, dest)
        }
        AudioRingMemoryHelper.discard(memory)
    }

    @Test
    fun testCircularWriteAndReadAcrossWrapBoundary() {
        val capacity = 64 // Use small capacity to test boundary wrap easily
        val memory = AudioRingMemoryHelper.createRegion(capacity)
        AudioRingMemoryHelper.mapReadWrite(memory).use { mapped ->
            // Write 50 bytes starting at offset 0
            val initial = ByteArray(50) { it.toByte() }
            var writeOffset = AudioRingMemoryHelper.writeCircular(
                buffer = mapped.byteBuffer,
                pcmData = initial,
                writeOffset = 0L,
                bufferCapacity = capacity,
            )
            assertEquals(50L, writeOffset)

            // Now write 30 bytes starting at offset 50 (will wrap around at 64: 14 at end, 16 at start)
            val wrappedData = ByteArray(30) { (it + 100).toByte() }
            writeOffset = AudioRingMemoryHelper.writeCircular(
                buffer = mapped.byteBuffer,
                pcmData = wrappedData,
                writeOffset = writeOffset,
                bufferCapacity = capacity,
            )
            assertEquals(80L, writeOffset)

            // Read the 30 bytes from offset 50
            val dest = ByteArray(30)
            val readOffset = AudioRingMemoryHelper.readCircular(
                buffer = mapped.byteBuffer,
                dest = dest,
                length = 30,
                readOffset = 50L,
                bufferCapacity = capacity,
            )
            assertEquals(80L, readOffset)
            assertArrayEquals(wrappedData, dest)
        }
        AudioRingMemoryHelper.discard(memory)
    }

    @Test
    fun testReadCircularToFloats() {
        val memory = AudioRingMemoryHelper.createRegion()
        AudioRingMemoryHelper.mapReadWrite(memory).use { mapped ->
            // 16-bit PCM little-endian:
            // 0 -> 0x0000 -> 0.0f
            // 32767 -> 0xFF7F -> ~1.0f
            // -32768 -> 0x0080 -> -1.0f
            val pcmBytes = byteArrayOf(
                0x00, 0x00,
                0xFF.toByte(), 0x7F,
                0x00, 0x80.toByte(),
            )
            AudioRingMemoryHelper.writeCircular(
                buffer = mapped.byteBuffer,
                pcmData = pcmBytes,
                writeOffset = 0L,
            )

            val (floats, newOffset) = AudioRingMemoryHelper.readCircularToFloats(
                buffer = mapped.byteBuffer,
                readOffset = 0L,
                length = pcmBytes.size,
            )
            assertEquals(6L, newOffset)
            assertEquals(3, floats.size)
            assertEquals(0.0f, floats[0], 0.0001f)
            assertEquals(32767f / 32768.0f, floats[1], 0.0001f)
            assertEquals(-1.0f, floats[2], 0.0001f)
        }
        AudioRingMemoryHelper.discard(memory)
    }
}
