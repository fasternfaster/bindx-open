package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Typed denoising progress for one TEXT_TO_IMAGE step (IMG-01.2.1).
 * Delivered out-of-band via [IInferenceCallback.onDiffusionProgress] over Lane 1 AIDL.
 * Lane 2 carries no progress text or wire tags for image turns.
 */
@Parcelize
data class DiffusionProgress(
    /** 1-based count of completed denoising steps. */
    val step: Int,
    /** Total denoising steps the engine is running (after Hub resolution). */
    val totalSteps: Int,
    /** Completed fraction 0..100. */
    val percent: Int,
    /** Milliseconds since the daemon started this request. */
    val elapsedMillis: Long = 0L,
) : Parcelable
