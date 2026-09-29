package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Nested image-generation / diffusion parameter bag on [InferenceRequest] (ENG-05.2.3).
 * Blank / 0 = unset (Hub prefs / defaults apply). QNN/binary path only for CFG.
 */
@Parcelize
data class ImageGenerationParams(
    /** Denoising steps. 0 = unset. */
    val steps: Int = 0,
    /** Classifier-free guidance scale. 0 = unset. (QNN path; ignore StableDiffusion native CFG.) */
    val cfgScale: Float = 0f,
    /** RNG seed. 0 = unset. */
    val seed: Long = 0L,
    /** Negative prompt. Null or blank = unset. */
    val negativePrompt: String? = null
) : Parcelable {
    fun hasSteps(): Boolean = steps > 0
    fun hasCfgScale(): Boolean = cfgScale > 0f
    fun hasSeed(): Boolean = seed > 0L
    fun hasNegativePrompt(): Boolean = !negativePrompt.isNullOrBlank()
}
