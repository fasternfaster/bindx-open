package org.bindx.core

import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameMemoryHelperTest {
    @Test
    fun testAttachAndMapCompressedJpeg() {
        val fakeJpegBytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
        )
        val buf = ByteBuffer.allocateDirect(fakeJpegBytes.size)
        buf.put(fakeJpegBytes)
        buf.flip()

        val req = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = "analyze photo",
            modality = Modality.VISION,
        )

        val attached = FrameMemoryHelper.attachCompressed(req, buf, 1024, 768, FrameMemoryHelper.FORMAT_JPEG)
        assertTrue(attached.frameMemory != null)

        FrameMemoryHelper.map(attached.frameMemory!!).use { frame ->
            assertEquals(1024, frame.width)
            assertEquals(768, frame.height)
            assertEquals(FrameMemoryHelper.FORMAT_JPEG, frame.format)
            assertEquals(fakeJpegBytes.size, frame.pixels.remaining())
            assertTrue(frame.pixels.isDirect)
            val mappedBytes = ByteArray(frame.pixels.remaining())
            frame.pixels.get(mappedBytes)
            assertEquals(0xFF.toByte(), mappedBytes[0])
            assertEquals(0xD8.toByte(), mappedBytes[1])
            assertEquals(0xFF.toByte(), mappedBytes[2])
        }
    }

    @Test
    fun testAttachAndMapRgba8888() {
        val rgba = ByteBuffer.allocateDirect(16) // 2x2 = 4 pixels * 4 bytes
        for (i in 0 until 16) rgba.put(i.toByte())
        rgba.flip()

        val req = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = "raw frame",
            modality = Modality.VISION,
        )

        val attached = FrameMemoryHelper.attach(req, rgba, 2, 2)
        FrameMemoryHelper.map(attached.frameMemory!!).use { frame ->
            assertEquals(2, frame.width)
            assertEquals(2, frame.height)
            assertEquals(FrameMemoryHelper.FORMAT_RGBA_8888, frame.format)
            assertEquals(16, frame.pixels.remaining())
        }
    }

    @Test
    fun testMapWithoutDiscard() {
        val rgba = ByteBuffer.allocateDirect(16)
        for (i in 0 until 16) rgba.put(i.toByte())
        rgba.flip()

        val req = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = "persist frame test",
            modality = Modality.VISION,
        )

        val attached = FrameMemoryHelper.attach(req, rgba, 2, 2)
        val memory = attached.frameMemory!!

        // First map with closeOnRelease = false preserves region
        FrameMemoryHelper.map(memory, closeOnRelease = false).use { frame1 ->
            assertEquals(2, frame1.width)
            assertEquals(2, frame1.height)
            assertEquals(16, frame1.pixels.remaining())
        }

        // Second map succeeds because memory was not discarded
        FrameMemoryHelper.map(memory, closeOnRelease = true).use { frame2 ->
            assertEquals(2, frame2.width)
            assertEquals(2, frame2.height)
            assertEquals(16, frame2.pixels.remaining())
        }
    }
    @Test
    fun borderMaskMarksOnlyTheBorder() {
        val m = FrameMemoryHelper.borderMask(8, 6, 2, 1, 1, 2)
        assertEquals(8 * 6 * 4, m.remaining())
        fun v(x: Int, y: Int) = m.get((y * 8 + x) * 4).toInt() and 0xFF
        assertEquals(255, v(0, 3)); assertEquals(255, v(1, 3)); assertEquals(0, v(2, 3))
        assertEquals(0, v(6, 3)); assertEquals(255, v(7, 3))
        assertEquals(255, v(4, 0)); assertEquals(0, v(4, 1)); assertEquals(0, v(4, 3)); assertEquals(255, v(4, 4))
        assertEquals(255, m.get(3).toInt() and 0xFF)
    }

    @Test
    fun maskRidesOnMaskMemory() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        val withMask = FrameMemoryHelper.attachMask(req, FrameMemoryHelper.borderMask(4, 4, 1, 1, 1, 1), 4, 4)
        assertEquals(null, withMask.frameMemory)
        FrameMemoryHelper.map(withMask.maskMemory!!).use { assertEquals(4, it.width) }
        val png = byteArrayOf(1, 2, 3)
        val withPng = FrameMemoryHelper.attachCompressed(req, png, 4, 4, FrameMemoryHelper.FORMAT_PNG)
        FrameMemoryHelper.map(withPng.frameMemory!!).use { assertEquals(FrameMemoryHelper.FORMAT_PNG, it.format); assertEquals(3, it.pixels.remaining()) }
    }
}