package org.bindx.core

import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

        val attached = FrameMemoryHelper.attachFrames(
            req,
            listOf(FrameMemoryHelper.FrameInput(buf, 1024, 768, FrameMemoryHelper.FORMAT_JPEG)),
        )
        assertEquals(1, attached.frameMemories.size)

        FrameMemoryHelper.map(attached.frameMemories.single()).use { frame ->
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

        val attached = FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(rgba, 2, 2)))
        FrameMemoryHelper.map(attached.frameMemories.single()).use { frame ->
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

        val attached = FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(rgba, 2, 2)))
        val memory = attached.frameMemories.single()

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
        assertTrue(withMask.frameMemories.isEmpty())
        FrameMemoryHelper.map(withMask.maskMemory!!).use { assertEquals(4, it.width) }
        val png = byteArrayOf(1, 2, 3)
        val withPng = FrameMemoryHelper.attachFrames(
            req,
            listOf(FrameMemoryHelper.FrameInput(png, 4, 4, FrameMemoryHelper.FORMAT_PNG)),
        )
        FrameMemoryHelper.map(withPng.frameMemories.single()).use { assertEquals(FrameMemoryHelper.FORMAT_PNG, it.format); assertEquals(3, it.pixels.remaining()) }
    }

    private fun jpeg(size: Int, fill: Int): FrameMemoryHelper.FrameInput =
        FrameMemoryHelper.FrameInput(ByteArray(size) { fill.toByte() }, 64 + fill, 48, FrameMemoryHelper.FORMAT_JPEG)

    @Test
    fun threeFramesKeepOrderAndOwnHeaders() {
        val req = InferenceRequest(requestId = "r", prompt = "same face?", modality = Modality.VISION)
        val attached = FrameMemoryHelper.attachFrames(req, listOf(jpeg(10, 1), jpeg(20, 2), jpeg(30, 3)))
        assertEquals(3, attached.frameMemories.size)
        FrameMemoryHelper.mapAll(attached.frameMemories).use { frames ->
            assertEquals(3, frames.size)
            for (i in 0 until 3) {
                assertEquals(64 + i + 1, frames[i].width)
                assertEquals(48, frames[i].height)
                assertEquals(FrameMemoryHelper.FORMAT_JPEG, frames[i].format)
                assertEquals(10 * (i + 1), frames[i].pixels.remaining())
                assertEquals((i + 1).toByte(), frames[i].pixels.get(0))
            }
        }
    }

    @Test
    fun tenFramesAreAcceptedAndElevenAreRefused() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        val ten = FrameMemoryHelper.attachFrames(req, List(10) { jpeg(8, 1) })
        assertEquals(10, ten.frameMemories.size)
        FrameMemoryHelper.requireWithinBudget(ten.frameMemories)
        FrameMemoryHelper.closeAll(ten.frameMemories)
        val e = assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, List(11) { jpeg(8, 1) })
        }
        assertTrue(e.message!!.contains("Too many frames"))
    }

    @Test
    fun emptyListIsRefused() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        assertThrows(IllegalArgumentException::class.java) { FrameMemoryHelper.attachFrames(req, emptyList()) }
    }

    @Test
    fun totalOverBudgetIsRefusedBeforeAnyRegionIsMade() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        val big = 20 * 1024 * 1024
        val e = assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, listOf(jpeg(big, 1), jpeg(big, 2), jpeg(big, 3)))
        }
        assertTrue(e.message!!.contains("budget"))
    }

    @Test
    fun receivedListOverBudgetIsRefused() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        val big = 20 * 1024 * 1024
        val a = FrameMemoryHelper.attachFrames(req, listOf(jpeg(big, 1), jpeg(big, 2)))
        val b = FrameMemoryHelper.attachFrames(req, listOf(jpeg(big, 3)))
        val e = assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.requireWithinBudget(a.frameMemories + b.frameMemories)
        }
        assertTrue(e.message!!.contains("budget"))
        FrameMemoryHelper.closeAll(a.frameMemories + b.frameMemories)
    }

    @Test
    fun badFrameInputsAreRefused() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(ByteArray(0), 4, 4, FrameMemoryHelper.FORMAT_JPEG)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(ByteArray(3), 4, 4, FrameMemoryHelper.FORMAT_RGBA_8888)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(ByteArray(3), FrameMemoryHelper.MAX_EDGE + 1, 4, FrameMemoryHelper.FORMAT_JPEG)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(ByteArray(3), 4097, 4096, FrameMemoryHelper.FORMAT_JPEG)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.attachFrames(req, listOf(FrameMemoryHelper.FrameInput(ByteArray(3), 4, 4, 99)))
        }
    }

    @Test
    fun highResAndPortraitJpegFramesWithinPixelBudgetSucceed() {
        val req = InferenceRequest(requestId = "r", prompt = "p", modality = Modality.VISION)
        val cases = listOf(
            2160 to 3840, // portrait 4K
            4096 to 4096, // 16.78 MP square
            5440 to 3072, // 16:9 high-res (16,711,680 px)
            8192 to 1024, // ultra-wide strip
        )
        for ((w, h) in cases) {
            val attached = FrameMemoryHelper.attachFrames(
                req,
                listOf(FrameMemoryHelper.FrameInput(ByteArray(16) { 1 }, w, h, FrameMemoryHelper.FORMAT_JPEG)),
            )
            FrameMemoryHelper.map(attached.frameMemories.single()).use { frame ->
                assertEquals(w, frame.width)
                assertEquals(h, frame.height)
            }
        }
    }

    @Test
    fun attachingTwiceIsRefused() {
        val req = InferenceRequest(requestId = "r", prompt = "p")
        val once = FrameMemoryHelper.attachFrames(req, listOf(jpeg(8, 1)))
        assertThrows(IllegalArgumentException::class.java) { FrameMemoryHelper.attachFrames(once, listOf(jpeg(8, 2))) }
        FrameMemoryHelper.closeAll(once.frameMemories)
    }
}