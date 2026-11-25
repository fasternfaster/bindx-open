package org.bindx.core

import android.os.ParcelFileDescriptor
import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith

/**
 * Final TEXT_TO_IMAGE result (IMG-01.2).
 * Delivered out-of-band via [IInferenceCallback.onImageGenerated] over Lane 1 AIDL, before
 * [IInferenceCallback.onComplete]. The image is a file on the Hub, never Base64 on Lane 2.
 *
 * [filePath] is the Hub-side absolute path (audit / Inspector / same-UID readers). Another app
 * usually cannot open that path under scoped storage, so the Hub also attaches [imageFd], a
 * read-only descriptor of the same file. The receiver owns [imageFd]: copy what it needs, then
 * close it. [imageFd] is null on the internal worker hop and when the Hub could not open the file.
 */
@Parcelize
data class GeneratedImage(
    /** Absolute path of the image file inside the Hub's storage. */
    val filePath: String,
    /** MIME type of the file; `image/png` today. */
    val mimeType: String = MIME_PNG,
    val width: Int,
    val height: Int,
    /** File size in bytes. */
    val byteSize: Long,
    /** Diffusion params the engine actually ran with (after Hub resolution / clamp). */
    val appliedParams: @WriteWith<NullableImageGenerationParamsParceler> ImageGenerationParams? = null,
    /** Read-only descriptor of [filePath]; receiver closes it. */
    val imageFd: ParcelFileDescriptor? = null,
) : Parcelable {
    companion object {
        const val MIME_PNG = "image/png"
    }
}
