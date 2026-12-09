package org.bindx.core;

import android.os.ParcelFileDescriptor;
import org.bindx.core.InferenceRequest;
import org.bindx.core.IInferenceCallback;
import android.os.SharedMemory;
import org.bindx.core.AiRecipe;
import org.bindx.core.IAudioStreamCallback;
import org.bindx.core.ModelAssigned;
import org.bindx.core.ModelConstraint;
import org.bindx.core.RecipeResolution;

interface IBindXService {
    int getServiceVersion();
    
    /**
     * Upfront session scoping handshake (SEC-03).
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

    /**
     * Load a model into the inference worker and return. No prompt is accepted.
     * The Hub writes no Inspector row for this call.
     * modality is TEXT_LLM, STT, or TTS. STT builds that model's speech-in encoder.
     * TTS opens the voice. voice is the speech-out voice, or empty.
     * Status and completion use the same callback and pipe as streamInference.
     * Bytes on the pipe are warmup residue, not a prompt.
     */
    ParcelFileDescriptor loadModel(String requestId, String modelId, String modality, String voice, in IInferenceCallback callback);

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
     * Start a real-time streaming audio recognition session (Lane 4: SharedMemory Ring Buffer - IPC-04.1).
     * Allocates and returns a circular SharedMemory ring buffer (~64 KB) mapped read/write.
     */
    SharedMemory startAudioStream(in InferenceRequest request, in IAudioStreamCallback callback);

    /**
     * Advance the circular audio write pointer after copying PCM bytes into the shared ring buffer.
     */
    oneway void advanceAudioWritePointer(String requestId, long bytesWritten);

    /**
     * Mark end of audio input for the given audio session to trigger final endpointing.
     */
    oneway void endAudioStream(String requestId);

    /**
     * Vocabulary count of text that has not been prefilled.
     * -1 when the resident engine cannot count.
     */
    int countContextSuffix(String text);

    /**
     * Whether the resident GGUF chat template can call tools.
     * 1 yes, 0 no, -1 when no template is resident or a turn holds the model.
     */
    int templateSupportsTools();

    /**
     * Modality codes ([Modality]) with an engine loaded in a live inference worker right now:
     * a model kept warm between turns, or one in a running turn. Empty when nothing is loaded.
     */
    List<String> getResidentModalities();

    /**
     * Playback backlog for coupled LFM speech. [queuedAudioMs] is unplayed WAV.
     * [unsentChars] is speech text not yet inside a TTS request. A negative value
     * means the client is not reporting, and the worker keeps sentence-boundary yields.
     */
    oneway void reportSpeechPace(int queuedAudioMs, int unsentChars);

    /**
     * Unregisters an external Web API model from its provider endpoint (AST-05.10.5).
     * Synchronizes Hub unregistration back to Model Manager.
     */
    boolean unregisterCloudModel(String endpointId, String modelId);

    /**
     * Returns serialized [org.bindx.client.ModelContextTuning] JSON for [modelId] (ENG-16.3.5).
     */
    String getModelContextTuningJson(String modelId);

    /**
     * Persists updated context tuning ([contextTokens] ceiling and [growToCeiling]) for [modelId]
     * and returns the updated [org.bindx.client.ModelContextTuning] JSON (ENG-16.3.5).
     */
    String setModelContextTuning(String modelId, int contextTokens, boolean growToCeiling);

    /**
     * Resolves the best available user-permitted model matching [constraint] (AST-05.1).
     * Returns null when no model is available or when `allowFallback == false` and no model matches.
     */
    ModelAssigned resolveModel(in ModelConstraint constraint);

    /**
     * Registers a batched [AiRecipe] with BindX Service (AST-04.1, AST-04.2).
     * Unmet and first-start recommended groups are persisted in the BindX Recipe Wishlist.
     */
    RecipeResolution registerRecipe(in AiRecipe recipe);

    /**
     * Returns JSON array of platform-brokered tools visible to the calling app.
     * Filtered by SEC-04.7 allowWebApi when tool.leavesPhone == true.
     * Never includes API keys or auth headers.
     */
    String getAvailablePlatformToolsJson();

    /**
     * Executes a platform-brokered tool via BindX Manager (BIND_CLOUD).
     * Returns a read-end ParcelFileDescriptor carrying UTF-8 JSON result.
     */
    ParcelFileDescriptor executePlatformTool(
        String requestId,
        String toolName,
        String argumentsJson,
        String optionsJson
    );

    void cancelPlatformTool(String requestId);
}
