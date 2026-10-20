package org.bindx.core

import org.junit.Assert.assertNull
import org.junit.Test

class InferenceRequestLineageTest {
    @Test
    fun lineageFieldsDefaultToNull() {
        val request = InferenceRequest(requestId = "r", prompt = "p")
        assertNull(request.parentSessionId)
        assertNull(request.branchId)
    }
}
