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
    }

    @Test
    fun historyInPromptDefaultsFalseAndIsSetOnRequest() {
        assertFalse(InferenceRequest(requestId = "r", prompt = "p").historyInPrompt)
        assertTrue(InferenceRequest(requestId = "r", prompt = "p", historyInPrompt = true).historyInPrompt)
        assertFalse(InferenceRequest(requestId = "r", prompt = "p", silent = true).historyInPrompt)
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
