package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test

class InternalBrowserPollIntervalTest {
    @Test
    fun commandStateKeysAreIsolatedPerBrowserProfile() {
        val handled = "internal_browser_handled_ids"
        val orvilleKey = internalBrowserProfileStateKey(handled, "orville-profile")
        val wilburKey = internalBrowserProfileStateKey(handled, "wilbur-profile")
        assertEquals("internal_browser_handled_ids_orville-profile", orvilleKey)
        assertEquals("internal_browser_handled_ids_wilbur-profile", wilburKey)
        org.junit.Assert.assertNotEquals(orvilleKey, wilburKey)
    }

    @Test
    fun foregroundPollingBacksOffAsIdleScansAccumulate() {
        assertEquals(1_500L, internalBrowserPollIntervalMs(0, false))
        assertEquals(1_500L, internalBrowserPollIntervalMs(2, false))
        assertEquals(2_500L, internalBrowserPollIntervalMs(3, false))
        assertEquals(2_500L, internalBrowserPollIntervalMs(5, false))
        assertEquals(4_000L, internalBrowserPollIntervalMs(6, false))
        assertEquals(4_000L, internalBrowserPollIntervalMs(9, false))
        assertEquals(5_000L, internalBrowserPollIntervalMs(10, false))
        assertEquals(5_000L, internalBrowserPollIntervalMs(100, false))
    }

    @Test
    fun backgroundPollingRemainsAtExistingInterval() {
        assertEquals(5_000L, internalBrowserPollIntervalMs(0, true))
        assertEquals(5_000L, internalBrowserPollIntervalMs(100, true))
    }

    @Test
    fun negativeIdleCountUsesFastInitialInterval() {
        assertEquals(1_500L, internalBrowserPollIntervalMs(-1, false))
    }
}
