package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InternalBrowserRateLimitCoordinatorTest {
    @Test
    fun parsesChatGptReliabilityNoticeAndAddsOneMinuteBuffer() {
        val minutes = InternalBrowserRateLimitCoordinator.parseRetryMinutes(
            "We're doing a quick check to keep ChatGPT reliable. Try again in 30 minutes."
        )
        assertEquals(30, minutes)
        assertEquals(31L * 60_000L, InternalBrowserRateLimitCoordinator.cooldownDurationMs(minutes!!))
    }

    @Test
    fun appliesTheOneMinuteBufferToShorterWaits() {
        assertEquals(
            6L * 60_000L,
            InternalBrowserRateLimitCoordinator.cooldownDurationMs(
                InternalBrowserRateLimitCoordinator.parseRetryMinutes("Try again in 5 minutes.")!!
            )
        )
        assertEquals(
            2L * 60_000L,
            InternalBrowserRateLimitCoordinator.cooldownDurationMs(
                InternalBrowserRateLimitCoordinator.parseRetryMinutes("Try again in 1 minute.")!!
            )
        )
    }

    @Test
    fun doesNotClassifyOrdinaryTextAsRateLimit() {
        assertNull(InternalBrowserRateLimitCoordinator.parseRetryMinutes("Try again in a few seconds."))
    }

    @Test
    fun capsUnreasonablyLargeParsedWait() {
        assertEquals(24 * 60, InternalBrowserRateLimitCoordinator.parseRetryMinutes(
            "Quick check to keep ChatGPT reliable. Try again in 9000 minutes."
        ))
    }
}
