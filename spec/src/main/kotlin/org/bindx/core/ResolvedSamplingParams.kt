package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Resolved sampling parameters for text generation (ENG-01.3.6, IPC-01.1.1).
 * Bounded and merged across Engine Default, Model Default, App Request, and Hub Overrides.
 */
@Parcelize
data class ResolvedSamplingParams(
    val maxTokens: Int = 2048,
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    val maxThoughtTokens: Int = -1,
    val applyChatTemplate: Boolean = true,
) : Parcelable
