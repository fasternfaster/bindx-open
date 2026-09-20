package org.bindx.client

/**
 * Structured lifecycle events emitted during streaming speech recognition over Lane 4.
 */
sealed class AudioStreamEvent {
    /**
     * Intermediate transcribed text tokens emitted with low latency (<250ms).
     */
    data class PartialToken(val text: String) : AudioStreamEvent()

    /**
     * Finalized utterance transcript emitted upon speech termination / endpoint detection.
     */
    data class FinalTranscript(val text: String) : AudioStreamEvent()

    /**
     * An error occurred during audio stream processing.
     */
    data class Error(val code: Int, val message: String) : AudioStreamEvent()
}
