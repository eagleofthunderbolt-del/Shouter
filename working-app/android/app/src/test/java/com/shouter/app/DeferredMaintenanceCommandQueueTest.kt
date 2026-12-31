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
        val encoded = "IM_DEACTIVATING|$UUID\nMAINTENANCE_DIAGNOSTICS|not-a-uuid\nMAINTENANCE_UPDATE_STAGE|$OTHER_UUID"
        val decoded = DeferredMaintenanceCommandQueue.decode(encoded)

        assertEquals(listOf(ShouterCommand(CommandType.MAINTENANCE_UPDATE_STAGE, OTHER_UUID)), decoded)
        assertTrue(DeferredMaintenanceCommandQueue.decode("").isEmpty())
    }

    private companion object {
        const val UUID = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64"
        const val OTHER_UUID = "5a3c9b21-7e4d-4f82-8a63-9c6d2e1f4a75"
    }
}
