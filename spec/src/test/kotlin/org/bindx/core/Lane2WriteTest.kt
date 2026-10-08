package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class Lane2WriteTest {
    @Test
    fun writeTimeoutConstantIsFiveSeconds() {
        assertEquals(5_000, LANE2_WRITE_TIMEOUT_MS)
    }

    @Test
    fun pollTimeoutWritesNothing() {
        var writes = 0
        try {
            writePolled(
                bytes = byteArrayOf(1),
                offset = 0,
                length = 1,
                timeoutMs = LANE2_WRITE_TIMEOUT_MS,
                clock = { 10L },
                pollOut = { 0 },
                writeSome = { _, _, _ ->
                    writes++
                    1
                },
            )
            fail("expected timeout")
        } catch (error: Lane2WriteTimeoutException) {
            assertEquals(0, writes)
            assertTrue(error.message!!.contains("5000"))
        }
    }

    @Test
    fun idlePollStopsAtTheDeadline() {
        var polls = 0
        var now = 0L
        try {
            writePolled(
                bytes = byteArrayOf(1, 2),
                offset = 0,
                length = 2,
                timeoutMs = 5_000,
                clock = { now },
                pollOut = {
                    polls++
                    now = 5_000
                    1
                },
                writeSome = { _, _, _ -> 0 },
            )
            fail("expected timeout")
        } catch (_: Lane2WriteTimeoutException) {
            assertEquals(1, polls)
        }
    }

    @Test
    fun shortWritesCoverTheBuffer() {
        val counts = mutableListOf<Int>()
        writePolled(
            bytes = byteArrayOf(1, 2, 3, 4),
            offset = 0,
            length = 4,
            timeoutMs = 5_000,
            clock = { 0L },
            pollOut = { 1 },
            writeSome = { _, _, length ->
                val n = minOf(2, length)
                counts.add(n)
                n
            },
        )
        assertEquals(listOf(2, 2), counts)
    }

    @Test
    fun closedReaderIsEpipe() {
        try {
            writePolled(
                bytes = byteArrayOf(1),
                offset = 0,
                length = 1,
                timeoutMs = 5_000,
                clock = { 0L },
                pollOut = { -1 },
                writeSome = { _, _, _ -> 1 },
            )
            fail("expected EPIPE")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("EPIPE"))
        }
    }

    @Test
    fun stalledJvmPipeTimesOut() {
        val pipe = TokenPipeHelper.createPipe()
        val writer = TokenPipeHelper.openWriter(pipe[1], writeTimeoutMs = 200)
        val started = System.currentTimeMillis()
        try {
            writer.writeRaw(ByteArray(128 * 1024))
            fail("expected timeout")
        } catch (error: Lane2WriteTimeoutException) {
            assertTrue(error.message!!.contains("200"))
        }
        val elapsed = System.currentTimeMillis() - started
        assertTrue("elapsed=$elapsed", elapsed < 2_000)
    }

    @Test
    fun drainedJvmPipeWrites() {
        val pipe = TokenPipeHelper.createPipe()
        val writer = TokenPipeHelper.openWriter(pipe[1], writeTimeoutMs = 2_000)
        val text = "hello lane 2"
        writer.writeRaw(text.toByteArray())
        val input = TokenPipeHelper.openInputStream(pipe[0])
        val buf = ByteArray(64)
        val n = input.read(buf)
        assertEquals(text, String(buf, 0, n, Charsets.UTF_8))
    }
}
