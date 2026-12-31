package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserInspectionRecoveryStateTest {

    @Test
    fun allowsOnlyOneOutstandingInspection() {
        val state = BrowserInspectionRecoveryState()
        val token = state.begin()

        assertNotNull(token)
        assertTrue(state.isInFlight)
        assertNull(state.begin())
    }

    @Test
    fun successfulCompletionClearsFlightAndResetsTimeoutStreak() {
        val state = BrowserInspectionRecoveryState(maxConsecutiveTimeouts = 3)
        val first = requireNotNull(state.begin())
        assertEquals(BrowserInspectionTimeoutResult.RETRY, state.timeout(first))
        assertEquals(1, state.timeoutStreak)

        val second = requireNotNull(state.begin())
        assertTrue(state.complete(second))
        assertFalse(state.isInFlight)
        assertEquals(0, state.timeoutStreak)
    }

    @Test
    fun timedOutTokenCannotCompleteOrTimeoutANewerInspection() {
        val state = BrowserInspectionRecoveryState()
        val old = requireNotNull(state.begin())

        assertEquals(BrowserInspectionTimeoutResult.RETRY, state.timeout(old))
        val current = requireNotNull(state.begin())

        assertFalse(state.complete(old))
        assertEquals(BrowserInspectionTimeoutResult.STALE, state.timeout(old))
        assertTrue(state.isInFlight)
        assertTrue(state.complete(current))
    }

    @Test
    fun retriesFirstAndSecondTimeoutThenPausesOnThird() {
        val state = BrowserInspectionRecoveryState(maxConsecutiveTimeouts = 3)

        repeat(2) {
            val token = requireNotNull(state.begin())
            assertEquals(BrowserInspectionTimeoutResult.RETRY, state.timeout(token))
        }

        val third = requireNotNull(state.begin())
        assertEquals(BrowserInspectionTimeoutResult.PAUSE, state.timeout(third))
        assertFalse(state.isInFlight)
        assertEquals(3, state.timeoutStreak)
    }

    @Test
    fun successfulInspectionResetsCircuitBreaker() {
        val state = BrowserInspectionRecoveryState(maxConsecutiveTimeouts = 2)
        val first = requireNotNull(state.begin())
        assertEquals(BrowserInspectionTimeoutResult.RETRY, state.timeout(first))

        val recovered = requireNotNull(state.begin())
        assertTrue(state.complete(recovered))

        val next = requireNotNull(state.begin())
        assertEquals(BrowserInspectionTimeoutResult.RETRY, state.timeout(next))
    }

    @Test
    fun resetAndCancelInvalidateOutstandingTokens() {
        val state = BrowserInspectionRecoveryState()
        val resetToken = requireNotNull(state.begin())
        state.reset()
        assertFalse(state.complete(resetToken))
        assertFalse(state.isInFlight)
        assertEquals(0, state.timeoutStreak)

        val cancelledToken = requireNotNull(state.begin())
        state.cancel()
        assertFalse(state.complete(cancelledToken))
        assertFalse(state.isInFlight)
    }
    @Test
    fun synchronousCallbackFailureIsPropagatedRatherThanClassifiedAsDispatchFailure() {
        val expected = IllegalStateException("callback processing failed")
        var dispatchFailure: RuntimeException? = null

        try {
            dispatchBrowserInspectionSafely<String>(
                dispatch = { callback -> callback("page") },
                onResult = { throw expected },
                onDispatchFailure = { dispatchFailure = it }
            )
            throw AssertionError("Expected callback failure to propagate")
        } catch (actual: IllegalStateException) {
            assertTrue(actual === expected)
        }

        assertNull(dispatchFailure)
    }

    @Test
    fun dispatchFailureIsReportedToRecoveryHandler() {
        val expected = IllegalStateException("inspection dispatch failed")
        var reported: RuntimeException? = null

        dispatchBrowserInspectionSafely<String>(
            dispatch = { throw expected },
            onResult = { },
            onDispatchFailure = { reported = it }
        )

        assertTrue(reported === expected)
    }

}
