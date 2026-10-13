package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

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
    val askedTextParams: TextGenerationParams? = null,
    val providedTextParams: TextGenerationParams? = null,
    val askedImageParams: ImageGenerationParams? = null,
    val providedImageParams: ImageGenerationParams? = null
) : Parcelable {
    fun reasonList(): List<String> =
        reasons.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
