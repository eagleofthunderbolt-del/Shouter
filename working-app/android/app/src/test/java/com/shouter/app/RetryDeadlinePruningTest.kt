package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryDeadlinePruningTest {
    @Test fun removesExpiredAndExactlyDueDeadlinesOnly() {
        val deadlines = mutableMapOf("expired" to 99L, "due" to 100L, "future" to 101L)
        pruneExpiredRetryDeadlines(deadlines, 100L)
        assertFalse(deadlines.containsKey("expired"))
        assertFalse(deadlines.containsKey("due"))
        assertEquals(101L, deadlines["future"])
        assertEquals(1, deadlines.size)
    }

    @Test fun retainsEveryFutureDeadline() {
        val deadlines = mutableMapOf("a" to 1_001L, "b" to 5_000L)
        pruneExpiredRetryDeadlines(deadlines, 1_000L)
        assertEquals(mapOf("a" to 1_001L, "b" to 5_000L), deadlines)
    }

    @Test fun expiredUuidCanReceiveANewFutureDeadline() {
        val deadlines = mutableMapOf("uuid" to 500L)
        pruneExpiredRetryDeadlines(deadlines, 500L)
        deadlines["uuid"] = 2_000L
        pruneExpiredRetryDeadlines(deadlines, 1_000L)
        assertTrue(deadlines.containsKey("uuid"))
        assertEquals(2_000L, deadlines["uuid"])
    }

    @Test fun emptyMapRemainsEmpty() {
        val deadlines = mutableMapOf<String, Long>()
        pruneExpiredRetryDeadlines(deadlines, 1_000L)
        assertTrue(deadlines.isEmpty())
    }

    @Test fun persistedPruningSelectsOnlyExpiredDeadlinesForTargetProfile() {
        val preferences = mapOf(
            "retry_after_profile-a_expired" to 99L,
            "retry_after_profile-a_due" to 100L,
            "retry_after_profile-a_future" to 101L,
            "retry_after_profile-b_expired" to 50L,
            "handled_at_profile-a_old" to 1L,
            "retry_after_profile-a_malformed" to "not-a-deadline"
        )
        assertEquals(
            listOf("retry_after_profile-a_expired", "retry_after_profile-a_due"),
            expiredRetryDeadlinePreferenceKeys(preferences, "retry_after_profile-a_", 100L)
        )
    }

    @Test fun persistedPruningLeavesFutureAndUnrelatedPreferencesAlone() {
        val preferences = mapOf(
            "retry_after_profile-a_future" to 101L,
            "retry_after_profile-b_due" to 100L,
            "handled_at_profile-a_old" to 1L
        )
        assertTrue(expiredRetryDeadlinePreferenceKeys(preferences, "retry_after_profile-a_", 100L).isEmpty())
    }

    @Test fun persistedPruningRunsOnFirstUseAndThenAtSixHourIntervals() {
        val interval = PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS
        assertTrue(shouldPrunePersistedRetryDeadlines(0L, 1_000L))
        assertFalse(shouldPrunePersistedRetryDeadlines(1_000L, 1_000L + interval - 1L))
        assertTrue(shouldPrunePersistedRetryDeadlines(1_000L, 1_000L + interval))
    }

    @Test fun persistedPruningDoesNotRescanOnEveryRetryAfterBackwardsClockAdjustment() {
        val lastPrunedAt = 2_000L
        val interval = PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS
        assertFalse(shouldPrunePersistedRetryDeadlines(lastPrunedAt, 1_000L))
        assertFalse(shouldPrunePersistedRetryDeadlines(lastPrunedAt, 1_001L))
        assertFalse(shouldPrunePersistedRetryDeadlines(lastPrunedAt, lastPrunedAt + interval - 1L))
        assertTrue(shouldPrunePersistedRetryDeadlines(lastPrunedAt, lastPrunedAt + interval))
    }
}
