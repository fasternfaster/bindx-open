package org.bindx.client

/**
 * How Spoke Chat should drive Hub STT for the live voice loop.
 * Whisper batch code stays as fallback when only batch models are installed.
 */
enum class HubSttMode(val json: String) {
    /** Sherpa-ONNX Zipformer / RNN-T over Lane 4 [BindXClient.streamAudioPcm]. */
    STREAMING("streaming"),
    /** Whisper.cpp via [BindXClient.prompt] Modality.STT (WAV / data URI). */
    BATCH("batch"),
    /** No Hub STT model — platform SpeechRecognizer or disabled. */
    NONE("");
}
