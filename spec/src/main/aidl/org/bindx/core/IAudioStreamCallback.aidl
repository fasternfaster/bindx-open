package org.bindx.core;

oneway interface IAudioStreamCallback {
    void onPartialToken(String token);
    void onFinalTranscript(String transcript);
    void onError(int errorCode, String errorMessage);
}
