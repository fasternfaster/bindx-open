package org.bindx.client

import org.bindx.core.BindXRetry

/**
 * Counts reconnect attempts after a lost or failed binding. A successful connect resets it.
 * When it is spent, the client stops reconnecting and reports [BindXReconnectExhaustedException].
 */
class ReconnectBudget(val maxRetries: Int = BindXRetry.MAX_RETRIES) {
    /** Attempts taken since the last successful connect. */
    var used: Int = 0
        private set

    /** Takes one attempt; false when [maxRetries] are already used. */
    fun tryTake(): Boolean {
        if (used >= maxRetries) return false
        used++
        return true
    }

    fun reset() {
        used = 0
    }
}

/** The client tried to reconnect to BindX [attempts] times and gave up. */
class BindXReconnectExhaustedException(val attempts: Int) :
    IllegalStateException("BindX is not reachable after $attempts reconnect attempts.")
