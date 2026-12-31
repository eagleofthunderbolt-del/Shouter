package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InternalBrowserDispatchWaitTest {
    @Test fun signatureComparisonDoesNotRequireStringMaterialization() {
        assertTrue(dispatchWaitSignatureMatches("first|second", "first|second"))
        assertFalse(dispatchWaitSignatureMatches("first|second", "first, second"))
        assertFalse(dispatchWaitSignatureMatches("first|second", "first"))
        assertFalse(dispatchWaitSignatureMatches("", "previous"))
    }

    @Test fun dispatchWaitMessagePreservesOriginalCommaSeparatedDiagnostics() {
        assertEquals(
            "No command dispatched; first:handled, second:retry_backoff_until=42",
            dispatchWaitMessage("first:handled|second:retry_backoff_until=42")
        )
        assertEquals("No command dispatched; only:in_flight", dispatchWaitMessage("only:in_flight"))
    }
}
