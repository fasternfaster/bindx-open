package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInTranscriptionTest {
    private val rate = AudioMemoryHelper.SAMPLE_RATE

    /** Loud tone everywhere except one quiet 100 ms gap starting at [gapAt]. */
    private fun speechWithGap(seconds: Int, gapAt: Int): ShortArray =
        ShortArray(seconds * rate) { i -> if (i in gapAt until gapAt + rate / 10) 0 else (if (i % 20 < 10) 8000 else -8000).toShort() }

    @Test
    fun requestIsSilentTranscriptionWithThinkingOff() {
        val r = SpeechInTranscription.request("r1", "gemma-4-e2b")
        assertEquals(Modality.TEXT_LLM, r.modality)
        assertEquals(SpeechInTranscription.PROMPT, r.prompt)
        assertTrue(r.silent)
        assertEquals(0, r.maxThoughtTokens)
        assertEquals(null, r.sessionId)
    }

    @Test
    fun clipWithinTheLimitIsOnePiece() {
        val pcm = ShortArray(29 * rate) { 100 }
        val pieces = SpeechInTranscription.splitNearSilence(pcm)
        assertEquals(1, pieces.size)
        assertEquals(pcm.size, pieces[0].size)
    }

    @Test
    fun longClipIsCutAtTheQuietestPlaceBeforeTheLimitAndKeepsEverySample() {
        val gapAt = 29 * rate
        val pcm = speechWithGap(45, gapAt)
        val pieces = SpeechInTranscription.splitNearSilence(pcm)
        assertEquals(2, pieces.size)
        assertTrue(pieces[0].size <= AudioMemoryHelper.MAX_CLIP_SAMPLES)
        assertTrue("cut ${pieces[0].size} inside the gap", pieces[0].size in gapAt until gapAt + rate / 10)
        assertEquals(pcm.size, pieces.sumOf { it.size })
    }

    @Test
    fun noSilenceStillCutsWithinTheLimit() {
        val pcm = ShortArray(61 * rate) { i -> (if (i % 20 < 10) 8000 else -8000).toShort() }
        val pieces = SpeechInTranscription.splitNearSilence(pcm)
        assertTrue(pieces.all { it.size <= AudioMemoryHelper.MAX_CLIP_SAMPLES })
        assertEquals(pcm.size, pieces.sumOf { it.size })
    }

    @Test
    fun audioPastTheRequestBudgetFailsNamingTheLimit() {
        val pcm = ShortArray((SpeechInTranscription.MAX_REQUEST_SECONDS + 5) * rate) { 100 }
        val e = assertThrows(IllegalArgumentException::class.java) { SpeechInTranscription.clipsNearSilence(pcm) }
        assertTrue(e.message!!, e.message!!.contains("at most ${SpeechInTranscription.MAX_REQUEST_SECONDS} s"))
        assertTrue(e.message!!, e.message!!.contains("${AudioMemoryHelper.MAX_CLIP_SECONDS} s"))
    }

    @Test
    fun transcriptRejectsThoughtsAndBlank() {
        assertEquals("hello", SpeechInTranscription.transcript("  hello "))
        assertThrows(IllegalStateException::class.java) { SpeechInTranscription.transcript("<think>x</think>hi") }
        assertThrows(IllegalArgumentException::class.java) { SpeechInTranscription.transcript("  ") }
    }
}
