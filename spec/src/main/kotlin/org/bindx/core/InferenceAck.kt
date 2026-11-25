package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith

/**
 * Two-way asked!=provided acknowledgement (IMG-01.2.3).
 * Emitted on [IInferenceCallback.onParamsAcknowledged] when Hub clamps, Important!-overrides,
 * or substitutes the model/tier relative to what the app asked for.
 */
object InferenceAckReason {
    /** Value was accepted but forced into an allowed range (e.g. steps 99 -> 50). */
    const val CLAMPED = "CLAMPED"
    /** Hub Model Tuning Important! lock replaced the app-requested dial. */
    const val IMPORTANT_OVERRIDE = "IMPORTANT_OVERRIDE"
    /** A different model or tier ran than the app asked for. */
    const val MODEL_SUBSTITUTION = "MODEL_SUBSTITUTION"
    /** Hub policy rewrote params without a more specific reason code. */
    const val HUB_FINAL_SAY = "HUB_FINAL_SAY"
    /**
     * Hub shrank a valid resource param (context window) to fit device memory or an engine limit
     * (ENG-07.5.1). [InferenceAck.askedContextTokens] / [InferenceAck.providedContextTokens] carry
     * the sizes so the client can compact its conversation (in chunks when the cut is large).
     */
    const val RESOURCE_CONSTRAINT = "RESOURCE_CONSTRAINT"
}

@Parcelize
data class InferenceAck(
    val requestId: String,
    /** Comma-separated [InferenceAckReason] codes (one or more). */
    val reasons: String,
    /** Human-readable summary for client UX. */
    val message: String,
    val askedModelId: String? = null,
    val providedModelId: String? = null,
    val askedMinTier: String? = null,
    val providedModelTier: String? = null,
    val askedTextParams: @WriteWith<NullableTextGenerationParamsParceler> TextGenerationParams? = null,
    val providedTextParams: @WriteWith<NullableTextGenerationParamsParceler> TextGenerationParams? = null,
    val askedImageParams: @WriteWith<NullableImageGenerationParamsParceler> ImageGenerationParams? = null,
    val providedImageParams: @WriteWith<NullableImageGenerationParamsParceler> ImageGenerationParams? = null,
    /** Context window the turn would have used (Hub tuning or model default); set with [InferenceAckReason.RESOURCE_CONSTRAINT]. */
    val askedContextTokens: Int? = null,
    /** Context window the engine actually allocates for this turn. */
    val providedContextTokens: Int? = null,
    /**
     * Mode applied when Hub modified or injected the system prompt (`"PREPEND"` or `"REPLACE"`; AST-06.1).
     * Null when the system prompt was unchanged.
     */
    val systemPromptOverrideMode: String? = null,
) : Parcelable {
    fun reasonList(): List<String> =
        reasons.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
