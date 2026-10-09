package org.bindx.core

/**
 * Lane 1 lifecycle codes for [IInferenceCallback.onStatusUpdate] (IPC-01.2).
 * Swap and unload are not separate codes. A cross-modality swap is code 1
 * with both swap fields set in [InferenceStatusDetail].
 */
object InferenceStatus {
    const val IDLE = 0
    const val LOADING_WEIGHTS = 1
    const val COMPILING_SHADERS = 2
    const val WARMING_UP = 3
    const val GENERATING = 4

    /** Repeatable liveness beat. Not a parking phase. */
    const val WORKER_ALIVE = 5

    fun isKnown(code: Int): Boolean = code in IDLE..WORKER_ALIVE
}
