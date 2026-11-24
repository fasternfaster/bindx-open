package org.bindx.core;

import android.content.Intent;
import org.bindx.core.DiffusionPreview;
import org.bindx.core.DiffusionProgress;
import org.bindx.core.GeneratedImage;
import org.bindx.core.InferenceAck;
import org.bindx.core.InferenceStats;
import org.bindx.core.ModelAssigned;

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
     * Code 5 WORKER_ALIVE repeats about every 10s and is not a phase.
     * detailMessage is v=1;modality=;modelId=;swapFrom=;swapTo= with percent-encoded values.
     * elapsedMillis is milliseconds since this request started.
     */
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
    /**
     * IMG-01.2.1: one completed TEXT_TO_IMAGE denoising step.
     * Image turns write nothing on Lane 2; progress arrives only here.
     */
    void onDiffusionProgress(in DiffusionProgress progress);
    /**
     * IMG-01.2.1: intermediate preview frame (raw JPEG bytes, no Base64).
     * Sparse by default; every step when ImageGenerationParams.inspectAllSteps is set.
     */
    void onDiffusionPreview(in DiffusionPreview preview);
    /**
     * IMG-01.2: final image file. Fires once, before onComplete.
     * image.imageFd (when non-null) is a read-only descriptor the receiver must close.
     */
    void onImageGenerated(in GeneratedImage image);
    /**
     * ENG-01.4: vocabulary tokens occupying the session.
     * Pushed while the count is changing, at least every 150 ms, and again on onComplete.
     * Not a status code. Not a Lane 2 write.
     */
    void onContextTokens(int contextTokens);
    /**
     * ENG-01.4: vocabulary tokens prefilled this turn and the time spent evaluating them.
     * Fires once when prompt eval finishes, before generation completes.
     * Not a status code. Not a Lane 2 write.
     */
    void onPrefill(int promptTokens, long prefillMs);
    /**
     * TTS-01.3: raw audio PCM chunk produced during mixed-modality inference (e.g. LFM3-Audio / LFM3-Omni).
     * 16-bit mono PCM.
     */
    void onAudioChunk(in byte[] pcm, int sampleRate);

    /**
     * AST-05.1: structured assignment descriptor for the model selected for this turn.
     */
    void onModelAssigned(in ModelAssigned assigned);
}
