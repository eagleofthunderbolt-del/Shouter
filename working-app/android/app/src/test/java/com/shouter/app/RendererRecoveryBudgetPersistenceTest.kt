package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.Executor

class RendererRecoveryBudgetPersistenceTest {

    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runNext() {
            tasks.removeFirst().run()
        }

        fun runAll() {
            while (tasks.isNotEmpty()) runNext()
        }
    }

    @Test
    fun readIncludesQueuedIncrementWhenActivityIsRecreated() {
        val executor = QueuedExecutor()
        var diskValue = 2
        val writes = mutableListOf<Int>()
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { diskValue },
            write = { _, attempts ->
                writes += attempts
                diskValue = attempts
                true
            }
        )

        assertEquals(2, persistence.read("profile-a"))
        persistence.increment("profile-a") { _, _ -> } // Activity A reserves attempt 3.
        assertEquals(3, persistence.read("profile-a")) // Activity B sees pending attempt 3.
        persistence.increment("profile-a") { _, _ -> } // Activity B reserves attempt 4.

        executor.runAll()

        assertEquals(listOf(3, 4), writes)
        assertEquals(4, diskValue)
        assertEquals(4, persistence.read("profile-a"))
    }

    @Test
    fun failedResetDoesNotAllowFollowingIncrementToOverwriteDurableBudgetWithOne() {
        val executor = QueuedExecutor()
        var diskValue = 5
        val writes = mutableListOf<Int>()
        var allowReset = false
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { diskValue },
            write = { _, attempts ->
                writes += attempts
                if (attempts == 0 && !allowReset) false
                else {
                    diskValue = attempts
                    true
                }
            }
        )

        assertEquals(5, persistence.read("profile-a"))
        persistence.reset("profile-a") { _, _ -> }
        persistence.increment("profile-a") { _, _ -> }
        executor.runAll()

        assertEquals(listOf(0, 6), writes)
        assertEquals(6, diskValue)
        assertEquals(6, persistence.read("profile-a"))
    }

    @Test
    fun failedIncrementLeavesLastDurableBudgetAuthoritative() {
        val executor = QueuedExecutor()
        var diskValue = 7
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { diskValue },
            write = { _, attempts ->
                if (attempts == 8) false else {
                    diskValue = attempts
                    true
                }
            }
        )
        var result: Pair<Boolean, Int>? = null

        persistence.increment("profile-a") { success, attempts -> result = success to attempts }
        assertEquals(8, persistence.read("profile-a"))
        executor.runNext()

        assertEquals(false to 7, result)
        assertEquals(7, persistence.read("profile-a"))
    }

    @Test
    fun reportsSuccessOnlyAfterDurableWriterReturns() {
        val executor = QueuedExecutor()
        var diskValue = 0
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { diskValue },
            write = { _, attempts -> diskValue = attempts; true }
        )
        var result: Pair<Boolean, Int>? = null

        persistence.increment("profile-a") { success, attempts -> result = success to attempts }

        assertEquals(0, diskValue)
        assertNull(result)

        executor.runNext()

        assertEquals(1, diskValue)
        assertEquals(true to 1, result)
    }

    @Test
    fun reportsWriterFailureWithoutClaimingPersistence() {
        val executor = QueuedExecutor()
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { 8 },
            write = { _, _ -> false }
        )
        var result: Pair<Boolean, Int>? = null

        persistence.reset("profile-a") { success, attempts -> result = success to attempts }
        assertNull(result)

        executor.runNext()

        assertEquals(false to 8, result)
        assertEquals(8, persistence.read("profile-a"))
    }

    @Test
    fun convertsWriterExceptionIntoPersistenceFailure() {
        val executor = QueuedExecutor()
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { 2 },
            write = { _, _ -> throw IllegalStateException("storage unavailable") }
        )
        var result: Pair<Boolean, Int>? = null

        persistence.increment("profile-a") { success, attempts -> result = success to attempts }
        executor.runNext()

        assertFalse(requireNotNull(result).first)
        assertEquals(2, result?.second)
        assertEquals(2, persistence.read("profile-a"))
    }

    @Test
    fun capsQueuedIncrementsAtSupportedMaximum() {
        val executor = QueuedExecutor()
        var diskValue = 7
        val writes = mutableListOf<Int>()
        val persistence = RendererRecoveryBudgetPersistence(
            executor,
            readPersisted = { diskValue },
            write = { _, attempts -> writes += attempts; diskValue = attempts; true }
        )

        persistence.increment("profile-a") { _, _ -> }
        persistence.increment("profile-a") { _, _ -> }
        executor.runAll()

        assertEquals(listOf(8, 8), writes)
        assertEquals(8, persistence.read("profile-a"))
    }
}
