package org.bindx.core

import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.SharedMemory
import kotlinx.parcelize.Parcelize

/**
 * Thin IPC request envelope across AIDL Binder (IMG-01.2.3).
 * Modality-specific knobs live in nested [textParams] / [imageParams] bags — not mega-optionals here.
 * For payloads >800KB, prompt is sent via promptPipe (ParcelFileDescriptor pipe)
 * instead of Binder parcel to avoid TransactionTooLargeException.
 * When promptPipe is non-null, prompt field is cleared and receiver must read from pipe.
 * Camera frames ride on [frameMemory] (`SharedMemory`, `PROT_READ`), not in the parcel bytes.
 * For image turns, [frameMemory] is the source image and [maskMemory] the inpaint mask
 * (white = repaint, black = keep), both on Lane 3 in the same frame format.
 *
 * [allowCloudFallback] remains a placeholder; selective remote escalation is future work.
 *
 * [parentSessionId] and [branchId] are appended after [maxThoughtTokens].
 * A trunk leaves both null. A branch sends the forked-from session id and a stable branch id.
 */
@Parcelize
data class InferenceRequest(
    val requestId: String,
    val prompt: String,
    val systemPrompt: String? = null,
    val modality: String = Modality.TEXT_LLM,
    val preferredModelId: String? = null,
    val minTier: String = ModelTier.NANO,
    val executionMode: String = ExecutionMode.INTERACTIVE,
    val allowCloudFallback: Boolean = false,
    val sessionId: String? = null,
    val promptPipe: ParcelFileDescriptor? = null,
    val frameMemory: SharedMemory? = null,
    val textParams: TextGenerationParams? = null,
    val imageParams: ImageGenerationParams? = null,
    val maskMemory: SharedMemory? = null,
    val maxThoughtTokens: Int? = null,
    val parentSessionId: String? = null,
    val branchId: String? = null,
) : Parcelable
