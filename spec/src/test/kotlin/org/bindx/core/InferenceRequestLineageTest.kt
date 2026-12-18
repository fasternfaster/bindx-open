package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceRequestLineageTest {
    @Test
    fun lineageFieldsDefaultToNull() {
        val request = InferenceRequest(requestId = "r", prompt = "p")
        assertNull(request.parentSessionId)
        assertNull(request.branchId)
    }

    @Test
    fun silentDefaultsFalse() {
        val request = InferenceRequest(requestId = "r", prompt = "p")
        assertFalse(request.silent)
        assertTrue(request.writesInspectorRow())
    }

    @Test
    fun silentWithoutAudioStillWritesInspectorRow() {
        val silentText = InferenceRequest(requestId = "r", prompt = "p", silent = true)
        assertTrue(silentText.writesInspectorRow())
        val preload = InferenceRequest(requestId = "r2", prompt = "", executionMode = ExecutionMode.PRELOAD)
        assertFalse(preload.writesInspectorRow())
    }

    @Test
    fun historyInPromptDefaultsFalseAndIsSetOnRequest() {
        assertFalse(InferenceRequest(requestId = "r", prompt = "p").historyInPrompt)
        assertTrue(InferenceRequest(requestId = "r", prompt = "p", historyInPrompt = true).historyInPrompt)
        assertFalse(InferenceRequest(requestId = "r", prompt = "p", silent = true).historyInPrompt)
    }

    @Test
    fun accelerationDefaultsNullAndOmittedTailReadsNull() {
        assertNull(InferenceRequest(requestId = "r", prompt = "p").acceleration)
        assertEquals(Acceleration.GPU, InferenceRequest(requestId = "r", prompt = "p", acceleration = Acceleration.GPU).acceleration)
        assertNull(readOptionalNullableString(0) { "GPU" })
        assertNull(readOptionalNullableString(3) { "GPU" })
        assertEquals("GPU", readOptionalNullableString(4) { "GPU" })
        assertNull(readOptionalNullableString(8) { null })
        assertTrue(Acceleration.isKnown("NPU"))
        assertFalse(Acceleration.isKnown("gpu"))
        assertNull(InferenceRequest(requestId = "r", prompt = "p").chatMessagesJson)
        assertNull(InferenceRequest(requestId = "r", prompt = "p").toolsJson)
        assertEquals("\u0001", InferenceRequest.CHAT_MESSAGES_IN_PROMPT)
    }

    @Test
    fun omittedSilentIntReadsFalse() {
        assertFalse(readOptionalBoolean(0) { 1 })
        assertFalse(readOptionalBoolean(3) { 1 })
        assertFalse(readOptionalBoolean(4) { 0 })
        assertTrue(readOptionalBoolean(4) { 1 })
        assertEquals(false, readOptionalBoolean(dataAvail = 8) { 0 })
    }
}
