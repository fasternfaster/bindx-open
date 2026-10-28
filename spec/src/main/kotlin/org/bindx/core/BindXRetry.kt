package org.bindx.core

/**
 * The one limit for automatic recovery on the client side.
 *
 * It caps both the retries of a request whose stream was cut (`ERROR_PIPE_TRUNCATED`, 508) and the reconnect
 * attempts after the BindX daemon was killed or the binding died. After the first try, at most [MAX_RETRIES]
 * more; then the failure is reported, never hidden.
 */
object BindXRetry {
    const val MAX_RETRIES: Int = 3
}
