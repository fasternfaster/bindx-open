package org.bindx.client

import android.content.Intent
import org.bindx.core.DiffusionPreview
import org.bindx.core.DiffusionProgress
import org.bindx.core.GeneratedImage
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceStats

enum class ClientOptimizationTier {
    FULLY_ACCELERATED,    // Tier 1: Hexagon HTP NPU
    SUB_OPTIMAL_FALLBACK, // Tier 2: GGUF on NPU-capable device
    PLATFORM_NATIVE,      // Tier 3: Universal CPU (KleidiAI / NEON)
    UNKNOWN
}

data class RouteEvaluation(
    val rawRoute: String,
    val tier: ClientOptimizationTier,
    val badge: String,
    val userMessage: String,
    val hasSidecarMetadata: Boolean
)

/**
 * Structured events emitted during the lifecycle of an inference request.
 */
sealed class InferenceEvent {
    /** Token delta received from the inference engine. */
    data class Token(val text: String) : InferenceEvent()

    /** Route selected by BindX with hardware optimization details. */
    data class Routing(val route: String) : InferenceEvent() {
        fun evaluate(): RouteEvaluation {
            return when {
                route.contains("NPU", ignoreCase = true) -> RouteEvaluation(
                    rawRoute = route,
                    tier = ClientOptimizationTier.FULLY_ACCELERATED,
                    badge = "🟢 NPU (HTP)",
                    userMessage = "Hardware Accelerated: Executing full graph on Qualcomm Hexagon NPU.",
                    hasSidecarMetadata = !route.contains("Inferred", ignoreCase = true)
                )
                route.contains("Fallback", ignoreCase = true) -> RouteEvaluation(
                    rawRoute = route,
                    tier = ClientOptimizationTier.SUB_OPTIMAL_FALLBACK,
                    badge = "🟡 CPU Fallback",
                    userMessage = "Compatibility Mode: Your device supports NPU acceleration, but this model is GGUF format. Running on CPU cores.",
                    hasSidecarMetadata = !route.contains("Inferred", ignoreCase = true)
                )
                else -> RouteEvaluation(
                    rawRoute = route,
                    tier = ClientOptimizationTier.PLATFORM_NATIVE,
                    badge = "🟢 CPU (KleidiAI)",
                    userMessage = "Platform Optimized: Running on CPU with Arm KleidiAI / NEON vectorization.",
                    hasSidecarMetadata = !route.contains("Inferred", ignoreCase = true)
                )
            }
        }
    }

    /** User consent required; provides the intent to display the ConsentActivity modal. */
    data class ConsentRequired(val consentIntent: Intent) : InferenceEvent()

    /** Inference completed successfully.
     *  [durationMs] is Hub generation-only time (excludes model load). tok/s uses this.
     */
    data class Complete(
        val finishReason: String,
        val promptTokens: Int,
        val completionTokens: Int,
        val durationMs: Long = 0L,
        val stats: InferenceStats? = null
    ) : InferenceEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Complete) return false
            if (finishReason != other.finishReason) return false
            if (promptTokens != other.promptTokens) return false
            if (completionTokens != other.completionTokens) return false
            if (durationMs != other.durationMs) return false
            if (stats != null && other.stats != null && stats != other.stats) return false
            return true
        }

        override fun hashCode(): Int {
            var result = finishReason.hashCode()
            result = 31 * result + promptTokens
            result = 31 * result + completionTokens
            result = 31 * result + durationMs.hashCode()
            return result
        }
    }

    /** Inference failed with an error code and message. */
    data class Error(val code: Int, val message: String) : InferenceEvent()

    /**
     * Hub acknowledged that asked params/model differ from what will actually be used
     * (clamp, Important! Hub lock, or model/tier substitution). IMG-01.2.3.
     */
    data class ParamsAcknowledged(val ack: InferenceAck) : InferenceEvent()

    /**
     * IPC-01.2 phase for this request. [detailMessage] is the `v=1` detail string.
     * [elapsedMillis] is milliseconds since the request started on the daemon.
     */
    data class StatusUpdate(
        val statusCode: Int,
        val detailMessage: String,
        val elapsedMillis: Long,
    ) : InferenceEvent()

    /**
     * Vocabulary tokens occupying the session (ENG-01.4).
     * Arrives on Lane 1 while the count is changing. The final count is also on [Complete.stats].
     */
    data class ContextTokens(val contextTokens: Int) : InferenceEvent()

    /**
     * Vocabulary tokens prefilled this turn and the time spent evaluating them (ENG-01.4).
     * Arrives once when prompt eval finishes. The same numbers are on [Complete.stats].
     */
    data class Prefill(val promptTokens: Int, val prefillMs: Long) : InferenceEvent()

    /**
     * TEXT_TO_IMAGE denoising step completed (IMG-01.2.1).
     * Out-of-band on Lane 1; image turns put no progress text on Lane 2.
     */
    data class DiffusionStep(val progress: DiffusionProgress) : InferenceEvent()

    /**
     * Intermediate preview frame as raw compressed bytes (IMG-01.2.1).
     * Decode [DiffusionPreview.bytes] directly (e.g. `BitmapFactory.decodeByteArray`); no Base64.
     */
    data class PreviewFrame(val preview: DiffusionPreview) : InferenceEvent()

    /**
     * Final generated image (IMG-01.2). Arrives before [Complete].
     * The collector owns [GeneratedImage.imageFd]: copy the bytes it needs, then close it.
     */
    data class ImageReady(val image: GeneratedImage) : InferenceEvent()

    /**
     * Mixed-modality speech audio chunk (TTS-01.3).
     * Raw 16-bit mono PCM bytes and sample rate (e.g. 24000 Hz).
     */
    data class AudioChunk(val pcm: ByteArray, val sampleRate: Int) : InferenceEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioChunk) return false
            return sampleRate == other.sampleRate && pcm.contentEquals(other.pcm)
        }

        override fun hashCode(): Int = 31 * pcm.contentHashCode() + sampleRate
    }

    /**
     * Structured assignment descriptor for the model selected for this turn (AST-05.1).
     */
    data class ModelAssigned(val assigned: org.bindx.core.ModelAssigned) : InferenceEvent()
}
