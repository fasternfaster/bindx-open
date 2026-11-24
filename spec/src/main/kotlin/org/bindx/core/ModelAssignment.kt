package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** Match classification returned in [ModelAssigned.match] (AST-05.1). */
object ModelMatch {
    const val EXACT = "EXACT"
    const val FILTER = "FILTER"
    const val FALLBACK = "FALLBACK"

    val ALL = listOf(EXACT, FILTER, FALLBACK)
}

/**
 * Structured constraint descriptor for model selection (AST-05.1).
 *
 * [allowFallback] defaults to `true` so BindX returns the best available user-permitted model
 * and reports `ModelMatch.FALLBACK` transparently. Set `allowFallback = false` only when a
 * caller explicitly wants a refusal if no installed model meets the constraints.
 */
@Parcelize
data class ModelConstraint(
    val modality: String = Modality.TEXT_LLM,
    val family: String? = null,
    val minContext: Int = 0,
    val maxSizeBytes: Long = 0L,
    val minTier: String = ModelTier.NANO,
    val testedModelIds: List<String> = emptyList(),
    val allowFallback: Boolean = true,
) : Parcelable

/**
 * Structured assignment descriptor returned by `IBindXService.resolveModel` and
 * `IInferenceCallback.onModelAssigned` (AST-05.1).
 */
@Parcelize
data class ModelAssigned(
    val match: String,
    val modelId: String,
    val displayName: String,
    val family: String = "",
    val tier: String = ModelTier.NANO,
    val contextWindow: Int = 0,
) : Parcelable
