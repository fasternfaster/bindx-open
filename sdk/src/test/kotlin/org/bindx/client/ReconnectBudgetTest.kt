package org.bindx.client

import org.bindx.core.BindXRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectBudgetTest {
    @Test
    fun `reconnect uses the shared limit of three`() {
        assertEquals(3, BindXRetry.MAX_RETRIES)
        assertEquals(BindXRetry.MAX_RETRIES, ReconnectBudget().maxRetries)
    }

    @Test
    fun `three attempts then it gives up`() {
        val budget = ReconnectBudget()
        repeat(3) { assertTrue(budget.tryTake()) }
        assertFalse(budget.tryTake())
        assertEquals(3, budget.used)
    }

    @Test
    fun `a successful connect starts a fresh budget`() {
        val budget = ReconnectBudget()
        repeat(3) { budget.tryTake() }
        budget.reset()
        assertTrue(budget.tryTake())
        assertEquals(1, budget.used)
    }

    @Test
    fun `the exhausted error names the attempts`() {
        val e = BindXReconnectExhaustedException(3)
        assertTrue(e.message!!.contains("3 reconnect attempts"))
    }
}
