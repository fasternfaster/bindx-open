package org.bindx.core;

oneway interface IAudioStreamCallback {
    void onPartialToken(String token);
    void onFinalTranscript(String transcript);
    void onError(int errorCode, String errorMessage);
    /** Fired once the STT worker/model is loaded and the ring will accept audio. */
    void onReady();
    /**
     * IPC-01.2 phase for this stream. Codes: 0 IDLE, 1 LOADING_WEIGHTS,
     * 2 COMPILING_SHADERS, 3 WARMING_UP, 4 GENERATING.
     * Code 5 WORKER_ALIVE is the inference-worker heartbeat, not an audio phase.
     * detailMessage is v=1;modality=;modelId=;swapFrom=;swapTo= with percent-encoded values.
     * elapsedMillis is milliseconds since this stream started.
     */
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
}
