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
    @Test
    fun legacyGlobalHandledAndPendingSendIdsRemainQuarantinedAfterProfileSplit() {
        val legacyHandled = setOf("already-notified")
        val legacyPendingSend = setOf("send-outcome-uncertain")
        val profileA = setOf("profile-a-only")
        val profileB = setOf("profile-b-only")

        assertEquals(true, internalBrowserCommandIsHandled(profileA, legacyHandled, legacyPendingSend, "already-notified"))
        assertEquals(true, internalBrowserCommandIsHandled(profileB, legacyHandled, legacyPendingSend, "send-outcome-uncertain"))
        assertEquals(false, internalBrowserCommandIsHandled(profileA, legacyHandled, legacyPendingSend, "profile-b-only"))
        assertEquals(false, internalBrowserCommandIsHandled(profileB, legacyHandled, legacyPendingSend, "profile-a-only"))
    }

    @Test
    fun legacyNotificationAndInFlightStateRemainVisibleWithoutSharingNewProfileWrites() {
        assertEquals(
            true,
            internalBrowserNotificationWasSent(setOf("profile-a"), setOf("legacy-notified"), "legacy-notified")
        )
        assertEquals(
            20_000L,
            internalBrowserInFlightTimestamp(
                profileInFlight = mapOf("command" to 10_000L),
                legacyInFlight = mapOf("command" to 20_000L),
                commandId = "command"
            )
        )
        assertEquals(30_000L, internalBrowserRetryDeadline(profileDeadline = 10_000L, legacyDeadline = 30_000L))
    }

    @Test
    fun legacyContextReplayMarkerPreventsASecondReplayAfterProfileUpgrade() {
        assertEquals(true, internalBrowserContextReplayWasStarted(profileStarted = false, legacyStarted = true))
        assertEquals(true, internalBrowserContextReplayWasStarted(profileStarted = true, legacyStarted = false))
        assertEquals(false, internalBrowserContextReplayWasStarted(profileStarted = false, legacyStarted = false))
    }

    @Test
    fun legacyContextReplayTextRemainsAvailableUntilProfileScopedReplayStarts() {
        assertEquals("legacy activation", internalBrowserContextReplayText(profileText = null, legacyText = "legacy activation"))
        assertEquals("profile activation", internalBrowserContextReplayText(profileText = "profile activation", legacyText = "legacy activation"))
        assertEquals(null, internalBrowserContextReplayText(profileText = null, legacyText = null))
    }

}
