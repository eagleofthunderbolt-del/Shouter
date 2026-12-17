package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticEventRateLimiterTest {
    @Test fun firstEligibleEventIsAcceptedImmediately() {
        val limiter = DiagnosticEventRateLimiter(500)
        assertTrue(limiter.tryAcquire(10_000))
    }

    @Test fun eventsInsideMinimumIntervalAreThrottled() {
        val limiter = DiagnosticEventRateLimiter(500)
        assertTrue(limiter.tryAcquire(1_000))
        assertFalse(limiter.tryAcquire(1_499))
        assertTrue(limiter.tryAcquire(1_500))
    }

    @Test fun throttledEventsDoNotExtendTheInterval() {
        val limiter = DiagnosticEventRateLimiter(500)
        assertTrue(limiter.tryAcquire(2_000))
        assertFalse(limiter.tryAcquire(2_100))
        assertFalse(limiter.tryAcquire(2_400))
        assertTrue(limiter.tryAcquire(2_500))
    }

    @Test fun resetAllowsTheNextEventImmediately() {
        val limiter = DiagnosticEventRateLimiter(500)
        assertTrue(limiter.tryAcquire(3_000))
        limiter.reset()
        assertTrue(limiter.tryAcquire(3_001))
    }

    @Test fun clockRegressionFailsClosedOnceAndRestartsWindow() {
        val limiter = DiagnosticEventRateLimiter(500)
        assertTrue(limiter.tryAcquire(5_000))
        assertFalse(limiter.tryAcquire(4_000))
        assertFalse(limiter.tryAcquire(4_499))
        assertTrue(limiter.tryAcquire(4_500))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroInterval() {
        DiagnosticEventRateLimiter(0)
    }
}
