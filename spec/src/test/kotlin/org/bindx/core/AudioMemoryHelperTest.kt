package org.bindx.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioMemoryHelperTest {
    private fun request() = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = "what did I say")

    @Test
    fun clipsTravelInOrderAndMapBackToTheSameSamples() {
        val first = floatArrayOf(0f, 0.5f, -0.5f, 1f)
        val second = FloatArray(16_000) { i -> (i % 100) / 100f }
        val attached = AudioMemoryHelper.attachAudio(
            request(),
            listOf(AudioMemoryHelper.AudioInput(first), AudioMemoryHelper.AudioInput(second)),
        )
        assertEquals(2, attached.audioMemories.size)
        assertTrue(attached.frameMemories.isEmpty())
        AudioMemoryHelper.mapAll(attached.audioMemories).use { mapped ->
            assertEquals(2, mapped.size)
            assertEquals(4, mapped[0].sampleCount)
            assertArrayEquals(first, mapped[0].toFloatArray(), 0f)
            assertEquals(16_000, mapped[1].sampleCount)
            assertEquals(1000L, mapped[1].durationMs)
            assertArrayEquals(second, mapped[1].toFloatArray(), 0f)
            assertTrue(mapped[0].samples.isDirect)
            assertEquals(ByteOrder.LITTLE_ENDIAN, mapped[0].samples.order())
            assertEquals(4 * 4, mapped[0].samples.remaining())
        }
    }

    @Test
    fun audioRidesBesideImagesAndReplacesNothing() {
        val rgba = ByteBuffer.allocateDirect(16)
        val withFrame = FrameMemoryHelper.attachFrames(request(), listOf(FrameMemoryHelper.FrameInput(rgba, 2, 2)))
        val both = AudioMemoryHelper.attachAudio(withFrame, listOf(AudioMemoryHelper.AudioInput(floatArrayOf(0.1f))))
        assertEquals(1, both.frameMemories.size)
        assertEquals(1, both.audioMemories.size)
        assertEquals("what did I say", both.prompt)
        FrameMemoryHelper.closeAll(both.frameMemories)
        AudioMemoryHelper.closeAll(both.audioMemories)
    }

    @Test
    fun wrongRateChannelsEmptyLongOrNonFiniteClipsAreRefused() {
        fun refuse(input: AudioMemoryHelper.AudioInput): String =
            assertThrows(IllegalArgumentException::class.java) {
                AudioMemoryHelper.attachAudio(request(), listOf(input))
            }.message.orEmpty()

        assertTrue(refuse(AudioMemoryHelper.AudioInput(floatArrayOf(0f), sampleRate = 44_100)).contains("44100 Hz"))
        assertTrue(refuse(AudioMemoryHelper.AudioInput(floatArrayOf(0f), channels = 2)).contains("mono"))
        assertTrue(refuse(AudioMemoryHelper.AudioInput(FloatArray(0))).contains("empty"))
        assertTrue(
            refuse(AudioMemoryHelper.AudioInput(FloatArray(AudioMemoryHelper.MAX_CLIP_SAMPLES + 1))).contains("30s"),
        )
        assertTrue(refuse(AudioMemoryHelper.AudioInput(floatArrayOf(Float.NaN))).contains("finite"))
    }

    @Test
    fun aFullThirtySecondClipIsAccepted() {
        val attached = AudioMemoryHelper.attachAudio(
            request(),
            listOf(AudioMemoryHelper.AudioInput(FloatArray(AudioMemoryHelper.MAX_CLIP_SAMPLES))),
        )
        AudioMemoryHelper.requireWithinBudget(attached.audioMemories)
        AudioMemoryHelper.closeAll(attached.audioMemories)
    }

    @Test
    fun moreThanTheClipLimitIsRefusedBeforeAnyRegionIsMade() {
        val clips = List(AudioMemoryHelper.MAX_CLIPS + 1) { AudioMemoryHelper.AudioInput(floatArrayOf(0f)) }
        val error = assertThrows(IllegalArgumentException::class.java) {
            AudioMemoryHelper.requireInputsWithinBudget(clips)
        }
        assertTrue(error.message!!.contains("Too many audio clips"))
    }

    @Test
    fun aRequestThatAlreadyCarriesAudioIsRefused() {
        val once = AudioMemoryHelper.attachAudio(request(), listOf(AudioMemoryHelper.AudioInput(floatArrayOf(0f))))
        assertThrows(IllegalArgumentException::class.java) {
            AudioMemoryHelper.attachAudio(once, listOf(AudioMemoryHelper.AudioInput(floatArrayOf(0f))))
        }
        AudioMemoryHelper.closeAll(once.audioMemories)
    }

    @Test
    fun aFrameRegionIsNotReadAsAudio() {
        val rgba = ByteBuffer.allocateDirect(16)
        val withFrame = FrameMemoryHelper.attachFrames(request(), listOf(FrameMemoryHelper.FrameInput(rgba, 2, 2)))
        assertThrows(IllegalStateException::class.java) {
            AudioMemoryHelper.map(withFrame.frameMemories.single(), closeOnRelease = false)
        }
        FrameMemoryHelper.closeAll(withFrame.frameMemories)
    }

    @Test
    fun wavIsSixteenKilohertzMonoPcm16WithItsHeader() {
        val wav = AudioMemoryHelper.toWavPcm16(floatArrayOf(0f, 1f, -1f, 2f))
        assertEquals(44 + 8, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        val le = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, le.getShort(20).toInt())
        assertEquals(1, le.getShort(22).toInt())
        assertEquals(16_000, le.getInt(24))
        assertEquals(16, le.getShort(34).toInt())
        assertEquals(8, le.getInt(40))
        assertEquals(0, le.getShort(44).toInt())
        assertEquals(32767, le.getShort(46).toInt())
        assertEquals(-32767, le.getShort(48).toInt())
        assertEquals(32767, le.getShort(50).toInt())
    }
}