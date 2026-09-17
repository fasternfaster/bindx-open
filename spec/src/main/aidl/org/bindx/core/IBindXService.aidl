package org.bindx.core;

import org.bindx.core.InferenceRequest;
import org.bindx.core.IInferenceCallback;

interface IBindXService {
    int getServiceVersion();
    boolean hasCapability(String modality, String minTier);
    String getAvailableModelsJson(String modality);
    void streamInference(in InferenceRequest request, in IInferenceCallback callback);
    void cancelInference(String requestId);

    /**
     * Client-side audit hook for Spoke apps to log external or platform runs with session continuity.
     */
    oneway void recordSpokeAudit(
        in InferenceRequest request,
        String responseText,
        String routeUsed,
        long durationMs,
        int promptTokens,
        int completionTokens,
        long timestampMs
    );
}
