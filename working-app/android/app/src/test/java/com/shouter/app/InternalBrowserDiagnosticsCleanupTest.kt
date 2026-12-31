package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test

class InternalBrowserDiagnosticsCleanupTest {
    @Test fun cleanupTargetsOnlyTheDeletedProfilesDiagnosticKeys() {
        assertEquals(
            listOf("events_profile-a", "status_profile-a", "status_time_profile-a"),
            internalBrowserDiagnosticPreferenceKeys("profile-a")
        )
        assertEquals(
            listOf("events_profile-b", "status_profile-b", "status_time_profile-b"),
            internalBrowserDiagnosticPreferenceKeys("profile-b")
        )
    }
}
