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

    @Test fun persistedPruningSelectsExpiredDeadlinesAcrossAllProfiles() {
        val preferences = mapOf(
            "internal_browser_retry_after_profile-a_expired" to 99L,
            "internal_browser_retry_after_profile-a_due" to 100L,
            "internal_browser_retry_after_profile-a_future" to 101L,
            "internal_browser_retry_after_profile-b_expired" to 50L,
            "internal_browser_handled_at_profile-a_old" to 1L,
            "internal_browser_retry_after_profile-a_malformed" to "not-a-deadline"
        )
        assertEquals(
            listOf(
                "internal_browser_retry_after_profile-a_expired",
                "internal_browser_retry_after_profile-a_due",
                "internal_browser_retry_after_profile-b_expired"
            ),
            expiredRetryDeadlinePreferenceKeys(preferences, "internal_browser_retry_after_", 100L)
        )
    }

    @Test fun persistedPruningLeavesFutureAndUnrelatedPreferencesAlone() {
        val preferences = mapOf(
            "internal_browser_retry_after_profile-a_future" to 101L,
            "internal_browser_retry_after_profile-b_due" to 100L,
            "internal_browser_handled_at_profile-a_old" to 1L
        )
        assertEquals(
            listOf("internal_browser_retry_after_profile-b_due"),
            expiredRetryDeadlinePreferenceKeys(preferences, "internal_browser_retry_after_", 100L)
        )
    }


    @Test fun handledAtPruningSelectsOnlyTimestampsOutsideRetainedHandledIds() {
        val preferences = mapOf(
            "internal_browser_handled_at_profile-a_old" to 10L,
            "internal_browser_handled_at_profile-a_recent" to 20L,
            "internal_browser_handled_at_profile-b_old" to 30L,
            "internal_browser_retry_after_profile-a_command" to 40L,
            "unrelated" to "value"
        )
        assertEquals(
            listOf("internal_browser_handled_at_profile-a_old"),
            staleHandledAtPreferenceKeys(
                preferences,
                "internal_browser_handled_at_profile-a_",
                setOf("recent")
            )
        )
    }

    @Test fun handledAtPruningRetainsAllTimestampsForRetainedIds() {
        val preferences = mapOf(
            "handled_at_a" to 10L,
            "handled_at_b" to 20L
        )
        assertTrue(
            staleHandledAtPreferenceKeys(preferences, "handled_at_", setOf("a", "b")).isEmpty()
        )
    }

    @Test fun handledAtPruningRunsOnFirstUseAndThenAtSixHourIntervals() {
        val interval = PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS
        assertTrue(shouldPrunePersistedHandledAtTimestamps(0L, 1_000L))
        assertFalse(shouldPrunePersistedHandledAtTimestamps(1_000L, 1_000L + interval - 1L))
        assertTrue(shouldPrunePersistedHandledAtTimestamps(1_000L, 1_000L + interval))
        assertFalse(shouldPrunePersistedHandledAtTimestamps(2_000L, 1_000L))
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
