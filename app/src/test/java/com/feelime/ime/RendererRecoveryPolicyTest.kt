package com.feelime.ime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererRecoveryPolicyTest {
    @Test
    fun `recoveries inside the window are capped`() {
        val policy = RendererRecoveryPolicy(maxRecoveries = 2, windowMs = 1_000L)
        assertTrue(policy.tryAcquire(0L))
        assertTrue(policy.tryAcquire(500L))
        assertFalse(policy.tryAcquire(999L))
    }

    @Test
    fun `budget returns as old recoveries leave the window`() {
        val policy = RendererRecoveryPolicy(maxRecoveries = 2, windowMs = 1_000L)
        assertTrue(policy.tryAcquire(0L))
        assertTrue(policy.tryAcquire(500L))
        assertTrue(policy.tryAcquire(1_000L))
        assertFalse(policy.tryAcquire(1_001L))
    }

    @Test
    fun `a refused attempt does not consume budget`() {
        val policy = RendererRecoveryPolicy(maxRecoveries = 1, windowMs = 1_000L)
        assertTrue(policy.tryAcquire(0L))
        assertFalse(policy.tryAcquire(900L))
        assertTrue(policy.tryAcquire(1_000L))
    }
}
