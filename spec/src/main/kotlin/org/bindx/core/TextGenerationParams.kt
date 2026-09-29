package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Nested text-generation parameter bag on [InferenceRequest] (ENG-05.2.3).
 * Null / unset fields mean "not provided by the app" so Hub resolvers may fill from prefs.
 * Greenfield: not flattened as mega-optionals on the envelope.
 */
@Parcelize
data class TextGenerationParams(
    /** Sampling temperature. Null = unset (Hub / defaults apply). */
    val temperature: Float? = null,
    /** Max completion tokens. Null or <= 0 = unset. */
    val maxTokens: Int? = null,
    /** When true, apply chat template; null = unset (defaults to true at resolve). */
    val applyChatTemplate: Boolean? = null
) : Parcelable {
    fun hasTemperature(): Boolean = temperature != null
    fun hasMaxTokens(): Boolean = maxTokens != null && maxTokens > 0
    fun hasApplyChatTemplate(): Boolean = applyChatTemplate != null
}
