package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDeletionCleanupTest {
    @Test
    fun tombstoneEnumerationFailsClosedOnMalformedEntries() {
        assertEquals(
            setOf("profile-a"),
            pendingProfileIdsFromTombstones(
                mapOf(
                    "delete_pending_profile-a" to true,
                    "delete_pending_profile-b" to false,
                    "label_profile-c" to "not a tombstone"
                )
            )
        )
        try {
            pendingProfileIdsFromTombstones(mapOf("delete_pending_profile-a" to "true"))
            throw AssertionError("Malformed tombstone value must fail closed")
        } catch (_: IllegalStateException) {
            // Expected: startup cleanup must not silently skip an unreadable tombstone.
        }
        try {
            pendingProfileIdsFromTombstones(mapOf("delete_pending_" to true))
            throw AssertionError("Empty tombstone profile ID must fail closed")
        } catch (_: IllegalStateException) {
            // Expected: a tombstone without an owner cannot be safely cleaned.
        }
    }

    @Test
    fun commandStateKeyInventoryIsExactToOneProfile() {
        val keys = setOf(
            "internal_browser_handled_ids_profile-a",
            "internal_browser_handled_at_profile-a-command-1",
            "internal_browser_handled_at_pruned_at_profile-a",
            "internal_browser_notified_ids_profile-a",
            "internal_browser_in_flight_ids_profile-a",
            "internal_browser_pending_send_ids_profile-a",
            "internal_browser_pending_send_url_profile-a-command-1",
            "internal_browser_pending_send_text_profile-a-command-1",
            "internal_browser_pending_send_context_recovery_profile-a-command-1",
            "internal_browser_pending_send_clicked_profile-a-command-1",
            "internal_browser_pending_send_insertion_verified_profile-a-command-1",
            "internal_browser_pending_send_legacy_reinserted_profile-a-command-1",
            "internal_browser_retry_after_profile-a-command-1",
            "internal_browser_context_replay_started_profile-a-command-1",
            "internal_browser_context_replay_text_profile-a-command-1",
            "internal_browser_deferred_maintenance_commands_profile-a",
            "workspace_queued_message_profile-a",
            "internal_browser_handled_ids_profile-b",
            "internal_browser_retry_after_profile-b-command-2",
            "internal_browser_retry_deadline_pruned_at"
        )

        val removed = internalBrowserProfileStatePreferenceKeys(keys, "profile-a")

        assertEquals(keys.filterTo(linkedSetOf()) { it.contains("profile-a") }, removed)
        assertFalse("profile-b state must remain", removed.any { it.contains("profile-b") })
        assertFalse("global retry checkpoint must remain", "internal_browser_retry_deadline_pruned_at" in removed)
    }

    @Test
    fun maintenanceLedgerNamespaceIsProfileScoped() {
        val first = maintenanceOperationPreferenceKeyPrefix("profile-a")
        val second = maintenanceOperationPreferenceKeyPrefix("profile-b")

        assertTrue(first.startsWith("maintenance_operation_v1_"))
        assertTrue("profile hash namespace must end at the command separator", first.endsWith("_"))
        assertFalse(first == second)
        assertFalse(first.startsWith(second))
    }

    @Test
    fun maintenanceLedgerCleanupChecksEncodedProfileOwnership() {
        assertEquals(
            true,
            maintenanceOperationRecordBelongsToProfile(
                "1|profile-a|command-1|UPDATE_CHECK|COMPLETED|generation|10|20",
                "profile-a"
            )
        )
        assertEquals(
            false,
            maintenanceOperationRecordBelongsToProfile(
                "1|profile-b|command-1|UPDATE_CHECK|COMPLETED|generation|10|20",
                "profile-a"
            )
        )
        assertEquals(null, maintenanceOperationRecordBelongsToProfile("malformed", "profile-a"))
        assertEquals(null, maintenanceOperationRecordBelongsToProfile("2|profile-a|command-1", "profile-a"))
    }

    @Test
    fun expandedPanelCleanupPreservesOtherProfiles() {
        assertEquals(
            "profile-b,profile-c",
            expandedPanelIdsAfterProfileDeletion("profile-a,profile-b,profile-a,profile-c", "profile-a")
        )
        assertEquals("", expandedPanelIdsAfterProfileDeletion("profile-a", "profile-a"))
        assertEquals("profile-b", expandedPanelIdsAfterProfileDeletion("profile-b", "profile-a"))
    }

    @Test
    fun cleanupRemovesOnlyTombstonedProfileAcrossAllStores() {
        val store = MemoryCleanupStore().apply {
            tombstones += "deleted-profile"
            commandState += "deleted-profile" to setOf("pending-send", "retry")
            commandState += "active-profile" to setOf("pending-send")
            diagnostics += "deleted-profile"
            diagnostics += "active-profile"
            maintenance += "deleted-profile"
            maintenance += "active-profile"
            expanded += "deleted-profile"
            expanded += "active-profile"
        }

        assertTrue(ProfileDeletionCleanupCore(store).cleanPendingProfiles())

        assertFalse("deleted profile tombstone cleared", "deleted-profile" in store.tombstones)
        assertFalse("deleted command state cleared", "deleted-profile" in store.commandState)
        assertFalse("deleted diagnostics cleared", "deleted-profile" in store.diagnostics)
        assertFalse("deleted maintenance ledger cleared", "deleted-profile" in store.maintenance)
        assertFalse("deleted workspace reference cleared", "deleted-profile" in store.expanded)
        assertEquals(setOf("pending-send"), store.commandState["active-profile"])
        assertTrue("active diagnostics preserved", "active-profile" in store.diagnostics)
        assertTrue("active ledger preserved", "active-profile" in store.maintenance)
        assertTrue("active workspace reference preserved", "active-profile" in store.expanded)
    }

    @Test
    fun failedStoreCommitKeepsTombstoneForIdempotentRetry() {
        val store = MemoryCleanupStore().apply {
            tombstones += "deleted-profile"
            commandState += "deleted-profile" to setOf("handled", "pending")
            failDiagnosticsFor += "deleted-profile"
        }
        val cleanup = ProfileDeletionCleanupCore(store)

        assertFalse(cleanup.cleanPendingProfiles())
        assertTrue("failed cleanup must retain its tombstone", "deleted-profile" in store.tombstones)
        assertFalse("successful command-state cleanup can be safely repeated", "deleted-profile" in store.commandState)
        assertFalse("other cleanup stages should still run", "deleted-profile" in store.maintenance)

        store.failDiagnosticsFor.clear()
        assertTrue(cleanup.cleanPendingProfiles())
        assertFalse("tombstone is removed only after every store succeeds", "deleted-profile" in store.tombstones)
        assertFalse("diagnostics retry completed", "deleted-profile" in store.diagnostics)
    }

    @Test
    fun writesFromOldProcessBeforeRestartCleanupAreRemoved() {
        val store = MemoryCleanupStore().apply {
            tombstones += "deleted-profile"
            // Models an asynchronous callback writing after the Remove action but
            // before Android starts the next process and invokes Application.onCreate.
            commandState += "deleted-profile" to setOf("late-callback-write")
        }

        assertTrue(ProfileDeletionCleanupCore(store).cleanPendingProfiles())
        assertFalse("late callback state is swept on process start", "deleted-profile" in store.commandState)
    }

    private class MemoryCleanupStore : ProfileDeletionCleanupStore {
        val tombstones = linkedSetOf<String>()
        val commandState = mutableMapOf<String, Set<String>>()
        val diagnostics = linkedSetOf<String>()
        val maintenance = linkedSetOf<String>()
        val expanded = linkedSetOf<String>()
        val failDiagnosticsFor = linkedSetOf<String>()

        override fun pendingProfileIds(): Set<String> = tombstones.toSet()
        override fun clearCommandState(profileId: String): Boolean {
            commandState.remove(profileId)
            return true
        }
        override fun clearDiagnostics(profileId: String): Boolean {
            if (profileId in failDiagnosticsFor) return false
            diagnostics.remove(profileId)
            return true
        }
        override fun clearMaintenanceOperations(profileId: String): Boolean {
            maintenance.remove(profileId)
            return true
        }
        override fun clearWorkspaceReference(profileId: String): Boolean {
            expanded.remove(profileId)
            return true
        }
        override fun clearTombstone(profileId: String): Boolean {
            tombstones.remove(profileId)
            return true
        }
    }
}
