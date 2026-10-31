package org.bindx.core

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprint 23: one video clip rides on frameMemories with framesAreVideo and its own frame cap. */
class FrameMemoryVideoTest {
    private fun jpeg() = FrameMemoryHelper.FrameInput(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2), 64, 48, FrameMemoryHelper.FORMAT_JPEG)
    private fun request() = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = "what happens?", modality = Modality.VISION)

    @Test
    fun videoFramesMarkTheRequestAndAllowMoreThanTheImageCap() {
        val frames = List(FrameMemoryHelper.MAX_VIDEO_FRAMES) { jpeg() }
        val attached = FrameMemoryHelper.attachVideoFrames(request(), frames)
        try {
            assertTrue(attached.framesAreVideo)
            assertEquals(FrameMemoryHelper.MAX_VIDEO_FRAMES, attached.frameMemories.size)
            FrameMemoryHelper.requireWithinBudget(attached.frameMemories, video = true)
            assertThrows(IllegalArgumentException::class.java) {
                FrameMemoryHelper.requireWithinBudget(attached.frameMemories)
            }
        } finally {
            FrameMemoryHelper.closeAll(attached.frameMemories)
        }
    }

    @Test
    fun videoOverItsCapIsRefusedBeforeAnyRegion() {
        val frames = List(FrameMemoryHelper.MAX_VIDEO_FRAMES + 1) { jpeg() }
        assertThrows(IllegalArgumentException::class.java) { FrameMemoryHelper.attachVideoFrames(request(), frames) }
    }

    @Test
    fun imagesStayAtTheImageCapAndAreNotVideo() {
        val attached = FrameMemoryHelper.attachFrames(request(), listOf(jpeg()))
        try {
            assertFalse(attached.framesAreVideo)
        } finally {
            FrameMemoryHelper.closeAll(attached.frameMemories)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FrameMemoryHelper.requireInputsWithinBudget(List(FrameMemoryHelper.MAX_FRAMES + 1) { jpeg() })
        }
        assertEquals(2, FrameMemoryHelper.VIDEO_FPS)
    }

    @Test
    fun higherMaxVideoFramesAllowsOmniAndVlLimits() {
        val frames = List(FrameMemoryHelper.MAX_VIDEO_FRAMES_OMNI) { jpeg() }
        val attached = FrameMemoryHelper.attachVideoFrames(request(), frames, maxVideoFrames = FrameMemoryHelper.MAX_VIDEO_FRAMES_OMNI)
        try {
            assertTrue(attached.framesAreVideo)
            assertEquals(FrameMemoryHelper.MAX_VIDEO_FRAMES_OMNI, attached.frameMemories.size)
            FrameMemoryHelper.requireWithinBudget(attached.frameMemories, video = true, maxVideoFrames = FrameMemoryHelper.MAX_VIDEO_FRAMES_OMNI)
        } finally {
            FrameMemoryHelper.closeAll(attached.frameMemories)
        }
    }
}
