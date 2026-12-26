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
    @Test
    fun failedNotificationMigrationDoesNotEnterEventProcessing() {
        var rootInspections = 0
        var readyCallbacks = 0

        val proceeded = runAfterNotificationMigration(
            currentlyReady = false,
            migrate = { false },
            action = { rootInspections++; readyCallbacks++ }
        )

        assertFalse(proceeded)
        assertEquals(0, rootInspections)
        assertEquals(0, readyCallbacks)
    }

    @Test
    fun successfulRetryMarksReadyAndStopsFurtherMigrationAttempts() {
        var attempts = 0
        var readyCallbacks = 0

        val first = runAfterNotificationMigration(
            currentlyReady = false,
            migrate = { attempts++; false },
            action = { readyCallbacks++ }
        )
        assertFalse(first)
        assertEquals(1, attempts)
        assertEquals(0, readyCallbacks)

        val second = runAfterNotificationMigration(
            currentlyReady = false,
            migrate = { attempts++; true },
            action = { readyCallbacks++ }
        )
        assertTrue(second)
        assertEquals(2, attempts)
        assertEquals(1, readyCallbacks)

        val laterEvent = runAfterNotificationMigration(
            currentlyReady = true,
            migrate = { attempts++; false },
            action = { readyCallbacks++ }
        )
        assertTrue(laterEvent)
        assertEquals(2, attempts)
        assertEquals(2, readyCallbacks)
    }

    @Test
    fun migrationExceptionFailsClosedWithoutRunningAction() {
        var actionCalls = 0

        val proceeded = runAfterNotificationMigration(
            currentlyReady = false,
            migrate = { throw SecurityException("migration unavailable") },
            action = { actionCalls++ }
        )

        assertFalse(proceeded)
        assertEquals(0, actionCalls)
    }

}
