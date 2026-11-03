package org.bindx.client

/**
 * Preferred Hub STT path from installed models.
 * Streaming wins over batch when both are present.
 * [hasSttCapability] runs only when no model named a mode, matching [BindXClient.preferredSttMode].
 */
internal fun resolvePreferredSttMode(
    sttModels: List<DiscoveredModel>,
    hasSttCapability: () -> Boolean,
): HubSttMode {
    if (sttModels.any { it.sttMode.equals(HubSttMode.STREAMING.json, ignoreCase = true) }) {
        return HubSttMode.STREAMING
    }
    if (sttModels.any { it.sttMode.equals(HubSttMode.BATCH.json, ignoreCase = true) }) {
        return HubSttMode.BATCH
    }
    // Legacy catalogs without sttMode: capability alone means some STT exists — treat as batch.
    if (sttModels.isNotEmpty() || hasSttCapability()) {
        return HubSttMode.BATCH
    }
    return HubSttMode.NONE
}
