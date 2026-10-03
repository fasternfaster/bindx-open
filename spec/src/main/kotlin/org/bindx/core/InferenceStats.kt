package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Typed envelope metadata for turn completion (GAP-IPC-01, GAP-ENG-02, IPC-02.3, SPOKE-03.3).
 * Delivered out-of-band via [IInferenceCallback.onComplete] over Lane 1 AIDL.
 */
@Parcelize
data class InferenceStats(
    val finishReason: String = "STOP",
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val durationMs: Long = 0L,
    val loadMs: Long = 0L,
    val ttftMs: Long = 0L,
    val isColdLoad: Boolean = false,
) : Parcelable
