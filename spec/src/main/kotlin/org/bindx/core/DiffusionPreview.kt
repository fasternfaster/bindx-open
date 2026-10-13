package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Intermediate VAE-decoded preview frame for one denoising step (IMG-01.2.1).
 * Delivered out-of-band via [IInferenceCallback.onDiffusionPreview] over Lane 1 AIDL as raw
 * compressed bytes (no Base64). Sparse by default (~steps/5); every step when
 * [ImageGenerationParams.inspectAllSteps] is set.
 *
 * Producers must keep [bytes] at or below [MAX_BYTES] so a oneway transaction never risks the
 * Binder async buffer; oversized frames are dropped, not split.
 */
@Parcelize
data class DiffusionPreview(
    /** 1-based denoising step this frame was decoded after. */
    val step: Int,
    val totalSteps: Int,
    val width: Int,
    val height: Int,
    /** MIME type of [bytes]; `image/jpeg` today. */
    val mimeType: String = MIME_JPEG,
    /** Compressed image bytes ([mimeType]). */
    val bytes: ByteArray,
) : Parcelable {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DiffusionPreview) return false
        return step == other.step &&
            totalSteps == other.totalSteps &&
            width == other.width &&
            height == other.height &&
            mimeType == other.mimeType &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = step
        result = 31 * result + totalSteps
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }

    override fun toString(): String =
        "DiffusionPreview(step=$step, totalSteps=$totalSteps, ${width}x$height, $mimeType, ${bytes.size} bytes)"

    companion object {
        const val MIME_JPEG = "image/jpeg"

        /** Upper bound for one preview payload (256 KB; a 512x512 q55 JPEG is ~20-60 KB). */
        const val MAX_BYTES = 256 * 1024
    }
}
