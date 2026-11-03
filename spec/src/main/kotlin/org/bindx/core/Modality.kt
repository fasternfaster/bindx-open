package org.bindx.core

object Modality {
    const val TEXT_LLM = "TEXT_LLM"
    const val STT = "STT"
    const val TTS = "TTS"
    const val VISION = "VISION"
    const val TEXT_TO_IMAGE = "TEXT_TO_IMAGE"
    /** Source-image edit (inpaint). Not a text-to-image model. */
    const val IMAGE_EDIT = "IMAGE_EDIT"
    const val IMAGE_DIFFUSION = TEXT_TO_IMAGE
    const val UNCLASSIFIED = "UNCLASSIFIED"

    val ALL = listOf(TEXT_LLM, STT, TTS, VISION, TEXT_TO_IMAGE, IMAGE_EDIT)

    fun isUsable(modality: String): Boolean = ALL.any { it.equals(modality, ignoreCase = true) }

    /** Text-to-image and image-edit turns both run on the image worker. */
    fun isImageRequest(modality: String?): Boolean {
        val key = modality?.trim()?.uppercase() ?: return false
        return key == TEXT_TO_IMAGE || key == IMAGE_EDIT
    }
}
