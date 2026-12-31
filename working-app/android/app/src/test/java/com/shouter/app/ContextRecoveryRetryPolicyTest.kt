package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ContextRecoveryRetryPolicyTest {
    @Test fun continuationBannerBackoffGrowsAndCapsAtThreeSeconds() {
        assertEquals(250L, ContextRecoveryRetryPolicy.delayMillis(0, 250L))
        assertEquals(500L, ContextRecoveryRetryPolicy.delayMillis(1, 250L))
        assertEquals(1_000L, ContextRecoveryRetryPolicy.delayMillis(2, 250L))
        assertEquals(2_000L, ContextRecoveryRetryPolicy.delayMillis(3, 250L))
        assertEquals(3_000L, ContextRecoveryRetryPolicy.delayMillis(4, 250L))
        assertEquals(3_000L, ContextRecoveryRetryPolicy.delayMillis(5, 250L))
    }

    @Test fun composerBackoffGrowsAndCapsAtThreeSeconds() {
        assertEquals(300L, ContextRecoveryRetryPolicy.delayMillis(0, 300L))
        assertEquals(600L, ContextRecoveryRetryPolicy.delayMillis(1, 300L))
        assertEquals(1_200L, ContextRecoveryRetryPolicy.delayMillis(2, 300L))
        assertEquals(2_400L, ContextRecoveryRetryPolicy.delayMillis(3, 300L))
        assertEquals(3_000L, ContextRecoveryRetryPolicy.delayMillis(4, 300L))
        assertEquals(3_000L, ContextRecoveryRetryPolicy.delayMillis(5, 300L))
    }

    @Test fun retryStateSaturatesWithoutStoppingRetriesOrOverflowing() {
        assertEquals(1, ContextRecoveryRetryPolicy.nextAttempt(0))
        assertEquals(5, ContextRecoveryRetryPolicy.nextAttempt(4))
        assertEquals(5, ContextRecoveryRetryPolicy.nextAttempt(5))
        assertEquals(5, ContextRecoveryRetryPolicy.nextAttempt(Int.MAX_VALUE))
    }
}
