package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ENG-05.2.3: nested param bag sentinels and copy semantics (no Parcel required). */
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

        val set = TextGenerationParams(temperature = 0.7f, maxTokens = 512, applyChatTemplate = false)
        assertTrue(set.hasTemperature())
        assertTrue(set.hasMaxTokens())
        assertTrue(set.hasApplyChatTemplate())
        assertEquals(false, set.applyChatTemplate)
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
    }
}
