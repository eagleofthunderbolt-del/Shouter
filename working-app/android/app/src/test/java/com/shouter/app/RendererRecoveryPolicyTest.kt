package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererRecoveryPolicyTest {
    @Test
    fun allowsAutomaticAttemptsUntilBudgetIsExhausted() {
        assertFalse(RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(0))
        assertFalse(RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(7))
        assertTrue(RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(8))
        assertTrue(RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(20))
    }

    @Test
    fun clampsPersistedRecoveryBudgetToSupportedRange() {
        assertEquals(0, RendererRecoveryPolicy.boundedAttempts(-4))
        assertEquals(3, RendererRecoveryPolicy.boundedAttempts(3))
        assertEquals(8, RendererRecoveryPolicy.boundedAttempts(8))
        assertEquals(8, RendererRecoveryPolicy.boundedAttempts(99))
        assertTrue(RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(99))
    }

    @Test
    fun appliesExponentialBackoffForEarlyAttempts() {
        assertEquals(1_500L, RendererRecoveryPolicy.delayMillis(1))
        assertEquals(3_000L, RendererRecoveryPolicy.delayMillis(2))
        assertEquals(6_000L, RendererRecoveryPolicy.delayMillis(3))
        assertEquals(12_000L, RendererRecoveryPolicy.delayMillis(4))
    }

    @Test
    fun capsBackoffAtOneMinute() {
        assertEquals(48_000L, RendererRecoveryPolicy.delayMillis(6))
        assertEquals(60_000L, RendererRecoveryPolicy.delayMillis(7))
        assertEquals(60_000L, RendererRecoveryPolicy.delayMillis(8))
        assertEquals(60_000L, RendererRecoveryPolicy.delayMillis(100))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveAttemptNumbers() {
        RendererRecoveryPolicy.delayMillis(0)
    }
}
