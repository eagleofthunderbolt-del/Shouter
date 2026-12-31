package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RendererCallbackRegistryTest {
    private class FakeScheduler {
        data class Entry(val runnable: Runnable, val delayMs: Long)
        val pending = mutableListOf<Entry>()
        fun post(runnable: Runnable, delayMs: Long) {
            pending += Entry(runnable, delayMs)
        }
        fun remove(runnable: Runnable) {
            pending.removeAll { it.runnable === runnable }
        }
        fun run(entry: Entry) {
            pending.removeAll { it.runnable === entry.runnable }
            entry.runnable.run()
        }
    }

    private fun registry(scheduler: FakeScheduler) = RendererCallbackRegistry(
        postDelayed = scheduler::post,
        removeCallbacks = scheduler::remove
    )

    @Test
    fun replacingRecoveryCallbackRemovesOldRunnableAndRunsOnlyNewest() {
        val scheduler = FakeScheduler()
        val callbacks = registry(scheduler)
        var calls = 0

        callbacks.postRecovery(60_000L) { calls += 1 }
        val stale = scheduler.pending.single()
        callbacks.postRecovery(1_500L) { calls += 10 }
        val current = scheduler.pending.single()

        assertEquals(1_500L, current.delayMs)
        assertTrue(stale.runnable !== current.runnable)
        stale.runnable.run() // Simulate a callback already dequeued before cancellation.
        assertEquals(0, calls)
        scheduler.run(current)
        assertEquals(10, calls)
        assertTrue(scheduler.pending.isEmpty())
    }

    @Test
    fun stabilityCallbacksCoalesceToOnePendingReset() {
        val scheduler = FakeScheduler()
        val callbacks = registry(scheduler)
        var resets = 0

        callbacks.postStability(30_000L) { resets += 1 }
        val stale = scheduler.pending.single()
        callbacks.postStability(30_000L) { resets += 10 }
        val current = scheduler.pending.single()

        assertTrue(stale.runnable !== current.runnable)
        stale.runnable.run()
        assertEquals(0, resets)
        scheduler.run(current)
        assertEquals(10, resets)
    }

    @Test
    fun cancelAllRemovesBothCallbacksAndFencesAlreadyDequeuedRunnables() {
        val scheduler = FakeScheduler()
        val callbacks = registry(scheduler)
        var calls = 0

        callbacks.postRecovery(60_000L) { calls += 1 }
        callbacks.postStability(30_000L) { calls += 1 }
        val stale = scheduler.pending.map { it.runnable }

        callbacks.cancelAll()
        assertTrue(scheduler.pending.isEmpty())
        stale.forEach(Runnable::run)
        assertEquals(0, calls)
    }

    @Test
    fun recoveryActionCanScheduleItsNextRetry() {
        val scheduler = FakeScheduler()
        val callbacks = registry(scheduler)
        var calls = 0

        callbacks.postRecovery(1_500L) {
            calls += 1
            callbacks.postRecovery(3_000L) { calls += 10 }
        }
        scheduler.run(scheduler.pending.single())
        assertEquals(1, calls)
        assertEquals(3_000L, scheduler.pending.single().delayMs)
        scheduler.run(scheduler.pending.single())
        assertEquals(11, calls)
        assertTrue(scheduler.pending.isEmpty())
    }

    @Test
    fun cancelingOneRoleLeavesOtherRoleScheduled() {
        val scheduler = FakeScheduler()
        val callbacks = registry(scheduler)
        var recoveryCalls = 0
        var stabilityCalls = 0

        callbacks.postRecovery(1_500L) { recoveryCalls += 1 }
        callbacks.postStability(30_000L) { stabilityCalls += 1 }
        val recovery = scheduler.pending.first { it.delayMs == 1_500L }
        val stability = scheduler.pending.first { it.delayMs == 30_000L }

        callbacks.cancelRecovery()
        assertEquals(1, scheduler.pending.size)
        scheduler.run(stability)
        recovery.runnable.run()
        assertEquals(0, recoveryCalls)
        assertEquals(1, stabilityCalls)
        assertFalse(scheduler.pending.any { it.runnable === recovery.runnable })
    }
}
