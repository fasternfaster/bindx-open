package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Nested image-generation / diffusion parameter bag on [InferenceRequest] (IMG-01.2.3).
 * Blank / 0 = unset (Hub prefs / defaults apply). QNN/binary path only for CFG.
 *
 * **Shipped fields:** [steps], [cfgScale], [seed], [negativePrompt], [inspectAllSteps], [strength].
 * The source image and inpaint mask ride on Lane 3: [InferenceRequest.frameMemories] (exactly one image) and
 * [InferenceRequest.maskMemory] (see [FrameMemoryHelper.attachMask], [FrameMemoryHelper.borderMask]).
 *
 * **Future fields (SPEC_ENG IMG-01.2.3 — request flags before Model Tuning UI):**
 * - `numOutputs` / `numSamples` — batch count (default 1; Hub may clamp)
 * - `initImage` — content URI and/or bytes/Lane-3 pipe for img2img base
 * - `strength` — img2img denoise in (0,1]; ignored without init image
 * - `width` / `height` — requested resolution; AI Hub SD1.5 QNN is fixed 512×512 today (clamp+ack)
 *
 * Hub coerce for steps is 1–100 (`DIFFUSION_STEPS_MAX`); see SPEC_ENG steps-max decision.
 */
@Parcelize
data class ImageGenerationParams(
    /** Denoising steps. 0 = unset. Hub coerces to 1–100 when set. */
    val steps: Int = 0,
    /** Classifier-free guidance scale. 0 = unset. (QNN path; ignore StableDiffusion native CFG.) */
    val cfgScale: Float = 0f,
    /** RNG seed. 0 = unset. */
    val seed: Long = 0L,
    /** Negative prompt. Null or blank = unset. */
    val negativePrompt: String? = null,
    /**
     * IMG-01.2.1: when true, emit a VAE-decoded preview (or latent dump metadata) for **every**
     * denoising step for Inspector/debug. Default false for performance. OR'd with Hub
     * Model Tuning "Inspect all steps" toggle when resolving.
     */
    val inspectAllSteps: Boolean = false,
    /** Whether the seed was generated randomly because the request or Hub had random selected. */
    val seedRandom: Boolean = false,
    /**
     * Denoise strength in (0,1] for image-to-image and inpaint with a source image. 0 = unset
     * (1 = full repaint of the masked region). Ignored without a source image.
     */
    val strength: Float = 0f,
) : Parcelable {
    fun hasSteps(): Boolean = steps > 0
    fun hasCfgScale(): Boolean = cfgScale > 0f
    fun hasSeed(): Boolean = seed > 0L
    fun hasNegativePrompt(): Boolean = !negativePrompt.isNullOrBlank()
    fun hasInspectAllSteps(): Boolean = inspectAllSteps
    fun hasSeedRandom(): Boolean = seedRandom
    fun hasStrength(): Boolean = strength > 0f
}
