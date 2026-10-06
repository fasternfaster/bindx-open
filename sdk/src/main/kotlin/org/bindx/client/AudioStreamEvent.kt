package org.bindx.client

/**
 * Structured lifecycle events emitted during streaming speech recognition over Lane 4.
 */
sealed class AudioStreamEvent {
    /**
     * STT worker/model is loaded; the SharedMemory ring will now accept PCM.
     * Clients must not push mic/chunks before this event (cold-start overrun defense).
     */
    data object Ready : AudioStreamEvent()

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
