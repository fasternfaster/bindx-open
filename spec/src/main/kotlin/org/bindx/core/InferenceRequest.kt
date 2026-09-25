package org.bindx.core

import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.SharedMemory
import kotlinx.parcelize.Parcelize

/**
 * IPC request parcel across AIDL Binder.
 * For payloads >800KB, prompt is sent via promptPipe (ParcelFileDescriptor pipe)
 * instead of Binder parcel to avoid TransactionTooLargeException.
 * When promptPipe is non-null, prompt field is cleared and receiver must read from pipe.
 * Read fd is dup'd by Binder; writer closes write end after write, reader closes read end after read.
 * Camera frames ride on [frameMemory] (`SharedMemory`, `PROT_READ`), not in the parcel bytes.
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
    val temperature: Float = 0.7f,
    val maxTokens: Int = 1024,
    val allowCloudFallback: Boolean = false,
    val sessionId: String? = null,
    val promptPipe: ParcelFileDescriptor? = null,
    val frameMemory: SharedMemory? = null,
    val applyChatTemplate: Boolean = true
) : Parcelable
