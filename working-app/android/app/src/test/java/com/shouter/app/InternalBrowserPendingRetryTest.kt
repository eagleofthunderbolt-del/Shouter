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
    @Test
    fun refusesSendWhenLiveComposerDidNotReceiveText() {
        assertFalse(internalBrowserComposerTextVerified(listOf(""), "Wake up and read"))
        assertFalse(internalBrowserComposerTextVerified(emptyList(), "Wake up and read"))
    }

    @Test
    fun verifiesExpectedTextInExactlyOneLiveComposer() {
        assertTrue(internalBrowserComposerTextVerified(listOf("Wake up and read"), "Wake up and read"))
        assertTrue(internalBrowserComposerTextVerified(listOf("  Wake   up and read  "), "Wake up and read"))
        assertFalse(
            internalBrowserComposerTextVerified(
                listOf("Wake up and read", ""),
                "Wake up and read"
            )
        )
    }

    @Test
    fun rejectsBlankExpectedText() {
        assertFalse(internalBrowserComposerTextVerified(listOf("anything"), "   "))
    }

    @Test
    fun redispatchesSameCommandAfterInsertionFailureBackoff() {
        assertTrue(
            internalBrowserCommandRetryDue(
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 8_001L
            )
        )
        assertFalse(
            internalBrowserCommandRetryDue(
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 7_999L
            )
        )
    }

    @Test
    fun commandRetryStillRespectsHandledAndInFlightState() {
        assertFalse(internalBrowserCommandRetryDue(handled = true, inFlight = false, retryAtMs = 0L, nowMs = 1L))
        assertFalse(internalBrowserCommandRetryDue(handled = false, inFlight = true, retryAtMs = 0L, nowMs = 1L))
    }

    @Test
    fun rejectsComposerTextWithUnexpectedPrefixOrSuffix() {
        assertFalse(internalBrowserComposerTextVerified(listOf("prefix Wake up and read"), "Wake up and read"))
        assertFalse(internalBrowserComposerTextVerified(listOf("Wake up and read suffix"), "Wake up and read"))
    }

}
