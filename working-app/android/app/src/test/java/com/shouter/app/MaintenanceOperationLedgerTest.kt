package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class MaintenanceOperationLedgerTest {
    @Test
    fun duplicateUuidAfterThirtySecondsDoesNotStartSecondWorker() {
        val store = MemoryStore()
        val clock = AtomicLong(1_000L)
        val ledger = MaintenanceOperationLedgerCore(store, clock::get) { "generation-one" }
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val invocations = AtomicInteger(0)
        val worker = Thread {
            val claim = claimAndLaunchMaintenanceOperation(
                claim = { ledger.claim(PROFILE, UUID, "UPDATE_STAGE") },
                launch = { operation ->
                    invocations.incrementAndGet()
                    started.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                    check(ledger.complete(PROFILE, UUID, operation.generation, MaintenanceOperationState.COMPLETED))
                }
            )
            check(claim is MaintenanceOperationClaim.Claimed)
        }

        worker.start()
        assertTrue("worker did not start", started.await(2, TimeUnit.SECONDS))
        clock.set(32_000L)

        val duplicate = claimAndLaunchMaintenanceOperation(
            claim = { ledger.claim(PROFILE, UUID, "UPDATE_STAGE") },
            launch = { invocations.incrementAndGet() }
        )
        assertTrue(duplicate is MaintenanceOperationClaim.Existing)
        assertEquals(MaintenanceOperationState.RUNNING,
            (duplicate as MaintenanceOperationClaim.Existing).operation.state)
        assertEquals("duplicate UUID must not invoke a second worker", 1, invocations.get())

        release.countDown()
        worker.join(2_000L)
        assertFalse("worker should have completed", worker.isAlive)
        val completedDuplicate = ledger.claim(PROFILE, UUID, "UPDATE_STAGE")
        assertTrue(completedDuplicate is MaintenanceOperationClaim.Existing)
        assertEquals(MaintenanceOperationState.COMPLETED,
            (completedDuplicate as MaintenanceOperationClaim.Existing).operation.state)
        assertEquals(1, invocations.get())
    }

    @Test
    fun orphanedRunningOperationIsQuarantinedOnProcessRestart() {
        val store = MemoryStore()
        val clock = AtomicLong(5_000L)
        val firstProcess = MaintenanceOperationLedgerCore(store, clock::get) { "old-process-generation" }
        val firstClaim = firstProcess.claim(PROFILE, UUID, "UPDATE_STAGE")
        assertTrue(firstClaim is MaintenanceOperationClaim.Claimed)

        clock.set(6_000L)
        val restartedProcess = MaintenanceOperationLedgerCore(store, clock::get) { "new-process-generation" }
        val duplicate = restartedProcess.claim(PROFILE, UUID, "UPDATE_STAGE")

        assertTrue(duplicate is MaintenanceOperationClaim.Existing)
        assertEquals(MaintenanceOperationState.QUARANTINED,
            (duplicate as MaintenanceOperationClaim.Existing).operation.state)
    }

    @Test
    fun completionRequiresMatchingGenerationAndRunningState() {
        val store = MemoryStore()
        val ledger = MaintenanceOperationLedgerCore(store, { 10_000L }) { "expected-generation" }
        val claim = ledger.claim(PROFILE, UUID, "UPDATE_CHECK") as MaintenanceOperationClaim.Claimed

        assertFalse(ledger.complete(PROFILE, UUID, "stale-generation", MaintenanceOperationState.COMPLETED))
        assertTrue(ledger.complete(PROFILE, UUID, claim.operation.generation, MaintenanceOperationState.COMPLETED))
        assertFalse(ledger.complete(PROFILE, UUID, claim.operation.generation, MaintenanceOperationState.FAILED))
    }

    private class MemoryStore : MaintenanceOperationStore {
        private val values = mutableMapOf<String, String>()

        @Synchronized
        override fun keys(): Set<String> = values.keys.toSet()

        @Synchronized
        override fun read(key: String): String? = values[key]

        @Synchronized
        override fun write(key: String, value: String): Boolean {
            values[key] = value
            return true
        }
    }

    private companion object {
        const val PROFILE = "profile-123"
        const val UUID = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64"
    }
}
