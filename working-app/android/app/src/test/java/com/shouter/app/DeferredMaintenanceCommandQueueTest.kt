package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredMaintenanceCommandQueueTest {
    @Test
    fun maintenanceCommandSurvivesDeferralAndMonitorRestartSerialization() {
        val command = ShouterCommand(CommandType.MAINTENANCE_DIAGNOSTICS, UUID)
        val persisted = DeferredMaintenanceCommandQueue.add("", command)

        assertEquals(listOf(command), DeferredMaintenanceCommandQueue.decode(persisted))
        assertEquals(listOf(command), DeferredMaintenanceCommandQueue.decode(persisted))
    }

    @Test
    fun queueDoesNotPersistActivationCommandsOrNotificationText() {
        val activation = ShouterCommand(CommandType.IM_DEACTIVATING, UUID)
        val notification = ShouterCommand(CommandType.NOTIFY_BUT_CONTINUE, OTHER_UUID, "private message")

        assertEquals("", DeferredMaintenanceCommandQueue.add("", activation))
        assertEquals("", DeferredMaintenanceCommandQueue.add("", notification))
    }

    @Test
    fun queueDeduplicatesByUuidAndRemovesOnlyAfterTerminalHandling() {
        val first = ShouterCommand(CommandType.MAINTENANCE_DIAGNOSTICS, UUID)
        val second = ShouterCommand(CommandType.MAINTENANCE_UPDATE_CHECK, OTHER_UUID)
        val encoded = DeferredMaintenanceCommandQueue.add(
            DeferredMaintenanceCommandQueue.add("", first), second
        )
        val withDuplicate = DeferredMaintenanceCommandQueue.add(encoded, first)

        assertEquals(listOf(second, first), DeferredMaintenanceCommandQueue.decode(withDuplicate))
        assertEquals(listOf(second), DeferredMaintenanceCommandQueue.decode(
            DeferredMaintenanceCommandQueue.remove(withDuplicate, UUID)
        ))
    }

    @Test
    fun malformedAndNonMaintenanceEntriesAreIgnored() {
        val encoded = "IM_DEACTIVATING|$UUID\nMAINTENANCE_DIAGNOSTICS|not-a-uuid\n" +
            "MAINTENANCE_UPDATE_STAGE|$OTHER_UUID"
        val decoded = DeferredMaintenanceCommandQueue.decode(encoded)

        assertEquals(listOf(ShouterCommand(CommandType.MAINTENANCE_UPDATE_STAGE, OTHER_UUID)), decoded)
        assertTrue(DeferredMaintenanceCommandQueue.decode("").isEmpty())
    }

    @Test
    fun parserPreservesFirstOccurrenceAndLineEndingSemanticsWithoutSplitFields() {
        val encoded = "MAINTENANCE_DIAGNOSTICS|$UUID\r\n" +
            "MAINTENANCE_UPDATE_CHECK|$OTHER_UUID\r\n" +
            "MAINTENANCE_UPDATE_STAGE|$UUID\n" +
            "MAINTENANCE_DIAGNOSTICS|$UUID|extra\n" +
            "MAINTENANCE_DIAGNOSTICS||\n"

        assertEquals(
            listOf(
                ShouterCommand(CommandType.MAINTENANCE_DIAGNOSTICS, UUID),
                ShouterCommand(CommandType.MAINTENANCE_UPDATE_CHECK, OTHER_UUID)
            ),
            DeferredMaintenanceCommandQueue.decode(encoded)
        )
    }

    @Test
    fun addAndRemoveRetainStableOrderAndReplaceAllOccurrencesOfAnId() {
        val encoded = "MAINTENANCE_DIAGNOSTICS|$UUID\n" +
            "MAINTENANCE_UPDATE_CHECK|$OTHER_UUID\n" +
            "MAINTENANCE_UPDATE_STAGE|$UUID"
        val replacement = ShouterCommand(CommandType.MAINTENANCE_UPDATE_STAGE, UUID)

        val added = DeferredMaintenanceCommandQueue.add(encoded, replacement)
        assertEquals(
            listOf(
                ShouterCommand(CommandType.MAINTENANCE_UPDATE_CHECK, OTHER_UUID),
                replacement
            ),
            DeferredMaintenanceCommandQueue.decode(added)
        )
        assertEquals(
            listOf(ShouterCommand(CommandType.MAINTENANCE_UPDATE_CHECK, OTHER_UUID)),
            DeferredMaintenanceCommandQueue.decode(DeferredMaintenanceCommandQueue.remove(encoded, UUID))
        )
    }

    private companion object {
        const val UUID = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64"
        const val OTHER_UUID = "5a3c9b21-7e4d-4f82-8a63-9c6d2e1f4a75"
    }
}
