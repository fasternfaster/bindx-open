package org.bindx.core;

import android.content.Intent;
import org.bindx.core.InferenceAck;
import org.bindx.core.InferenceStats;

oneway interface IInferenceCallback {
    void onRoutingDecided(String route);
    void onComplete(in InferenceStats stats);
    void onError(int errorCode, String errorMessage);
    void onConsentRequired(in Intent consentIntent);
    /** Asked!=provided acknowledgement (params clamped, Important! override, or model/tier substitution). */
    void onParamsAcknowledged(in InferenceAck ack);
    /**
     * IPC-01.2 phase for this request. Codes: 0 IDLE, 1 LOADING_WEIGHTS,
     * 2 COMPILING_SHADERS, 3 WARMING_UP, 4 GENERATING.
     * detailMessage is v=1;modality=;modelId=;swapFrom=;swapTo= with percent-encoded values.
     * elapsedMillis is milliseconds since this request started.
     */
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
}
