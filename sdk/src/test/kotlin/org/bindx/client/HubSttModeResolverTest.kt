package org.bindx.client

import org.junit.Assert.assertEquals
import org.junit.Test

class HubSttModeResolverTest {
    @Test
    fun streamingWinsOverBatch() {
        val mode = resolvePreferredSttMode(
            listOf(model(HubSttMode.BATCH.json), model(HubSttMode.STREAMING.json)),
        ) { error("capability is not consulted when a mode is named") }
        assertEquals(HubSttMode.STREAMING, mode)
    }

    @Test
    fun batchWhenOnlyBatchIsNamed() {
        val mode = resolvePreferredSttMode(listOf(model("Batch"))) {
            error("capability is not consulted when a mode is named")
        }
        assertEquals(HubSttMode.BATCH, mode)
    }

    @Test
    fun unnamedModelsAreBatchWithoutAskingCapability() {
        var asked = false
        val mode = resolvePreferredSttMode(listOf(model(""))) {
            asked = true
            false
        }
        assertEquals(HubSttMode.BATCH, mode)
        assertEquals(false, asked)
    }

    @Test
    fun emptyCatalogUsesCapability() {
        assertEquals(HubSttMode.BATCH, resolvePreferredSttMode(emptyList()) { true })
        assertEquals(HubSttMode.NONE, resolvePreferredSttMode(emptyList()) { false })
    }

    private fun model(sttMode: String) = DiscoveredModel(
        id = "m",
        displayName = "m",
        modality = "STT",
        tier = "NANO",
        sizeBytes = 1L,
        isResident = false,
        sttMode = sttMode,
    )
}
