package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceStatusDetailTest {

    @Test
    fun roundTrip_encodesSemicolonInModelId() {
        val raw = InferenceStatusDetail.encode(
            modality = Modality.TEXT_LLM,
            modelId = "gemma;4",
            swapFrom = Modality.TEXT_LLM,
            swapTo = Modality.TEXT_TO_IMAGE,
        )
        val decoded = InferenceStatusDetail.decode(raw)
        assertEquals(Modality.TEXT_LLM, decoded?.modality)
        assertEquals("gemma;4", decoded?.modelId)
        assertEquals(Modality.TEXT_LLM, decoded?.swapFrom)
        assertEquals(Modality.TEXT_TO_IMAGE, decoded?.swapTo)
        assertTrue(decoded?.isCrossModalitySwap == true)
        assertTrue(raw.startsWith("v=1;"))
        assertTrue(!raw.contains("gemma;4"))
    }

    @Test
    fun sameModalitySwap_isCleared() {
        val raw = InferenceStatusDetail.encode(
            modality = Modality.TEXT_LLM,
            modelId = "gemma-4-E2B",
            swapFrom = Modality.TEXT_LLM,
            swapTo = "text_llm",
        )
        val decoded = InferenceStatusDetail.decode(raw)
        assertEquals("", decoded?.swapFrom)
        assertEquals("", decoded?.swapTo)
        assertTrue(decoded?.isCrossModalitySwap == false)
    }

    @Test
    fun promptRead_roundTripsAndStaysOffTheWireWhenEmpty() {
        val plain = InferenceStatusDetail.encode(Modality.TEXT_LLM, "lfm")
        assertTrue(!plain.contains("read="))
        assertEquals("", InferenceStatusDetail.decode(plain)?.read)
        val raw = InferenceStatusDetail.encode(Modality.TEXT_LLM, "lfm", read = "120/480")
        assertEquals("120/480", InferenceStatusDetail.decode(raw)?.read)
        assertEquals("lfm", InferenceStatusDetail.decode(raw)?.modelId)
    }

    @Test
    fun missingVersion_isRejected() {
        assertNull(InferenceStatusDetail.decode("modality=TEXT_LLM;modelId=;swapFrom=;swapTo="))
        assertNull(InferenceStatusDetail.decode("v=2;modality=TEXT_LLM;modelId=;swapFrom=;swapTo="))
        assertNull(InferenceStatusDetail.decode(""))
    }
}
