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
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.core.InferenceStats
import org.bindx.core.TextPipeHelper
import org.bindx.core.TokenPipeHelper
import org.json.JSONArray
import org.json.JSONObject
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
    val visionPatchPx: Int = 0,
    val visionMinTokens: Int = 0,
    val visionMaxTokens: Int = 0,
    val visionTokenBudget: Int = 0,
    val visionTokenBudgetImportant: Boolean = false,
    val visionMaxEdgeImportant: Boolean = false,
    val visionVideoTokenBudget: Int = 0,
    /** Available voice prompts for TTS models (e.g. Phonon, Piper). */
    val voices: List<String> = emptyList(),
    /** Comma-separated speech rules from the model folder, for example `numbers`. */
    val ttsRules: String = "",
    /** The model's saved acceleration setting as a request profile (AUTO / GPU / NPU / CPU); empty if the daemon does not report it. */
    val acceleration: String = "",
    /** SHA-256 of the weight files already hashed. Empty until the daemon finishes a file. */
    val fileSha256s: List<String> = emptyList(),
    /** False while the daemon is still hashing this model's files. Missing JSON counts as settled. */
    val digestSettled: Boolean = true,
    /** Whether this model routes across external Web API / Cloud endpoints (AST-05.10.4). */
    val isCloud: Boolean = false,
    /** External Web API provider / author name (e.g. OpenAI, Anthropic, OpenRouter, LM Studio). */
    val providerName: String = "",
    /** Whether the model is currently accessible and ready for inference. */
    val isAvailable: Boolean = true,
    /** Diagnostic error description if the model or its remote endpoint is inaccessible. */
    val classificationError: String? = null,
    /** Modalities this row is the stored favorite for, comma-separated. Empty when it is not a favorite. */
    val favoriteModalities: String = "",
    /** Known tool-call capability. Null when the daemon omitted the key because the fact is still unknown. */
    val canCallTools: Boolean? = null,
    /** Known thinking/reasoning capability for local templates. Null when unknown or cloud-governed. */
    val canThink: Boolean? = null,
    /** Whether Hub tuning currently has thinking enabled (tier != OFF) for this model. */
    val hubThinkingEnabled: Boolean = true,
    /** Whether Hub tuning has thinking set to Off and locked with Important!. */
    val hubThinkingLockedOff: Boolean = false,
    /** Currently loaded context window length in the daemon worker, or 0 when not loaded. */
    val loadedContextWindow: Int = 0,
    /** Whether Grow-To-Ceiling context scaling is enabled for this model. */
    val growContext: Boolean = false,
    /** Server-declared supported reasoning effort levels (e.g. `low`, `high`, `xhigh`), empty when unconstrained. */
    val supportedReasoningEfforts: List<String> = emptyList(),
)

/**
 * Snapshot of a model's context capacity settings, limits, and device memory state (ENG-16.3.5).
 * Returned by [BindXClient.getModelContextTuning] and [BindXClient.setModelContextTuning].
 */
data class ModelContextTuning(
    val modelId: String,
    val displayName: String,
    val modality: String,
    val isCloud: Boolean = false,
    val supportsContextControl: Boolean = false,
    val supportsGrow: Boolean = false,
    val savedContextTokens: Int = 0,
    val loadedContextTokens: Int = 0,
    val maxAnswerTokens: Int = 0,
    val growToCeiling: Boolean = false,
    val sliderMin: Int = 512,
    val sliderStep: Int = 512,
    val sliderMax: Int = 512,
    val typedMin: Int = 512,
    val typedMax: Int = 512,
    val recommendedContext: Int = 0,
    val recommendedSource: String = "",
    val weightBytes: Long = 0L,
    val accelerator: String = "",
    val hasProjector: Boolean = false,
    val cachedBinaryBytes: Long = 0L,
    val moeCacheBytes: Long = 0L,
    val availRamBytes: Long = 0L,
    val totalRamBytes: Long = 0L,
    val lowMemory: Boolean = false,
    val memoryMeasured: Boolean = false,
    val lmkdRejected: Int = 0,
    val lmkdLoaded: Int = 0,
)

/**
 * Parses serialized [ModelContextTuning] JSON from [IBindXService.getModelContextTuningJson] or
 * [IBindXService.setModelContextTuning]. Returns null when [json] is blank, malformed, or lacks a valid `modelId`.
 */
fun parseModelContextTuning(json: String): ModelContextTuning? {
    val trimmed = json.trim()
    if (trimmed.isEmpty()) return null
    return try {
        val obj = JSONObject(trimmed)
        val modelId = obj.optString("modelId", "").trim()
        if (modelId.isEmpty()) return null
        ModelContextTuning(
            modelId = modelId,
            displayName = obj.optString("displayName", modelId),
            modality = obj.optString("modality", ""),
            isCloud = obj.optBoolean("isCloud", false),
            supportsContextControl = obj.optBoolean("supportsContextControl", false),
            supportsGrow = obj.optBoolean("supportsGrow", false),
            savedContextTokens = obj.optInt("savedContextTokens", 0),
            loadedContextTokens = obj.optInt("loadedContextTokens", 0),
            maxAnswerTokens = obj.optInt("maxAnswerTokens", 0),
            growToCeiling = obj.optBoolean("growToCeiling", false),
            sliderMin = obj.optInt("sliderMin", 512),
            sliderStep = obj.optInt("sliderStep", 512),
            sliderMax = obj.optInt("sliderMax", 512),
            typedMin = obj.optInt("typedMin", 512),
            typedMax = obj.optInt("typedMax", 512),
            recommendedContext = obj.optInt("recommendedContext", 0),
            recommendedSource = obj.optString("recommendedSource", ""),
            weightBytes = obj.optLong("weightBytes", 0L),
            accelerator = obj.optString("accelerator", ""),
            hasProjector = obj.optBoolean("hasProjector", false),
            cachedBinaryBytes = obj.optLong("cachedBinaryBytes", 0L),
            moeCacheBytes = obj.optLong("moeCacheBytes", 0L),
            availRamBytes = obj.optLong("availRamBytes", 0L),
            totalRamBytes = obj.optLong("totalRamBytes", 0L),
            lowMemory = obj.optBoolean("lowMemory", false),
            memoryMeasured = obj.optBoolean("memoryMeasured", false),
            lmkdRejected = obj.optInt("lmkdRejected", 0),
            lmkdLoaded = obj.optInt("lmkdLoaded", 0),
        )
    } catch (_: Exception) {
        null
    }
}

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

    /**
     * Resolves the best available user-permitted model matching [constraint] (AST-05.1).
     * Returns null when disconnected, on IPC failure, or when `allowFallback == false` and no model matches.
     */
    fun resolveModel(constraint: org.bindx.core.ModelConstraint): org.bindx.core.ModelAssigned? {
        return try {
            service.resolveModel(constraint)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Registers a batched [AiRecipe] with BindX Service and returns a quiet-by-default
     * [EnsureReadyResult] (AST-04.1). Apps never assume Model Manager is installed.
     */
    fun ensureReady(recipe: org.bindx.core.AiRecipe): EnsureReadyResult {
        return try {
            val resolution = service.registerRecipe(recipe)
            if (resolution.allSatisfied) {
                EnsureReadyResult.Ready(resolution)
            } else {
                val unmetIds = resolution.groups.filter { !it.satisfied }.map { it.groupId }.toSet()
                val unmetGroups = recipe.groups.filter { it.groupId in unmetIds }
                EnsureReadyResult.Degraded(resolution, unmetGroups)
            }
        } catch (_: Exception) {
            EnsureReadyResult.ServiceMissing(
                installIntent = buildRuntimeInstallIntent(recipe),
                referrerQuery = recipe.toReferrerQuery(),
            )
        }
    }

    fun getAvailableModelsJson(modality: String = Modality.TEXT_LLM): String {
        return try {
            service.getAvailableModelsJson(modality)
        } catch (e: Exception) {
            "[]"
        }
    }

    fun getAvailablePlatformToolsJson(): String {
        return try {
            service.getAvailablePlatformToolsJson() ?: "[]"
        } catch (_: Exception) {
            "[]"
        }
    }

    fun getAvailablePlatformTools(): List<PlatformToolDescriptor> =
        parsePlatformToolsJson(getAvailablePlatformToolsJson())

    suspend fun executePlatformTool(
        requestId: String,
        toolName: String,
        argumentsJson: String,
        optionsJson: String = "{}",
    ): PlatformToolResult {
        return try {
            val pfd = withContext(Dispatchers.IO) {
                service.executePlatformTool(requestId, toolName, argumentsJson, optionsJson)
            } ?: return PlatformToolResult(ok = false, error = "Platform tool returned no response pipe.")

            val raw = withContext(Dispatchers.IO) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
                    stream.bufferedReader(Charsets.UTF_8).readText()
                }
            }
            parsePlatformToolResultJson(raw)
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelPlatformTool(requestId)
            throw e
        } catch (e: Exception) {
            PlatformToolResult(ok = false, error = e.message ?: "Platform tool execution failed.")
        }
    }

    fun cancelPlatformTool(requestId: String) {
        try {
            service.cancelPlatformTool(requestId)
        } catch (_: Exception) {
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
     * Whether the resident GGUF chat template can call tools.
     * 1 yes, 0 no, -1 when no template is resident, a turn holds the model, or the call fails.
     */
    fun templateSupportsTools(): Int {
        return try {
            service.templateSupportsTools()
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
     * Unplayed WAV and speech text not yet sent to TTS. Negative values clear the report.
     * A failure is ignored: the worker then keeps sentence-boundary yields.
     */
    fun reportSpeechPace(queuedAudioMs: Int, unsentChars: Int) {
        try {
            service.reportSpeechPace(queuedAudioMs, unsentChars)
        } catch (_: Exception) {
        }
    }

    /**
     * Primary API: Stream token strings directly using Kotlin Coroutines Flow.
     */
    fun prompt(
        text: String,
        systemPrompt: String? = null,
        modality: String = Modality.TEXT_LLM,
        minTier: String = ModelTier.NANO,
        allowWebApi: Boolean = true,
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
            allowWebApi = allowWebApi,
            textParams = resolvedText,
            parentSessionId = parentSessionId,
            branchId = branchId,
        )
        val outgoing = try {
            withContext(Dispatchers.IO) { TextPipeHelper.pipeIfNeeded(request) }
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

            override fun onAudioChunk(pcm: ByteArray, sampleRate: Int) {
                // Token-only Flow; audio is available via streamEvents().
            }

            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned) {
                // Token-only Flow; structured assignment is available via streamEvents().
            }
        }

        val pfd = try {
            withContext(Dispatchers.IO) { service.streamInference(outgoing, callback) }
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

        val readerJob = launchTokenPipeReader(
            pfd = pfd,
            isTerminal = isTerminal,
            statsDeferred = statsDeferred,
            sink = TokenPipeSink(onText = { text -> send(text) }),
            requestFailure = ::requestFailure,
            daemonTerminated = ::daemonTerminated,
        )

        awaitClose {
            readerJob.cancel()
            TokenPipeHelper.closePipe(pfd)
            if (!isTerminal.get()) {
                launch(Dispatchers.IO + NonCancellable) {
                    try {
                        service.cancelInference(outgoing.requestId)
                    } catch (_: Exception) {}
                }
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
        allowWebApi: Boolean = true,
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
            allowWebApi = allowWebApi,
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

            override fun onAudioChunk(pcm: ByteArray, sampleRate: Int) {
                trySend(InferenceEvent.AudioChunk(pcm, sampleRate))
            }

            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned) {
                trySend(InferenceEvent.ModelAssigned(assigned))
            }
        }

        val outgoing = try {
            withContext(Dispatchers.IO) { TextPipeHelper.pipeIfNeeded(request) }
        } catch (e: Exception) {
            FrameMemoryHelper.closeAll(request.frameMemories)
            AudioMemoryHelper.closeAll(request.audioMemories)
            close(e)
            return@callbackFlow
        }
        val ownsPipe = outgoing !== request

        val pfd = try {
            withContext(Dispatchers.IO) { service.streamInference(outgoing, callback) }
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

        val readerJob = launchTokenPipeReader(
            pfd = pfd,
            isTerminal = isTerminal,
            statsDeferred = statsDeferred,
            sink = TokenPipeSink(
                onText = { text -> send(InferenceEvent.Token(text)) },
                onComplete = { stats ->
                    send(
                        InferenceEvent.Complete(
                            finishReason = stats.finishReason,
                            promptTokens = stats.promptTokens,
                            completionTokens = stats.completionTokens,
                            durationMs = stats.durationMs,
                            stats = stats
                        )
                    )
                },
                onFramedError = { code, message ->
                    send(InferenceEvent.Error(code, message))
                },
                onWorkerCrashed = { detail ->
                    send(InferenceEvent.Error(BindXError.ERROR_WORKER_CRASHED, detail))
                },
                onDaemonDied = { detail ->
                    send(InferenceEvent.Error(BindXError.ERROR_SERVICE_TERMINATED, detail))
                },
            ),
            requestFailure = ::requestFailure,
            daemonTerminated = ::daemonTerminated,
        )

        awaitClose {
            readerJob.cancel()
            TokenPipeHelper.closePipe(pfd)
            if (!isTerminal.get()) {
                launch(Dispatchers.IO + NonCancellable) {
                    try {
                        service.cancelInference(outgoing.requestId)
                    } catch (_: Exception) {}
                }
            }
        }
    }

    /**
     * Load [modelId] for [modality] and return. No prompt is sent, and the Hub writes no Inspector row.
     * Events are status, completion, and errors. Anything the worker emits while warming a speech
     * graph is discarded.
     *
     * [voice] is the speech-out voice for a model that speaks through its own weights. Text and
     * ONNX voices ignore it.
     */
    fun load(
        modelId: String,
        modality: String = Modality.TEXT_LLM,
        voice: String? = null,
    ): Flow<InferenceEvent> = callbackFlow {
        val requestId = UUID.randomUUID().toString()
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

            override fun onParamsAcknowledged(ack: InferenceAck) {}

            override fun onStatusUpdate(statusCode: Int, detailMessage: String, elapsedMillis: Long) {
                trySend(InferenceEvent.StatusUpdate(statusCode, detailMessage, elapsedMillis))
            }

            override fun onDiffusionProgress(progress: DiffusionProgress) {}

            override fun onDiffusionPreview(preview: DiffusionPreview) {}

            override fun onImageGenerated(image: GeneratedImage) {
                closeImageFd(image)
            }

            override fun onContextTokens(contextTokens: Int) {}

            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}

            override fun onAudioChunk(pcm: ByteArray, sampleRate: Int) {}

            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned) {}
        }

        val pfd = try {
            withContext(Dispatchers.IO) { service.loadModel(requestId, modelId, modality, voice.orEmpty(), callback) }
        } catch (e: DeadObjectException) {
            close(daemonTerminated("Daemon terminated during loadModel: ${e.message}"))
            return@callbackFlow
        } catch (e: Exception) {
            close(e)
            return@callbackFlow
        }

        val readerJob = launchTokenPipeReader(
            pfd = pfd,
            isTerminal = isTerminal,
            statsDeferred = statsDeferred,
            sink = TokenPipeSink(
                onText = { _ -> },
                onComplete = { stats ->
                    send(
                        InferenceEvent.Complete(
                            finishReason = stats.finishReason,
                            promptTokens = stats.promptTokens,
                            completionTokens = stats.completionTokens,
                            durationMs = stats.durationMs,
                            stats = stats,
                        ),
                    )
                },
                onFramedError = { code, message ->
                    send(InferenceEvent.Error(code, message))
                },
                onWorkerCrashed = { detail ->
                    send(InferenceEvent.Error(BindXError.ERROR_WORKER_CRASHED, detail))
                },
                onDaemonDied = { detail ->
                    send(InferenceEvent.Error(BindXError.ERROR_SERVICE_TERMINATED, detail))
                },
            ),
            requestFailure = ::requestFailure,
            daemonTerminated = ::daemonTerminated,
        )

        awaitClose {
            readerJob.cancel()
            TokenPipeHelper.closePipe(pfd)
            if (!isTerminal.get()) {
                launch(Dispatchers.IO + NonCancellable) {
                    try {
                        service.cancelInference(requestId)
                    } catch (_: Exception) {}
                }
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

        pumpAudioRing(
            service = service,
            request = request,
            chunks = chunks,
            isTerminal = isTerminal,
            ready = ready,
            callback = callback,
            requestFailure = ::requestFailure,
        )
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

        pumpAudioRing(
            service = service,
            request = request,
            chunks = chunks,
            isTerminal = isTerminal,
            ready = ready,
            callback = callback,
            requestFailure = ::requestFailure,
        )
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
                        visionPatchPx = obj.optInt("visionPatchPx", 0),
                        visionMinTokens = obj.optInt("visionMinTokens", 0),
                        visionMaxTokens = obj.optInt("visionMaxTokens", 0),
                        visionTokenBudget = obj.optInt("visionTokenBudget", 0),
                        visionTokenBudgetImportant = obj.optBoolean("visionTokenBudgetImportant", false),
                        visionMaxEdgeImportant = obj.optBoolean("visionMaxEdgeImportant", false),
                        visionVideoTokenBudget = obj.optInt("visionVideoTokenBudget", 0),
                        voices = obj.optJSONArray("voices")?.let { arr ->
                            (0 until arr.length()).map { arr.getString(it) }
                        } ?: emptyList(),
                        ttsRules = obj.optString("ttsRules", ""),
                        acceleration = obj.optString("acceleration", ""),
                        fileSha256s = obj.optJSONArray("fileSha256s")?.let { arr ->
                            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
                        } ?: emptyList(),
                        digestSettled = obj.optBoolean("digestSettled", true),
                        isCloud = obj.optBoolean("isCloud", false),
                        providerName = obj.optString("providerName", ""),
                        isAvailable = obj.optBoolean("isAvailable", true),
                        classificationError = obj.optString("classificationError", "").takeIf { it.isNotBlank() },
                        favoriteModalities = obj.optString("favoriteModalities", ""),
                        canCallTools = if (obj.has("canCallTools") && !obj.isNull("canCallTools")) {
                            obj.getBoolean("canCallTools")
                        } else {
                            null
                        },
                        canThink = if (obj.has("canThink") && !obj.isNull("canThink")) {
                            obj.getBoolean("canThink")
                        } else {
                            null
                        },
                        hubThinkingEnabled = obj.optBoolean("hubThinkingEnabled", true),
                        hubThinkingLockedOff = obj.optBoolean("hubThinkingLockedOff", false),
                        loadedContextWindow = obj.optInt("loadedContextWindow", 0),
                        growContext = obj.optBoolean("growContext", false),
                        supportedReasoningEfforts = obj.optJSONArray("supportedReasoningEfforts")?.let { arr ->
                            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
                        } ?: emptyList(),
                    )
                )
            }
        } catch (_: Exception) {}
        return result
    }

    /**
     * Fetches the daemon's current context tuning and RAM snapshot for [modelId] (ENG-16.3.5).
     */
    suspend fun getModelContextTuning(modelId: String): ModelContextTuning? = withContext(Dispatchers.IO) {
        try {
            parseModelContextTuning(service.getModelContextTuningJson(modelId))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Saves updated context ceiling and Grow-To-Ceiling preference for [modelId] on the daemon and returns
     * the refreshed [ModelContextTuning] snapshot (ENG-16.3.5).
     */
    suspend fun setModelContextTuning(
        modelId: String,
        contextTokens: Int,
        growToCeiling: Boolean,
    ): ModelContextTuning? = withContext(Dispatchers.IO) {
        try {
            parseModelContextTuning(service.setModelContextTuning(modelId, contextTokens, growToCeiling))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Preferred Hub STT path from installed models.
     * Streaming Sherpa wins over batch Whisper when both are present.
     */
    fun preferredSttMode(): HubSttMode =
        resolvePreferredSttMode(getAvailableModels(Modality.STT)) { hasCapability(Modality.STT) }

    companion object {
        /** Client-minted session id. The daemon namespaces it with the calling uid and package. */
        fun newSessionId(): String = UUID.randomUUID().toString()

        const val BINDX_RUNTIME_PACKAGE = "org.bindx.runtime"
        const val BINDX_ACTION = "org.bindx.runtime.service.BIND"

        const val BINDX_MANAGER_PACKAGE = "org.bindx.manager"
        const val ACTION_DOWNLOAD_MODEL = "org.bindx.manager.action.DOWNLOAD_MODEL"
        const val ACTION_FULFILL_RECIPE = "org.bindx.manager.action.FULFILL_RECIPE"
        const val EXTRA_MODEL_ID = "EXTRA_MODEL_ID"
        const val EXTRA_MODALITY = "EXTRA_MODALITY"
        const val EXTRA_PACKAGE_PAYLOAD = "EXTRA_PACKAGE_PAYLOAD"
        const val EXTRA_CALLING_APP_NAME = "EXTRA_CALLING_APP_NAME"
        const val EXTRA_WISHLIST_PAYLOAD = "EXTRA_WISHLIST_PAYLOAD"

        /**
         * Debug-only override redirecting `market://details?id=org.bindx.runtime` intents to a
         * Mock Play Store package for onboarding harness verification (AST-04.4).
         */
        @Volatile
        var mockPlayStorePackage: String? = null

        fun isInstalled(context: Context): Boolean {
            return isPackageInstalled(context, BINDX_RUNTIME_PACKAGE)
        }

        fun buildRuntimeInstallIntent(recipe: org.bindx.core.AiRecipe): Intent {
            val referrer = recipe.toReferrerQuery()
            val encodedReferrer = Uri.encode(referrer)
            val uri = Uri.parse("market://details?id=$BINDX_RUNTIME_PACKAGE&referrer=$encodedReferrer")
            return Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                mockPlayStorePackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                    setPackage(pkg)
                    putExtra(Intent.EXTRA_REFERRER, Uri.parse("bindx://referrer?$referrer"))
                }
            }
        }

        fun checkServiceOrBuildInstall(
            context: Context,
            recipe: org.bindx.core.AiRecipe,
        ): EnsureReadyResult.ServiceMissing? {
            if (isInstalled(context)) return null
            return EnsureReadyResult.ServiceMissing(
                installIntent = buildRuntimeInstallIntent(recipe),
                referrerQuery = recipe.toReferrerQuery(),
            )
        }

        fun isManagerInstalled(context: Context): Boolean {
            return isPackageInstalled(context, BINDX_MANAGER_PACKAGE)
        }

        fun openManagerInstallPage(context: Context) {
            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$BINDX_MANAGER_PACKAGE")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(marketIntent)
            } catch (_: Exception) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$BINDX_MANAGER_PACKAGE"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(webIntent)
                } catch (_: Exception) {
                    android.widget.Toast.makeText(
                        context,
                        "BindX Model Manager is required. Please install BindX Manager APK.",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }

        fun buildDownloadIntent(
            modelId: String? = null,
            modality: String? = null,
            callingAppName: String? = null,
            packagePayload: String? = null,
        ): Intent = Intent(ACTION_DOWNLOAD_MODEL).apply {
            setPackage(BINDX_MANAGER_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (modelId != null) putExtra(EXTRA_MODEL_ID, modelId)
            if (modality != null) putExtra(EXTRA_MODALITY, modality)
            if (callingAppName != null) putExtra(EXTRA_CALLING_APP_NAME, callingAppName)
            if (packagePayload != null) putExtra(EXTRA_PACKAGE_PAYLOAD, packagePayload)
        }

        fun openModelDownload(
            context: Context,
            modelId: String? = null,
            modality: String? = null,
            callingAppName: String? = null,
            packagePayload: String? = null,
        ): Boolean {
            val intent = buildDownloadIntent(modelId, modality, callingAppName, packagePayload)
            return try {
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun openManager(context: Context): Boolean {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(BINDX_MANAGER_PACKAGE)
            return if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true
            } else {
                false
            }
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
        const val TUNE_FOCUS_THINKING = "thinking"

        /** Opens BindX Model Manager on this model's details card. */
        const val EXTRA_OPEN_MODEL_ID = "org.bindx.manager.OPEN_MODEL_ID"
        /** Comma-separated SHA-256 digests of the local weight files. The manager matches these before the model id. */
        const val EXTRA_MODEL_SHA256 = "org.bindx.manager.MODEL_SHA256"
        /** JSON description of an installed file that may not be in the catalog: name, modality, tier, sizeBytes, format, contextWindow, modalitiesCsv. */
        const val EXTRA_MODEL_FILE = "org.bindx.manager.MODEL_FILE"
        const val MANAGER_ACTIVITY = "org.bindx.manager.ui.MainActivity"

        /**
         * Opens the BindX Hub on [modelId]'s tuning sheet, scrolled to and highlighting the [focus] control
         * (for example [TUNE_FOCUS_MAX_TOKENS]). Falls back to the install page when the Hub is missing.
         */
        fun openModelTuning(context: Context, modelId: String, focus: String? = null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(BINDX_RUNTIME_PACKAGE)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                launchIntent.putExtra(EXTRA_TUNE_MODEL_ID, modelId)
                if (focus != null) launchIntent.putExtra(EXTRA_TUNE_FOCUS, focus)
                context.startActivity(launchIntent)
            } else {
                openInstallPage(context)
            }
        }

        /**
         * Opens BindX Model Manager on the catalog card for [modelId].
         * [sha256s] are the local file digests. The manager prefers those over the id.
         * The display fields describe the installed file when it is not in the catalog.
         * Returns false when Model Manager is not installed.
         */
        fun openModelDetails(
            context: Context,
            modelId: String,
            sha256s: Collection<String> = emptyList(),
            displayName: String = "",
            modality: String = "",
            tier: String = "",
            sizeBytes: Long = 0L,
            format: String = "",
            contextWindow: Int = 0,
            modalitiesCsv: String = "",
            hfRepo: String = "",
            downloadUrl: String = "",
            fileName: String = "",
        ): Boolean {
            val digest = sha256s.map { it.trim() }.filter { it.isNotBlank() }.joinToString(",")
            val file = JSONObject()
            if (displayName.isNotBlank()) file.put("name", displayName)
            if (modality.isNotBlank()) file.put("modality", modality)
            if (tier.isNotBlank()) file.put("tier", tier)
            if (sizeBytes > 0L) file.put("sizeBytes", sizeBytes)
            if (format.isNotBlank()) file.put("format", format)
            if (contextWindow > 0) file.put("contextWindow", contextWindow)
            if (modalitiesCsv.isNotBlank()) file.put("modalitiesCsv", modalitiesCsv)
            if (hfRepo.isNotBlank()) file.put("hfRepo", hfRepo)
            if (downloadUrl.isNotBlank()) file.put("downloadUrl", downloadUrl)
            if (fileName.isNotBlank()) file.put("fileName", fileName)
            val intent = Intent().apply {
                component = ComponentName(BINDX_MANAGER_PACKAGE, MANAGER_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (modelId.isNotBlank()) putExtra(EXTRA_OPEN_MODEL_ID, modelId)
                if (digest.isNotBlank()) putExtra(EXTRA_MODEL_SHA256, digest)
                if (file.length() > 0) putExtra(EXTRA_MODEL_FILE, file.toString())
            }
            return try {
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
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
