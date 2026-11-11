package org.bindx.client

import android.content.Context
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloadHandshakeTest {

    @Test
    fun testIntentConstantsMatchSpecification() {
        assertEquals("org.bindx.manager", BindXClient.BINDX_MANAGER_PACKAGE)
        assertEquals("org.bindx.manager.action.DOWNLOAD_MODEL", BindXClient.ACTION_DOWNLOAD_MODEL)
        assertEquals("org.bindx.manager.action.FULFILL_RECIPE", BindXClient.ACTION_FULFILL_RECIPE)
        assertEquals("EXTRA_MODEL_ID", BindXClient.EXTRA_MODEL_ID)
        assertEquals("EXTRA_MODALITY", BindXClient.EXTRA_MODALITY)
        assertEquals("EXTRA_PACKAGE_PAYLOAD", BindXClient.EXTRA_PACKAGE_PAYLOAD)
        assertEquals("EXTRA_CALLING_APP_NAME", BindXClient.EXTRA_CALLING_APP_NAME)
        assertEquals("org.bindx.manager.OPEN_MODEL_ID", BindXClient.EXTRA_OPEN_MODEL_ID)
        assertEquals("org.bindx.manager.MODEL_SHA256", BindXClient.EXTRA_MODEL_SHA256)
        assertEquals("org.bindx.manager.MODEL_FILE", BindXClient.EXTRA_MODEL_FILE)
        assertEquals("org.bindx.manager.ui.MainActivity", BindXClient.MANAGER_ACTIVITY)
    }

    @Test
    fun testBuildDownloadIntentBuildsProperIntent() {
        val intent = BindXClient.buildDownloadIntent(
            modelId = "qwen2.5-0.5b-instruct-q4_k_m",
            modality = "TEXT_LLM",
            callingAppName = "BindX Service",
            packagePayload = "{\"id\":\"qwen2.5-0.5b-instruct-q4_k_m\"}",
        )
        assertNotNull(intent)
    }

    @Test
    fun testOpenModelDownloadInvokesStartActivity() {
        val mockContext = mockk<Context>(relaxed = true)

        val result = BindXClient.openModelDownload(
            context = mockContext,
            modelId = "qwen2.5-0.5b-instruct-q4_k_m",
            modality = "TEXT_LLM",
            callingAppName = "BindX Service",
            packagePayload = "{\"id\":\"qwen2.5-0.5b-instruct-q4_k_m\"}",
        )

        assertTrue(result)
        verify { mockContext.startActivity(any()) }
    }

    @Test
    fun testOpenModelDetailsInvokesStartActivity() {
        val mockContext = mockk<Context>(relaxed = true)

        val result = BindXClient.openModelDetails(mockContext, "gemma-4-E4B-it")

        assertTrue(result)
        verify { mockContext.startActivity(any()) }
    }
}

