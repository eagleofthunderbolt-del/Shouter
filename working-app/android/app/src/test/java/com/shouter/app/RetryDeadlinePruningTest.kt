package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryDeadlinePruningTest {
    @Test fun removesExpiredAndExactlyDueDeadlinesOnly() {
        val deadlines = mutableMapOf(
            "expired" to 99L,
            "due" to 100L,
            "future" to 101L
        )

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
}
