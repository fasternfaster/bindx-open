package org.bindx.client

import android.content.Intent
import org.bindx.core.InferenceAck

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
        val durationMs: Long = 0L
    ) : InferenceEvent()

    /** Inference failed with an error code and message. */
    data class Error(val code: Int, val message: String) : InferenceEvent()

    /**
     * Hub acknowledged that asked params/model differ from what will actually be used
     * (clamp, Important! Hub lock, or model/tier substitution). ENG-05.2.3.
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
}
