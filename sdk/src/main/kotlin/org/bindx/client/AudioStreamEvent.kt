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

    /**
     * IPC-01.2 phase for this stream. [detailMessage] is the =1 detail string.
     * [elapsedMillis] is milliseconds since the stream started on the daemon.
     * Parking chrome must use this for LOADING/WARMING; never invent those from Ready/Final/mic.
     * First PartialToken may promote GENERATING when it races ahead of status code 4 (Hub stream deduction).
     */
    data class StatusUpdate(
        val statusCode: Int,
        val detailMessage: String,
        val elapsedMillis: Long,
    ) : AudioStreamEvent()
}
