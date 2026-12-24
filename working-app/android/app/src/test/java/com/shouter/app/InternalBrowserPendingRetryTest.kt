package com.shouter.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InternalBrowserPendingRetryTest {
    @Test
    fun retriesSavedPendingSendAfterBackoffEvenWhenCommentIsGone() {
        assertTrue(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 8_001L
            )
        )
    }

    @Test
    fun doesNotRetryBeforeBackoffExpires() {
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 7_999L
            )
        )
    }

    @Test
    fun doesNotRetryWhenAlreadyHandledOrInFlight() {
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = true,
                inFlight = false,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = false,
                inFlight = true,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
    }

    @Test
    fun doesNotRetryWithoutSavedPendingSend() {
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = false,
                handled = false,
                inFlight = false,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
    }
}
