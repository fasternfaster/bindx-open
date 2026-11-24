package org.bindx.core

object BindXError {
    /** The request itself is invalid: too many images, frames over the byte budget, or a bad frame header. */
    const val ERROR_BAD_REQUEST = 400
    const val ERROR_UNAUTHORIZED = 401
    const val ERROR_FORBIDDEN = 403
    const val ERROR_NOT_FOUND = 404
    const val ERROR_MODALITY_DISABLED = 405
    const val ERROR_QUOTA_EXCEEDED = 429
    const val ERROR_OOM = 507
    const val ERROR_INTERNAL = 500
    const val ERROR_CANCELLED = 499
    const val ERROR_PIPE_TRUNCATED = 508
    const val ERROR_SERVICE_TERMINATED = 509
    const val ERROR_WORKER_CRASHED = 510
    /** Lane 2 reader kept the pipe open but did not drain it within 5 seconds. */
    const val ERROR_TIMEOUT = 408
    /** Session media KV cache is not resident; caller should resend attached images. */
    const val ERROR_MEDIA_CACHE_MISS = 412
    
    fun getMessage(code: Int): String = when (code) {
        ERROR_BAD_REQUEST -> "The request is invalid (image count, size, or format)."
        ERROR_UNAUTHORIZED -> "Caller authentication failed or permission revoked."
        ERROR_FORBIDDEN -> "Access to the requested modality is disabled by user policy."
        ERROR_NOT_FOUND -> "No local model found matching requested modality/tier, and cloud fallback disabled."
        ERROR_MODALITY_DISABLED -> "Modality kill-switch is engaged by the user."
        ERROR_QUOTA_EXCEEDED -> "Daily quota or rate limit exceeded for this application."
        ERROR_OOM -> "Device RAM pressure prevented model from being loaded."
        ERROR_CANCELLED -> "Inference was cancelled by caller or user action."
        ERROR_PIPE_TRUNCATED -> "Inference pipe was truncated or token count mismatched."
        ERROR_SERVICE_TERMINATED -> "Inference daemon terminated or disconnected."
        ERROR_WORKER_CRASHED -> "Inference worker process died. The daemon connection is still up."
        ERROR_TIMEOUT -> "Lane 2 client did not read within the write timeout."
        ERROR_MEDIA_CACHE_MISS -> "Session media KV cache is not resident; resend attached images."
        else -> "An unexpected BindX error occurred (code: $code)."
    }
}
