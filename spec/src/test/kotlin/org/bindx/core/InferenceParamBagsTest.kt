package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMG-01.2.3: nested param bag sentinels and copy semantics (no Parcel required). */
class InferenceParamBagsTest {

    @Test
    fun imageParams_blankZeroMeansUnset() {
        val unset = ImageGenerationParams()
        assertFalse(unset.hasSteps())
        assertFalse(unset.hasCfgScale())
        assertFalse(unset.hasSeed())
        assertFalse(unset.hasNegativePrompt())
        assertFalse(unset.hasInspectAllSteps())

        val set = ImageGenerationParams(steps = 20, cfgScale = 7.5f, seed = 99L, negativePrompt = "blur", inspectAllSteps = true)
        assertTrue(set.hasSteps())
        assertTrue(set.hasCfgScale())
        assertTrue(set.hasSeed())
        assertTrue(set.hasNegativePrompt())
        assertTrue(set.hasInspectAllSteps())
    }

    @Test
    fun textParams_nullMeansUnset() {
        val unset = TextGenerationParams()
        assertFalse(unset.hasTemperature())
        assertFalse(unset.hasMaxTokens())
        assertFalse(unset.hasApplyChatTemplate())
        assertFalse(unset.hasMaxThoughtTokens())
        assertFalse(unset.hasThoughtTier())
        assertFalse(unset.hasTopK())
        assertFalse(unset.hasTopP())
        assertFalse(TextGenerationParams(topK = 0).hasTopK())

        val set = TextGenerationParams(
            temperature = 0.7f,
            maxTokens = 512,
            applyChatTemplate = false,
            maxThoughtTokens = 128,
            topK = 40,
            topP = 0f,
        )
        assertTrue(set.hasTemperature())
        assertTrue(set.hasMaxTokens())
        assertTrue(set.hasApplyChatTemplate())
        assertTrue(set.hasMaxThoughtTokens())
        assertTrue(set.hasTopK())
        assertTrue(set.hasTopP())
        assertEquals(false, set.applyChatTemplate)
        assertEquals(128, set.maxThoughtTokens)
        assertEquals(40, set.topK)
        assertEquals(0f, set.topP!!, 0f)
        assertTrue(set.copy(thoughtTier = "high").hasThoughtTier())
        assertEquals("high", set.copy(thoughtTier = "high").thoughtTier)
    }

    @Test
    fun resolvedSamplingParams_defaultAndCustomValues() {
        val def = ResolvedSamplingParams()
        assertEquals(2048, def.maxTokens)
        assertEquals(0.8f, def.temperature, 0.001f)
        assertEquals(40, def.topK)
        assertEquals(0.95f, def.topP, 0.001f)
        assertEquals(-1, def.maxThoughtTokens)
        assertTrue(def.applyChatTemplate)

        val custom = ResolvedSamplingParams(
            maxTokens = 1024,
            temperature = 0.5f,
            topK = 20,
            topP = 0.9f,
            maxThoughtTokens = 256,
            applyChatTemplate = false,
        )
        assertEquals(1024, custom.maxTokens)
        assertEquals(256, custom.maxThoughtTokens)
        assertFalse(custom.applyChatTemplate)
    }

    @Test
    fun inferenceRequest_thinEnvelopeHoldsBags() {
        val req = InferenceRequest(
            requestId = "r1",
            prompt = "a cat",
            modality = Modality.TEXT_TO_IMAGE,
            imageParams = ImageGenerationParams(steps = 15),
            textParams = null
        )
        assertEquals(15, req.imageParams?.steps)
        assertEquals(null, req.textParams)
    }

    @Test
    fun inferenceAck_reasonListParsesCsv() {
        val ack = InferenceAck(
            requestId = "r1",
            reasons = "${InferenceAckReason.CLAMPED},${InferenceAckReason.IMPORTANT_OVERRIDE}",
            message = "steps clamped; cfg Important!"
        )
        assertEquals(
            listOf(InferenceAckReason.CLAMPED, InferenceAckReason.IMPORTANT_OVERRIDE),
            ack.reasonList()
        )
        assertEquals(null, ack.systemPromptOverrideMode)
        assertEquals("PREPEND", ack.copy(systemPromptOverrideMode = "PREPEND").systemPromptOverrideMode)
    }
}
