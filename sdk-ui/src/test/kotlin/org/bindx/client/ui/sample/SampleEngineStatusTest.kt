package org.bindx.client.ui.sample

import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SampleEngineStatusTest {
    @Test
    fun idleReturnsNull() {
        assertNull(nextEngineStatus("Generating…", InferenceStatus.IDLE))
    }

    @Test
    fun loadingWeightsFormatsModelIdAndCrossModalitySwap() {
        val plain = InferenceStatusDetail.encode(modality = "TEXT_LLM", modelId = "lfm3-2b")
        assertEquals(
            "Loading weights (lfm3-2b)…",
            nextEngineStatus(null, InferenceStatus.LOADING_WEIGHTS, plain),
        )

        val swap = InferenceStatusDetail.encode(
            modality = "TEXT_TO_IMAGE",
            modelId = "sd-1.5",
            swapFrom = "TEXT_LLM",
            swapTo = "TEXT_TO_IMAGE",
        )
        assertEquals(
            "Swapping TEXT_LLM → TEXT_TO_IMAGE…",
            nextEngineStatus(null, InferenceStatus.LOADING_WEIGHTS, swap),
        )
    }

    @Test
    fun compilingWarmingGeneratingAndWorkerAlive() {
        assertEquals(
            "Compiling shaders / NPU graph…",
            nextEngineStatus(null, InferenceStatus.COMPILING_SHADERS),
        )
        assertEquals(
            "Warming up engine…",
            nextEngineStatus(null, InferenceStatus.WARMING_UP),
        )
        assertEquals(
            "Generating…",
            nextEngineStatus(null, InferenceStatus.GENERATING),
        )
        assertEquals(
            "Warming up engine…",
            nextEngineStatus("Warming up engine…", InferenceStatus.WORKER_ALIVE, elapsedMillis = 4200L),
        )
    }

    @Test
    fun elapsedMillisFormatsSecondsWhenAtLeastOneSecond() {
        assertEquals(
            "Generating… (2.5s)",
            nextEngineStatus(null, InferenceStatus.GENERATING, elapsedMillis = 2500L),
        )
    }
}
