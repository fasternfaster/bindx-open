package org.bindx.core;

import android.content.Intent;
import org.bindx.core.InferenceAck;

oneway interface IInferenceCallback {
    void onRoutingDecided(String route);
    void onComplete(String finishReason, int promptTokens, int completionTokens);
    void onError(int errorCode, String errorMessage);
    void onConsentRequired(in Intent consentIntent);
    /** Asked!=provided acknowledgement (params clamped, Important! override, or model/tier substitution). */
    void onParamsAcknowledged(in InferenceAck ack);
}
