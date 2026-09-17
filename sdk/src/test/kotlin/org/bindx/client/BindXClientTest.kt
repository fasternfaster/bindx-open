package org.bindx.client

import android.content.Context
import app.cash.turbine.test
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BindXClientTest {

    private val mockContext = mockk<Context>(relaxed = true)
    private val mockService = mockk<IBindXService>(relaxed = true)

    @Test
    fun testPromptReceivesTokensAndFinishesNormally() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val requestSlot = slot<InferenceRequest>()

        every {
            mockService.streamInference(capture(requestSlot), capture(callbackSlot))
        } answers {
            val cb = callbackSlot.captured
            cb.onRoutingDecided("LOCAL_CPU")
            cb.onToken("Hello")
            cb.onToken(" world")
            cb.onComplete("STOP", 2, 2)
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            assertEquals("Hello", awaitItem())
            assertEquals(" world", awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun testPromptPropagatesErrorCorrectly() = runTest {
        val callbackSlot = slot<IInferenceCallback>()

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            callbackSlot.captured.onError(403, "Modality disabled")
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            val error = awaitError()
            assertTrue(error is BindXException)
            assertEquals(403, (error as BindXException).errorCode)
        }
    }

    @Test
    fun testCancellationTriggersCancelInferenceOnService() = runTest {
        val requestSlot = slot<InferenceRequest>()
        every {
            mockService.streamInference(capture(requestSlot), any())
        } answers {
            // keep running
        }

        val clientConstructor = BindXClient::class.java.getDeclaredConstructor(Context::class.java, IBindXService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            cancelAndIgnoreRemainingEvents()
        }

        verify { mockService.cancelInference(requestSlot.captured.requestId) }
    }
}