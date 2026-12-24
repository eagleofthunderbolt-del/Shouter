package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerNotificationMigrationTest {
    @Test
    fun markerCommitFailureLeavesMigrationRetryable() {
        var marker = false
        var cancelCount = 0

        val firstAttempt = runLegacyPayloadNotificationMigration(
            isMarked = { marker },
            cancelLegacy = { cancelCount++ },
            persistMarker = { false }
        )

        assertFalse(firstAttempt)
        assertFalse(marker)
        assertEquals(1, cancelCount)

        val retry = runLegacyPayloadNotificationMigration(
            isMarked = { marker },
            cancelLegacy = { cancelCount++ },
            persistMarker = {
                marker = true
                true
            }
        )

        assertTrue(retry)
        assertTrue(marker)
        assertEquals(2, cancelCount)

        val laterRestart = runLegacyPayloadNotificationMigration(
            isMarked = { marker },
            cancelLegacy = { cancelCount++ },
            persistMarker = { false }
        )

        assertTrue(laterRestart)
        assertEquals(2, cancelCount)
    }

    @Test
    fun cancelFailureDoesNotPersistMigrationMarker() {
        var persisted = false

        val result = runLegacyPayloadNotificationMigration(
            isMarked = { false },
            cancelLegacy = { throw IllegalStateException("cancel failed") },
            persistMarker = {
                persisted = true
                true
            }
        )

        assertFalse(result)
        assertFalse(persisted)
    }

    @Test
    fun alreadyMarkedMigrationDoesNotCancelOrPersistAgain() {
        var cancelled = false
        var persisted = false

        val result = runLegacyPayloadNotificationMigration(
            isMarked = { true },
            cancelLegacy = { cancelled = true },
            persistMarker = {
                persisted = true
                true
            }
        )

        assertTrue(result)
        assertFalse(cancelled)
        assertFalse(persisted)
    }
}
