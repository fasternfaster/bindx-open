package org.bindx.core

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException

class TokenPipeHelperTest {

    @Test
    fun testRoundTripFrames() = runTest {
        val bos = ByteArrayOutputStream()
        val writer = TokenPipeWriter(bos)

        writer.writeChunk("Hello")
        writer.writeFlush()
        writer.writeChunk(" World")
        writer.writeComplete(
            promptTokens = 10,
            completionTokens = 2,
            durationMs = 150L,
            finishReason = "STOP"
        )
        writer.close()

        val bis = ByteArrayInputStream(bos.toByteArray())
        val frames = mutableListOf<TokenFrame>()
        while (true) {
            val f = TokenPipeHelper.readNextFrame(bis) ?: break
            frames.add(f)
        }

        assertEquals(4, frames.size)
        assertEquals(TokenFrame.Chunk("Hello"), frames[0])
        assertEquals(TokenFrame.Flush, frames[1])
        assertEquals(TokenFrame.Chunk(" World"), frames[2])

        val complete = frames[3] as TokenFrame.Complete
        assertEquals(10, complete.promptTokens)
        assertEquals(2, complete.completionTokens)
        assertEquals(150L, complete.durationMs)
        assertEquals("STOP", complete.finishReason)
    }

    @Test
    fun testErrorFrame() {
        val bos = ByteArrayOutputStream()
        val writer = TokenPipeWriter(bos)
        writer.writeError(500, "Internal model failure")
        writer.close()

        val bis = ByteArrayInputStream(bos.toByteArray())
        val frame = TokenPipeHelper.readNextFrame(bis)

        assertTrue(frame is TokenFrame.Error)
        val err = frame as TokenFrame.Error
        assertEquals(500, err.errorCode)
        assertEquals("Internal model failure", err.errorMessage)
    }

    @Test
    fun testReadFramesFlow() = runTest {
        val bos = ByteArrayOutputStream()
        val writer = TokenPipeWriter(bos)
        writer.writeChunk("One")
        writer.writeChunk("Two")
        writer.writeComplete(5, 2, 50L, "STOP")
        writer.close()

        val bis = ByteArrayInputStream(bos.toByteArray())
        TokenPipeHelper.readFrames(bis).test {
            assertEquals(TokenFrame.Chunk("One"), awaitItem())
            assertEquals(TokenFrame.Chunk("Two"), awaitItem())
            val comp = awaitItem() as TokenFrame.Complete
            assertEquals(2, comp.completionTokens)
            awaitComplete()
        }
    }

    @Test
    fun testTruncatedPayloadThrows() {
        val bos = ByteArrayOutputStream()
        val writer = TokenPipeWriter(bos)
        writer.writeChunk("Long text payload that will be cut off")
        val bytes = bos.toByteArray()

        // Truncate the byte array in the middle of payload
        val truncatedBytes = bytes.copyOf(bytes.size - 10)
        val bis = ByteArrayInputStream(truncatedBytes)

        try {
            TokenPipeHelper.readNextFrame(bis)
            fail("Expected exception on truncated frame")
        } catch (e: Exception) {
            assertTrue(e is IOException)
        }
    }

    @Test
    fun testJvmPipeCreationAndCommunication() = runTest {
        val pipe = TokenPipeHelper.createPipe()
        assertEquals(2, pipe.size)

        val out = TokenPipeHelper.openOutputStream(pipe[1])
        val writer = TokenPipeWriter(out)

        val input = TokenPipeHelper.openInputStream(pipe[0])

        writer.writeChunk("Piped message")
        writer.writeComplete(1, 1, 10L, "STOP")
        writer.close()

        val f1 = TokenPipeHelper.readNextFrame(input)
        assertEquals(TokenFrame.Chunk("Piped message"), f1)

        val f2 = TokenPipeHelper.readNextFrame(input)
        assertTrue(f2 is TokenFrame.Complete)

        val f3 = TokenPipeHelper.readNextFrame(input)
        assertNull(f3)
    }

    @Test
    fun testOversizedFrameLengthRejected() {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { dos ->
            // Mimic desynced raw ASCII misread as a huge BE length.
            dos.writeInt(TokenPipeHelper.MAX_FRAME_LENGTH + 1)
            dos.writeByte(TokenPipeHelper.TAG_CHUNK.toInt())
            dos.write(byteArrayOf(0x41))
        }
        val bis = ByteArrayInputStream(bos.toByteArray())
        try {
            TokenPipeHelper.readNextFrame(bis)
            fail("Expected IOException for oversized frame length")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("exceeds limit"))
        }
    }
}
