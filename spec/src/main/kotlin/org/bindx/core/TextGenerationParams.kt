package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Nested text-generation parameter bag on [InferenceRequest] (IMG-01.2.3).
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
    val applyChatTemplate: Boolean? = null,
    /** Max reasoning/thought tokens (ENG-01.3.6). 0 = off, -1 = unlimited, >0 = custom budget. Null = hub tier. */
    val maxThoughtTokens: Int? = null,
    /** Thinking effort tier ("off", "low", "med", "high", "custom"). Null = unset (Hub tier applies). */
    val thoughtTier: String? = null,
    /** Top-k. Null or <= 0 = unset (0 is not a valid app ask). */
    val topK: Int? = null,
    /** Top-p. Null = unset. 0 is a real ask, so it stays distinct from unset. */
    val topP: Float? = null,
    /** When true, stream coupled mixed audio simultaneously with text (LFM3 Omni / Audio). */
    val mixedAudio: Boolean? = null,
    /** Voice prompt/preset for mixed audio (e.g. "Male (US)", "Female (US)"). */
    val mixedVoice: String? = null,
    /** Optional per-request context length override (Benchmark tuning sweep). Null = Hub pref. */
    val contextLength: Int? = null,
    /** Optional per-request thread count override (Benchmark tuning sweep). Null = Hub pref. */
    val threadCount: Int? = null,
    /** Optional per-request MoE expert cache size in MiB (Benchmark tuning sweep). Null = Hub pref. */
    val moeCacheMib: Int? = null,
    /** Optional TensorFold Fast (4-bit dense, true) vs Exact (8-bit dense, false) override. */
    val tfFastMode: Boolean? = null,
    /** Optional TensorFold expert cache precision override (2, 3, or 4 bits). */
    val tfExpBits: Int? = null,
    /** Optional TensorFold MTP draft head override. */
    val tfMtpEnabled: Boolean? = null,
    /** Optional TensorFold prefill chunk size override (0 = off, or 2..512). */
    val tfPrefillChunk: Int? = null,
) : Parcelable {
    fun hasTemperature(): Boolean = temperature != null
    fun hasMaxTokens(): Boolean = maxTokens != null && maxTokens > 0
    fun hasApplyChatTemplate(): Boolean = applyChatTemplate != null
    fun hasMaxThoughtTokens(): Boolean = maxThoughtTokens != null
    fun hasThoughtTier(): Boolean = !thoughtTier.isNullOrBlank()
    fun hasTopK(): Boolean = topK != null && topK > 0
    fun hasTopP(): Boolean = topP != null
    fun hasMixedAudio(): Boolean = mixedAudio != null
    fun hasContextLength(): Boolean = contextLength != null && contextLength > 0
    fun hasThreadCount(): Boolean = threadCount != null && threadCount > 0
    fun hasMoeCacheMib(): Boolean = moeCacheMib != null && moeCacheMib > 0
}
