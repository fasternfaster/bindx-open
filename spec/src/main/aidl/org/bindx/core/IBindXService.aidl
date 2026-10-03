package org.bindx.core;

import android.os.ParcelFileDescriptor;
import org.bindx.core.InferenceRequest;
import org.bindx.core.IInferenceCallback;
import org.bindx.core.AudioChunk;
import org.bindx.core.IAudioStreamCallback;

interface IBindXService {
    int getServiceVersion();
    
    /**
     * Upfront session scoping handshake (SEC-03 / GAP-SEC-01).
     * Declares the full set of required capabilities upfront during connection.
     */
    void registerSession(in List<String> requestedModalities);

    boolean hasCapability(String modality, String minTier);
    String getAvailableModelsJson(String modality);
    
    /**
     * Stream inference. For payloads >800KB, request.promptPipe contains read fd
     * with length-prefixed UTF-8 data. Daemon must read from fd, not prompt field.
     * Returns a ParcelFileDescriptor read-end for outbound token streaming (IPC-02.3).
     */
    ParcelFileDescriptor streamInference(in InferenceRequest request, in IInferenceCallback callback);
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

    /**
     * Start a real-time streaming audio recognition session (Lane 4: Audio Chunk Lane - IPC-04.1).
     */
    void startAudioStream(in InferenceRequest request, in IAudioStreamCallback callback);

    /**
     * Stream a sliding 16 kHz 16-bit PCM audio chunk to the active audio session.
     */
    oneway void streamAudioChunk(String requestId, in AudioChunk chunk);

    /**
     * Mark end of audio input for the given audio session to trigger final endpointing.
     */
    oneway void endAudioStream(String requestId);
}
