package org.bindx.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.bindx.core.AudioChunk
import org.bindx.core.AudioRingMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.bindx.core.ExecutionMode
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.TextGenerationParams
import org.bindx.core.ImageGenerationParams
import org.bindx.core.InferenceAck
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.InferenceStats
import org.bindx.core.TextPipeHelper
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discovered model metadata returned by BindX Model Binder daemon.
 */
data class DiscoveredModel(
    val id: String,
    val displayName: String,
    val modality: String,
    val tier: String,
    val sizeBytes: Long,
    val isResident: Boolean,
    /**
     * For [Modality.STT] only: "streaming" (Sherpa/Zipformer Lane 4) or "batch" (Whisper prompt(STT)).
     * Empty for non-STT models.
     */
    val sttMode: String = "",
    val contextWindow: Int = 0,
    val format: String = "",
    val modalitiesCsv: String = "",
    val maxImageEdge: Int = 1024,
    /** Available voice prompts for TTS models (e.g. Phonon, Piper). */
    val voices: List<String> = emptyList(),
    /** Comma-separated speech rules from the model folder, for example `numbers`. */
    val ttsRules: String = "",
    /** The model's saved acceleration setting as a request profile (AUTO / GPU / NPU / CPU); empty if the daemon does not report it. */
    val acceleration: String = "",
)

/**
 * High-level Kotlin Flow client for the BindX Model Binder on-device daemon.
 *
 * Provides lifecycle management, automatic cancellation handling on flow collection stop,
 * frictionless consent redirection, and Play Store installation discovery.
 */
enum class DaemonConnectionState {
    CONNECTED,
    DISCONNECTED,
}

class BindXClient(
    private val context: Context,
    private val service: IBindXService
) {

    @Volatile
    var connectionState: DaemonConnectionState = DaemonConnectionState.CONNECTED
        private set

    @Volatile
    var isForeground: Boolean = true

    fun setForegroundState(foreground: Boolean) {
        isForeground = foreground
    }

    val serviceVersion: Int
        get() = try {
            service.serviceVersion
        } catch (e: Exception) {
            -1
        }

    fun hasCapability(modality: String, minTier: String = ModelTier.NANO): Boolean {
        return try {
            service.hasCapability(modality, minTier)
        } catch (e: Exception) {
            false
        }
    }

    fun getAvailableModelsJson(modality: String = Modality.TEXT_LLM): String {
        return try {
            service.getAvailableModelsJson(modality)
        } catch (e: Exception) {
            "[]"
        }
    }

    /**
     * Vocabulary count of text that has not been prefilled.
     * -1 when the resident engine cannot count.
     */
    fun countContextSuffix(text: String): Int {
        return try {
            service.countContextSuffix(text)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * Modalities with an engine loaded in a live Hub inference worker (warm or in a turn).
     * Binder and authorization errors propagate: an unknown residency is not "nothing loaded".
     */
    fun getResidentModalities(): List<String> = service.getResidentModalities()

    /**
     * Primary API: Stream token strings directly using Kotlin Coroutines Flow.
     */
    fun prompt(
        text: String,
        systemPrompt: String? = null,
        modality: String = Modality.TEXT_LLM,
        minTier: String = ModelTier.NANO,
        allowCloudFallback: Boolean = false,
        temperature: Float = 0.7f,
        maxTokens: Int = 1024,
        preferredModelId: String? = null,
        sessionId: String? = null,
        applyChatTemplate: Boolean = true,
        textParams: TextGenerationParams? = null,
        parentSessionId: String? = null,
        branchId: String? = null,
    ): Flow<String> = callbackFlow {
        val resolvedText = textParams ?: TextGenerationParams(
            temperature = temperature,
            maxTokens = maxTokens,
            applyChatTemplate = applyChatTemplate
        )
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = text,
            systemPrompt = systemPrompt,
            modality = modality,
            minTier = minTier,
            preferredModelId = preferredModelId,
            executionMode = ExecutionMode.INTERACTIVE,
            allowCloudFallback = allowCloudFallback,
            textParams = resolvedText,
            parentSessionId = parentSessionId,
            branchId = branchId,
        )
        val outgoing = try {
            TextPipeHelper.pipeIfNeeded(request)
        } catch (e: Exception) {
            close(e)
            return@callbackFlow
        }
        val ownsPipe = outgoing !== request

        val isTerminal = AtomicBoolean(false)
        val statsDeferred = CompletableDeferred<InferenceStats>()
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {}

            override fun onComplete(stats: InferenceStats) {
                statsDeferred.complete(stats)
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                isTerminal.set(true)
                val ex = requestFailure(errorCode, errorMessage)
                statsDeferred.completeExceptionally(ex)
                close(ex)
            }

            override fun onConsentRequired(consentIntent: Intent) {
                consentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(consentIntent)
            }

            override fun onParamsAcknowledged(ack: InferenceAck) {
                // Token-only Flow; structured ack is available via streamEvents().
            }

            override fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
                // Token-only Flow; lifecycle phases are available via streamEvents().
            }

            override fun onDiffusionProgress(progress: DiffusionProgress) {
                // Token-only Flow; typed image events are available via streamEvents().
            }

            override fun onDiffusionPreview(preview: DiffusionPreview) {
                // Token-only Flow; typed image events are available via streamEvents().
            }

            override fun onImageGenerated(image: GeneratedImage) {
                // No consumer on the token-only Flow: release the descriptor now.
                closeImageFd(image)
            }

            override fun onContextTokens(contextTokens: Int) {
                // Token-only Flow; the gauge reads this from streamEvents().
            }

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {
                // Token-only Flow; the user-bubble line reads this from streamEvents().
            }
        }

        val pfd = try {
            service.streamInference(outgoing, callback)
        } catch (e: DeadObjectException) {
            close(daemonTerminated("Daemon terminated during streamInference: ${e.message}"))
            return@callbackFlow
        } catch (e: Exception) {
            close(e)
            return@callbackFlow
        } finally {
            if (ownsPipe) {
                try { outgoing.promptPipe?.close() } catch (_: Exception) {}
            }
            FrameMemoryHelper.closeAll(outgoing.frameMemories)
            AudioMemoryHelper.closeAll(outgoing.audioMemories)
        }

        val readerJob = launch(Dispatchers.IO) {
            var accumulatedTokens = 0
            var receivedComplete = false
            var isFramed = false
            try {
                val bis = BufferedInputStream(TokenPipeHelper.openInputStream(pfd))
                bis.use { inputStream ->
                    bis.mark(5)
                    val b0 = bis.read()
                    if (b0 != -1) {
                        val b1 = bis.read()
                        val b2 = bis.read()
                        val b3 = bis.read()
                        val tag = bis.read()
                        bis.reset()
                        if (b0 == 0 && b1 == 0 && tag in 1..4) {
                            isFramed = true
                        }
                    }

                    if (isFramed) {
                        while (true) {
                            val frame = try {
                                TokenPipeHelper.readNextFrame(inputStream)
                            } catch (e: Exception) {
                                throw BindXException(
                                    BindXError.ERROR_PIPE_TRUNCATED,
                                    "Pipe read error before completion: ${e.message}"
                                )
                            } ?: break

                            when (frame) {
                                is TokenFrame.Chunk -> {
                                    accumulatedTokens++
                                    this@callbackFlow.send(frame.text)
                                }
                                is TokenFrame.Flush -> {
                                    // UI frame sync marker
                                }
                                is TokenFrame.Complete -> {
                                    receivedComplete = true
                                    if (accumulatedTokens != frame.completionTokens) {
                                        throw BindXException(
                                            BindXError.ERROR_PIPE_TRUNCATED,
                                            "Token count drain assertion failed: expected ${frame.completionTokens}, received $accumulatedTokens"
                                        )
                                    }
                                    statsDeferred.complete(
                                        InferenceStats(
                                            finishReason = frame.finishReason,
                                            promptTokens = frame.promptTokens,
                                            completionTokens = frame.completionTokens,
                                            durationMs = frame.durationMs
                                        )
                                    )
                                    isTerminal.set(true)
                                    close()
                                    return@use
                                }
                                is TokenFrame.Error -> {
                                    isTerminal.set(true)
                                    val ex = requestFailure(frame.errorCode, frame.errorMessage)
                                    statsDeferred.completeExceptionally(ex)
                                    close(ex)
                                    return@use
                                }
                            }
                        }
                    } else {
                        // Pure payload raw streaming (IPC-02.3).
                        // Stateful UTF-8 decode: a read() boundary can split a multi-byte
                        // character (e.g. emoji in LLM text).
                        val reader = InputStreamReader(inputStream, Charsets.UTF_8)
                        val buf = CharArray(16384)
                        while (true) {
                            val read = reader.read(buf)
                            if (read == -1) break
                            val text = String(buf, 0, read)
                            accumulatedTokens++
                            this@callbackFlow.send(text)
                        }
                    }
                }

                if (isFramed && !receivedComplete && !isTerminal.get()) {
                    throw BindXException(
                        BindXError.ERROR_PIPE_TRUNCATED,
                        "Pipe closed with premature EOF before receiving COMPLETE frame (accumulated $accumulatedTokens tokens)"
                    )
                }

                if (!isFramed && !isTerminal.get()) {
                    val stats = try {
                        withTimeoutOrNull(500L) {
                            statsDeferred.await()
                        }
                    } catch (_: Exception) {
                        null
                    }
                    if (stats == null) {
                        if (!isTerminal.get()) {
                            throw WorkerCrashedException(
                                "Inference worker process died (pipe EOF without AIDL onComplete)"
                            )
                        }
                    } else {
                        isTerminal.set(true)
                        close()
                    }
                }
            } catch (e: CancellationException) {
                // Flow cancelled by consumer; exit cleanly without marking terminal error
            } catch (e: DeadObjectException) {
                isTerminal.set(true)
                close(daemonTerminated("Daemon terminated during inference: ${e.message}"))
            } catch (e: Exception) {
                isTerminal.set(true)
                close(e)
            } finally {
                try { pfd.close() } catch (_: Exception) {}
            }
        }

        awaitClose {
            readerJob.cancel()
            TokenPipeHelper.closePipe(pfd)
            if (!isTerminal.get()) {
                try {
                    service.cancelInference(outgoing.requestId)
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Persist a client-side audit row on BindX (does not run inference).
     * Large prompts go out on promptPipe. A failed pipe is not retried as an in-band string.
     */
    fun recordSpokeAudit(
        prompt: String,
        responseText: String,
        modality: String = Modality.STT,
        sessionId: String? = null,
        routeUsed: String = "Platform SpeechRecognizer",
        durationMs: Long = 0L,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        timestampMs: Long = 0L,
        systemPrompt: String? = null,
        parentSessionId: String? = null,
        branchId: String? = null,
    ) {
        val baseRequest = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = prompt,
            systemPrompt = systemPrompt,
            modality = modality,
            parentSessionId = parentSessionId,
            branchId = branchId,
        )

        val request = try {
            TextPipeHelper.pipeIfNeeded(baseRequest)
        } catch (e: Exception) {
            Log.w("BindXClient", "recordSpokeAudit pipe failed: ${e.message}")
            return
        }

        try {
            service.recordSpokeAudit(
                request,
                responseText,
                routeUsed,
                durationMs,
                promptTokens,
                completionTokens,
                timestampMs
            )
        } catch (e: Exception) {
            if (prompt.startsWith("data:audio", ignoreCase = true)) {
                try {
                    val slim = request.copy(prompt = "", promptPipe = null)
                    service.recordSpokeAudit(
                        slim,
                        responseText,
                        routeUsed,
                        durationMs,
                        promptTokens,
                        completionTokens,
                        timestampMs
                    )
                } catch (retry: Exception) {
                    Log.w("BindXClient", "recordSpokeAudit failed: ${retry.message}")
                }
            } else {
                Log.w("BindXClient", "recordSpokeAudit failed: ${e.message}")
            }
        } finally {
            try { request.promptPipe?.close() } catch (_: Exception) {}
            FrameMemoryHelper.closeAll(request.frameMemories)
            AudioMemoryHelper.closeAll(request.audioMemories)
        }
    }


    /**
     * Convenience TEXT_TO_IMAGE helper (IMG-01.2.3). Builds [InferenceRequest] with [ImageGenerationParams].
     * Blank/0 image fields are unset so Hub prefs may fill; Important! Hub lock may still override.
     *
     * Emits typed image events: [InferenceEvent.DiffusionStep] per step,
     * sparse [InferenceEvent.PreviewFrame]s, one [InferenceEvent.ImageReady], then
     * [InferenceEvent.Complete]. No [InferenceEvent.Token]s: Lane 2 is empty for image turns.
     */
    fun generateImage(
        prompt: String,
        steps: Int = 0,
        cfgScale: Float = 0f,
        seed: Long = 0L,
        negativePrompt: String? = null,
        preferredModelId: String? = null,
        minTier: String = ModelTier.NANO,
        sessionId: String? = null,
        imageParams: ImageGenerationParams? = null,
        allowCloudFallback: Boolean = false,
        parentSessionId: String? = null,
        branchId: String? = null,
    ): Flow<InferenceEvent> {
        val params = imageParams ?: ImageGenerationParams(
            steps = steps,
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt
        )
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = prompt,
            modality = Modality.TEXT_TO_IMAGE,
            preferredModelId = preferredModelId,
            minTier = minTier,
            executionMode = ExecutionMode.INTERACTIVE,
            allowCloudFallback = allowCloudFallback,
            imageParams = params,
            parentSessionId = parentSessionId,
            branchId = branchId,
        )
        return streamEvents(request)
    }

    /**
     * Advanced API: Stream full lifecycle events including routing, consent intents, tokens, and metrics.
     */
    fun streamEvents(request: InferenceRequest): Flow<InferenceEvent> = callbackFlow {
        val isTerminal = AtomicBoolean(false)
        val statsDeferred = CompletableDeferred<InferenceStats>()
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {
                trySend(InferenceEvent.Routing(route))
            }

            override fun onComplete(stats: InferenceStats) {
                statsDeferred.complete(stats)
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                isTerminal.set(true)
                trySend(InferenceEvent.Error(errorCode, errorMessage))
                val ex = requestFailure(errorCode, errorMessage)
                statsDeferred.completeExceptionally(ex)
                close(ex)
            }

            override fun onConsentRequired(consentIntent: Intent) {
                try {
                    consentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(consentIntent)
                } catch (_: Exception) {}
                trySend(InferenceEvent.ConsentRequired(consentIntent))
            }

            override fun onParamsAcknowledged(ack: InferenceAck) {
                trySend(InferenceEvent.ParamsAcknowledged(ack))
            }

            override fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
                trySend(InferenceEvent.StatusUpdate(statusCode, detailMessage, elapsedMillis))
            }

            // TEXT_TO_IMAGE progress, previews, and the final image are typed
            // Lane 1 events. Lane 2 stays empty for image turns (POSIX EOF only).
            override fun onDiffusionProgress(progress: DiffusionProgress) {
                trySend(InferenceEvent.DiffusionStep(progress))
            }

            override fun onDiffusionPreview(preview: DiffusionPreview) {
                trySend(InferenceEvent.PreviewFrame(preview))
            }

            override fun onImageGenerated(image: GeneratedImage) {
                if (trySend(InferenceEvent.ImageReady(image)).isFailure) {
                    closeImageFd(image)
                }
            }

            override fun onContextTokens(contextTokens: Int) {
                trySend(InferenceEvent.ContextTokens(contextTokens))
            }

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {
                trySend(InferenceEvent.Prefill(promptTokens, prefillMs))
            }
        }

        val outgoing = try {
            TextPipeHelper.pipeIfNeeded(request)
        } catch (e: Exception) {
            FrameMemoryHelper.closeAll(request.frameMemories)
            AudioMemoryHelper.closeAll(request.audioMemories)
            close(e)
            return@callbackFlow
        }
        val ownsPipe = outgoing !== request

        val pfd = try {
            service.streamInference(outgoing, callback)
        } catch (e: DeadObjectException) {
            close(daemonTerminated("Daemon terminated during streamInference: ${e.message}"))
            return@callbackFlow
        } catch (e: Exception) {
            close(e)
            return@callbackFlow
        } finally {
            if (ownsPipe) {
                try { outgoing.promptPipe?.close() } catch (_: Exception) {}
            }
            FrameMemoryHelper.closeAll(outgoing.frameMemories)
            AudioMemoryHelper.closeAll(outgoing.audioMemories)
        }

        val readerJob = launch(Dispatchers.IO) {
            var accumulatedTokens = 0
            var receivedComplete = false
            var isFramed = false
            try {
                val bis = BufferedInputStream(TokenPipeHelper.openInputStream(pfd))
                bis.use { inputStream ->
                    bis.mark(5)
                    val b0 = bis.read()
                    if (b0 != -1) {
                        val b1 = bis.read()
                        val b2 = bis.read()
                        val b3 = bis.read()
                        val tag = bis.read()
                        bis.reset()
                        if (b0 == 0 && b1 == 0 && tag in 1..4) {
                            isFramed = true
                        }
                    }

                    if (isFramed) {
                        while (true) {
                            val frame = try {
                                TokenPipeHelper.readNextFrame(inputStream)
                            } catch (e: Exception) {
                                throw BindXException(
                                    BindXError.ERROR_PIPE_TRUNCATED,
                                    "Pipe read error before completion: ${e.message}"
                                )
                            } ?: break

                            when (frame) {
                                is TokenFrame.Chunk -> {
                                    accumulatedTokens++
                                    this@callbackFlow.send(InferenceEvent.Token(frame.text))
                                }
                                is TokenFrame.Flush -> {
                                    // Frame boundary flush
                                }
                                is TokenFrame.Complete -> {
                                    receivedComplete = true
                                    if (accumulatedTokens != frame.completionTokens) {
                                        throw BindXException(
                                            BindXError.ERROR_PIPE_TRUNCATED,
                                            "Token count drain assertion failed: expected ${frame.completionTokens}, received $accumulatedTokens"
                                        )
                                    }
                                    val synthStats = InferenceStats(
                                        finishReason = frame.finishReason,
                                        promptTokens = frame.promptTokens,
                                        completionTokens = frame.completionTokens,
                                        durationMs = frame.durationMs
                                    )
                                    statsDeferred.complete(synthStats)
                                    isTerminal.set(true)
                                    trySend(
                                        InferenceEvent.Complete(
                                            finishReason = frame.finishReason,
                                            promptTokens = frame.promptTokens,
                                            completionTokens = frame.completionTokens,
                                            durationMs = frame.durationMs,
                                            stats = synthStats
                                        )
                                    )
                                    close()
                                    return@use
                                }
                                is TokenFrame.Error -> {
                                    isTerminal.set(true)
                                    trySend(InferenceEvent.Error(frame.errorCode, frame.errorMessage))
                                    val ex = requestFailure(frame.errorCode, frame.errorMessage)
                                    statsDeferred.completeExceptionally(ex)
                                    close(ex)
                                    return@use
                                }
                            }
                        }
                    } else {
                        // Pure payload raw streaming (IPC-02.3).
                        // Stateful UTF-8 decode: a read() boundary can split a multi-byte
                        // character. Token = arbitrary stream slice, NOT one worker message.
                        // TEXT_TO_IMAGE writes nothing here: progress,
                        // previews, and the final image arrive as typed Lane 1 events.
                        val reader = InputStreamReader(inputStream, Charsets.UTF_8)
                        val buf = CharArray(16384)
                        while (true) {
                            val read = reader.read(buf)
                            if (read == -1) break
                            val text = String(buf, 0, read)
                            accumulatedTokens++
                            this@callbackFlow.send(InferenceEvent.Token(text))
                        }
                    }
                }

                if (isFramed && !receivedComplete && !isTerminal.get()) {
                    throw BindXException(
                        BindXError.ERROR_PIPE_TRUNCATED,
                        "Pipe closed with premature EOF before receiving COMPLETE frame (accumulated $accumulatedTokens tokens)"
                    )
                }

                if (!isFramed && !isTerminal.get()) {
                    val stats = try {
                        withTimeoutOrNull(500L) {
                            statsDeferred.await()
                        }
                    } catch (_: Exception) {
                        null
                    }
                    if (stats == null) {
                        if (!isTerminal.get()) {
                            val detail = "Inference worker process died (pipe EOF without AIDL onComplete)"
                            trySend(InferenceEvent.Error(BindXError.ERROR_WORKER_CRASHED, detail))
                            throw WorkerCrashedException(detail)
                        }
                    } else {
                        isTerminal.set(true)
                        trySend(
                            InferenceEvent.Complete(
                                finishReason = stats.finishReason,
                                promptTokens = stats.promptTokens,
                                completionTokens = stats.completionTokens,
                                durationMs = stats.durationMs,
                                stats = stats
                            )
                        )
                        close()
                    }
                }
            } catch (e: CancellationException) {
                // Flow cancelled by consumer; exit cleanly without marking terminal error
            } catch (e: DeadObjectException) {
                isTerminal.set(true)
                val detail = "Daemon terminated during inference: ${e.message}"
                trySend(InferenceEvent.Error(BindXError.ERROR_SERVICE_TERMINATED, detail))
                close(daemonTerminated(detail))
            } catch (e: Exception) {
                isTerminal.set(true)
                close(e)
            } finally {
                try { pfd.close() } catch (_: Exception) {}
            }
        }

        awaitClose {
            readerJob.cancel()
            TokenPipeHelper.closePipe(pfd)
            if (!isTerminal.get()) {
                try {
                    service.cancelInference(outgoing.requestId)
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Primary Streaming STT API: Stream 16 kHz audio chunks and receive transcribed tokens directly.
     *
     * @param chunks Flow of [AudioChunk]s (500ms sliding windows of 16 kHz 16-bit mono linear PCM).
     * @param preferredModelId Optional model ID to target a specific STT model.
     * @param sessionId Optional session identifier for conversational continuity.
     * @return Flow emitting partial word tokens as speech is recognized in real time.
     */
    fun streamAudio(
        chunks: Flow<AudioChunk>,
        preferredModelId: String? = null,
        sessionId: String? = null,
        parentSessionId: String? = null,
        branchId: String? = null,
    ): Flow<String> = callbackFlow {
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = "",
            modality = Modality.STT,
            preferredModelId = preferredModelId,
            executionMode = ExecutionMode.INTERACTIVE,
            parentSessionId = parentSessionId,
            branchId = branchId,
        )

        val isTerminal = AtomicBoolean(false)
        val ready = CompletableDeferred<Unit>()
        val callback = object : IAudioStreamCallback.Stub() {
            override fun onPartialToken(token: String) {
                trySend(token)
            }

            override fun onFinalTranscript(transcript: String) {
                isTerminal.set(true)
                ready.complete(Unit)
                close()
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                isTerminal.set(true)
                ready.complete(Unit)
                close(requestFailure(errorCode, errorMessage))
            }

            override fun onReady() {
                ready.complete(Unit)
            }

            override fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
                // Token-only Flow; lifecycle phases are available via streamAudioEvents().
            }
        }

        val audioMemory = try {
            service.startAudioStream(request, callback)
        } catch (e: Exception) {
            close(e)
            return@callbackFlow
        }
        if (audioMemory == null) {
            close(requestFailure(BindXError.ERROR_INTERNAL, "Failed to allocate audio SharedMemory ring buffer"))
            return@callbackFlow
        }
        val mapped = try {
            AudioRingMemoryHelper.mapReadWrite(audioMemory)
        } catch (e: Exception) {
            AudioRingMemoryHelper.discard(audioMemory)
            close(e)
            return@callbackFlow
        }

        val cleanedUp = AtomicBoolean(false)
        val cleanupMemory = {
            if (cleanedUp.compareAndSet(false, true)) {
                try { mapped.close() } catch (_: Exception) {}
                AudioRingMemoryHelper.discard(audioMemory)
            }
        }

        val chunkJob = launch {
            try {
                // Do not push PCM until the worker/model signals ready (cold-start ring overrun).
                ready.await()
                if (isTerminal.get()) return@launch
                var bytesWritten = 0L
                chunks.collect { chunk ->
                    val pcm = chunk.pcmData
                    if (pcm.isNotEmpty()) {
                        bytesWritten = AudioRingMemoryHelper.writeCircular(
                            buffer = mapped.byteBuffer,
                            pcmData = pcm,
                            writeOffset = bytesWritten,
                        )
                        service.advanceAudioWritePointer(request.requestId, bytesWritten)
                    }
                    if (chunk.isLast) {
                        service.endAudioStream(request.requestId)
                    }
                }
                service.endAudioStream(request.requestId)
            } catch (e: Exception) {
                try {
                    service.cancelInference(request.requestId)
                } catch (_: Exception) {}
                close(e)
            } finally {
                cleanupMemory()
            }
        }

        awaitClose {
            chunkJob.cancel()
            cleanupMemory()
            if (!isTerminal.get()) {
                try {
                    service.cancelInference(request.requestId)
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Convenience wrapper to stream raw linear PCM byte chunks (16 kHz mono 16-bit).
     */
    fun streamAudioPcm(
        pcmChunks: Flow<ByteArray>,
        preferredModelId: String? = null,
        sessionId: String? = null,
        parentSessionId: String? = null,
        branchId: String? = null,
    ): Flow<String> {
        var seq = 0L
        return streamAudio(
            chunks = pcmChunks.map { bytes ->
                AudioChunk(
                    pcmData = bytes,
                    sequenceNumber = seq++,
                    timestampMs = System.currentTimeMillis()
                )
            },
            preferredModelId = preferredModelId,
            sessionId = sessionId,
            parentSessionId = parentSessionId,
            branchId = branchId,
        )
    }

    /**
     * Advanced Streaming STT API: Stream full lifecycle [AudioStreamEvent]s (partials, final transcript, errors).
     */
    fun streamAudioEvents(
        chunks: Flow<AudioChunk>,
        request: InferenceRequest = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            prompt = "",
            modality = Modality.STT,
            executionMode = ExecutionMode.INTERACTIVE
        )
    ): Flow<AudioStreamEvent> = callbackFlow {
        val isTerminal = AtomicBoolean(false)
        val ready = CompletableDeferred<Unit>()
        val callback = object : IAudioStreamCallback.Stub() {
            override fun onPartialToken(token: String) {
                trySend(AudioStreamEvent.PartialToken(token))
            }

            override fun onFinalTranscript(transcript: String) {
                isTerminal.set(true)
                ready.complete(Unit)
                trySend(AudioStreamEvent.FinalTranscript(transcript))
                close()
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                isTerminal.set(true)
                ready.complete(Unit)
                trySend(AudioStreamEvent.Error(errorCode, errorMessage))
                close(requestFailure(errorCode, errorMessage))
            }

            override fun onReady() {
                if (ready.complete(Unit)) {
                    trySend(AudioStreamEvent.Ready)
                }
            }

            override fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
                trySend(AudioStreamEvent.StatusUpdate(statusCode, detailMessage, elapsedMillis))
            }
        }

        val audioMemory = try {
            service.startAudioStream(request, callback)
        } catch (e: Exception) {
            close(e)
            return@callbackFlow
        }
        if (audioMemory == null) {
            close(requestFailure(BindXError.ERROR_INTERNAL, "Failed to allocate audio SharedMemory ring buffer"))
            return@callbackFlow
        }
        val mapped = try {
            AudioRingMemoryHelper.mapReadWrite(audioMemory)
        } catch (e: Exception) {
            AudioRingMemoryHelper.discard(audioMemory)
            close(e)
            return@callbackFlow
        }

        val cleanedUp = AtomicBoolean(false)
        val cleanupMemory = {
            if (cleanedUp.compareAndSet(false, true)) {
                try { mapped.close() } catch (_: Exception) {}
                AudioRingMemoryHelper.discard(audioMemory)
            }
        }

        val chunkJob = launch {
            try {
                // Gate chunk writes until STT worker/model is ready (avoids 64KB ring overrun).
                ready.await()
                if (isTerminal.get()) return@launch
                var bytesWritten = 0L
                chunks.collect { chunk ->
                    val pcm = chunk.pcmData
                    if (pcm.isNotEmpty()) {
                        bytesWritten = AudioRingMemoryHelper.writeCircular(
                            buffer = mapped.byteBuffer,
                            pcmData = pcm,
                            writeOffset = bytesWritten,
                        )
                        service.advanceAudioWritePointer(request.requestId, bytesWritten)
                    }
                    if (chunk.isLast) {
                        service.endAudioStream(request.requestId)
                    }
                }
                service.endAudioStream(request.requestId)
            } catch (e: Exception) {
                try {
                    service.cancelInference(request.requestId)
                } catch (_: Exception) {}
                close(e)
            } finally {
                cleanupMemory()
            }
        }

        awaitClose {
            chunkJob.cancel()
            cleanupMemory()
            if (!isTerminal.get()) {
                try {
                    service.cancelInference(request.requestId)
                } catch (_: Exception) {}
            }
        }
    }

    fun getAvailableModels(modality: String = Modality.TEXT_LLM): List<DiscoveredModel> {
        val jsonStr = try {
            service.getAvailableModelsJson(modality)
        } catch (_: Exception) {
            "[]"
        }
        val result = mutableListOf<DiscoveredModel>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(
                    DiscoveredModel(
                        id = obj.getString("id"),
                        displayName = obj.getString("displayName"),
                        modality = obj.getString("modality"),
                        tier = obj.getString("tier"),
                        sizeBytes = obj.optLong("sizeBytes", 0L),
                        isResident = obj.optBoolean("isResident", false),
                        sttMode = obj.optString("sttMode", ""),
                        contextWindow = obj.optInt("contextWindow", 0),
                        format = obj.optString("format", ""),
                        modalitiesCsv = obj.optString("modalitiesCsv", ""),
                        maxImageEdge = obj.optInt("maxImageEdge", 1024),
                        voices = obj.optJSONArray("voices")?.let { arr ->
                            (0 until arr.length()).map { arr.getString(it) }
                        } ?: emptyList(),
                        ttsRules = obj.optString("ttsRules", ""),
                        acceleration = obj.optString("acceleration", ""),
                    )
                )
            }
        } catch (_: Exception) {}
        return result
    }

    /**
     * Preferred Hub STT path from installed models.
     * Streaming Sherpa wins over batch Whisper when both are present.
     */
    fun preferredSttMode(): HubSttMode {
        val stt = getAvailableModels(Modality.STT)
        if (stt.any { it.sttMode.equals(HubSttMode.STREAMING.json, ignoreCase = true) }) {
            return HubSttMode.STREAMING
        }
        if (stt.any { it.sttMode.equals(HubSttMode.BATCH.json, ignoreCase = true) }) {
            return HubSttMode.BATCH
        }
        // Legacy catalogs without sttMode: capability alone means some STT exists — treat as batch.
        if (stt.isNotEmpty() || hasCapability(Modality.STT)) {
            return HubSttMode.BATCH
        }
        return HubSttMode.NONE
    }

    companion object {
        /** Client-minted session id. The daemon namespaces it with the calling uid and package. */
        fun newSessionId(): String = UUID.randomUUID().toString()

        const val BINDX_RUNTIME_PACKAGE = "org.bindx.runtime"
        const val BINDX_ACTION = "org.bindx.runtime.service.BIND"

        fun isInstalled(context: Context): Boolean {
            return isPackageInstalled(context, BINDX_RUNTIME_PACKAGE)
        }

        private fun isPackageInstalled(context: Context, packageName: String): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(packageName, 0)
                }
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun openInstallPage(context: Context) {
            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(marketIntent)
            } catch (_: Exception) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(webIntent)
                } catch (_: Exception) {
                    android.widget.Toast.makeText(
                        context,
                        "BindX runtime daemon is required. Please install BindX APK.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        fun openBindX(context: Context) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(BINDX_RUNTIME_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } else {
                openInstallPage(context)
            }
        }

        const val EXTRA_TUNE_MODEL_ID = "EXTRA_TUNE_MODEL_ID"
        const val EXTRA_TUNE_FOCUS = "EXTRA_TUNE_FOCUS"
        const val TUNE_FOCUS_MAX_TOKENS = "max_tokens"

        /**
         * Opens the BindX Hub on [modelId]'s tuning sheet, scrolled to and highlighting the [focus] control
         * (for example [TUNE_FOCUS_MAX_TOKENS]). Falls back to the install page when the Hub is missing.
         */
        fun openModelTuning(context: Context, modelId: String, focus: String? = null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(BINDX_RUNTIME_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launchIntent.putExtra(EXTRA_TUNE_MODEL_ID, modelId)
                if (focus != null) launchIntent.putExtra(EXTRA_TUNE_FOCUS, focus)
                context.startActivity(launchIntent)
            } else {
                openInstallPage(context)
            }
        }

        /**
         * Connects to the local BindX Model Binder daemon with upfront multi-modality scoping (SEC-03).
         * Enables automatic reconnection by default so client connections recover across daemon restarts,
         * background evictions, and application updates: at most [org.bindx.core.BindXRetry.MAX_RETRIES]
         * attempts after a loss, then [onError] gets [BindXReconnectExhaustedException] and reconnecting stops.
         * A successful connect starts a fresh budget.
         */
        fun connect(
            context: Context,
            requestedModalities: Set<String>,
            onReady: (BindXClient) -> Unit,
            onError: ((Throwable) -> Unit)? = null,
            autoReconnect: Boolean = true,
            reconnectDelayMs: Long = 2500L,
        ): ServiceConnection? {
            val appContext = context.applicationContext
            val intent = Intent(BINDX_ACTION).apply {
                setPackage(BINDX_RUNTIME_PACKAGE)
            }

            var flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                flags = flags or Context.BIND_INCLUDE_CAPABILITIES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                flags = flags or Context.BIND_ALLOW_ACTIVITY_STARTS
            }

            val connection = ReconnectingServiceConnection(
                appContext = appContext,
                intent = intent,
                flags = flags,
                requestedModalities = requestedModalities,
                onReady = onReady,
                onError = onError,
                autoReconnect = autoReconnect,
                reconnectDelayMs = reconnectDelayMs,
            )

            val bound = connection.doBind()
            if (!bound && !autoReconnect) {
                return null
            }
            return connection
        }

        class ReconnectingServiceConnection(
            private val appContext: Context,
            private val intent: Intent,
            private val flags: Int,
            private val requestedModalities: Set<String>,
            private val onReady: (BindXClient) -> Unit,
            private val onError: ((Throwable) -> Unit)?,
            private val autoReconnect: Boolean,
            private val reconnectDelayMs: Long,
        ) : ServiceConnection {
            @Volatile
            private var isDisposed = false
            private val budget = ReconnectBudget()
            private val handler = Handler(Looper.getMainLooper())
            private val reconnectRunnable = Runnable {
                if (!isDisposed) {
                    doBind()
                }
            }

            fun unbind() {
                isDisposed = true
                handler.removeCallbacks(reconnectRunnable)
                try {
                    appContext.unbindService(this)
                } catch (_: Exception) {}
            }

            internal fun doBind(): Boolean {
                if (isDisposed) return false
                return try {
                    val bound = appContext.bindService(intent, this, flags)
                    if (!bound) {
                        onError?.invoke(
                            IllegalStateException("Failed to bind to BindX daemon. Ensure BindX is installed and running.")
                        )
                        if (autoReconnect && !isDisposed) {
                            scheduleReconnect()
                        }
                    }
                    bound
                } catch (e: Exception) {
                    onError?.invoke(e)
                    if (autoReconnect && !isDisposed) {
                        scheduleReconnect()
                    }
                    false
                }
            }

            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null) {
                    onError?.invoke(IllegalStateException("Received null IBinder from BindX daemon"))
                    if (autoReconnect && !isDisposed) {
                        scheduleReconnect()
                    }
                    return
                }
                budget.reset()
                val aidlService = IBindXService.Stub.asInterface(binder)
                try {
                    aidlService.registerSession(requestedModalities.toList())
                } catch (_: Exception) {}
                onReady(BindXClient(appContext, aidlService))
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                onError?.invoke(IllegalStateException("BindX service disconnected"))
                if (autoReconnect && !isDisposed) {
                    scheduleReconnect()
                }
            }

            override fun onBindingDied(name: ComponentName?) {
                onError?.invoke(IllegalStateException("BindX binding died"))
                try {
                    appContext.unbindService(this)
                } catch (_: Exception) {}
                if (autoReconnect && !isDisposed) {
                    scheduleReconnect()
                }
            }

            private fun scheduleReconnect() {
                if (isDisposed) return
                handler.removeCallbacks(reconnectRunnable)
                if (!budget.tryTake()) {
                    onError?.invoke(BindXReconnectExhaustedException(budget.maxRetries))
                    return
                }
                handler.postDelayed(reconnectRunnable, reconnectDelayMs)
            }
        }
    }

    private fun closeImageFd(image: GeneratedImage) {
        try {
            image.imageFd?.close()
        } catch (_: Exception) {
        }
    }

    private fun requestFailure(errorCode: Int, errorMessage: String): BindXException {
        if (errorCode == BindXError.ERROR_WORKER_CRASHED) {
            return WorkerCrashedException(errorMessage)
        }
        return BindXException(errorCode, errorMessage)
    }

    private fun daemonTerminated(message: String): BindXException {
        connectionState = DaemonConnectionState.DISCONNECTED
        return BindXException(BindXError.ERROR_SERVICE_TERMINATED, message)
    }
}

open class BindXException(val errorCode: Int, message: String) :
    RuntimeException("BindX error [$errorCode]: $message")

class WorkerCrashedException(message: String) :
    BindXException(BindXError.ERROR_WORKER_CRASHED, message)
