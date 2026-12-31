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
    fun reportsSuccessOnlyAfterDurableWriterReturns() {
        val executor = QueuedExecutor()
        val writes = mutableListOf<Pair<String, Int>>()
        val persistence = RendererRecoveryBudgetPersistence(executor) { profileId, attempts ->
            writes += profileId to attempts
            true
        }
        var result: Boolean? = null

        persistence.persist("profile-a", 4) { result = it }

        assertTrue(writes.isEmpty())
        assertNull(result)

        executor.runNext()

        assertEquals(listOf("profile-a" to 4), writes)
        assertEquals(true, result)
    }

    @Test
    fun reportsWriterFailureWithoutClaimingPersistence() {
        val executor = QueuedExecutor()
        val persistence = RendererRecoveryBudgetPersistence(executor) { _, _ -> false }
        var result: Boolean? = null

        persistence.persist("profile-a", 8) { result = it }
        assertNull(result)

        executor.runNext()

        assertEquals(false, result)
    }

    @Test
    fun convertsWriterExceptionIntoPersistenceFailure() {
        val executor = QueuedExecutor()
        val persistence = RendererRecoveryBudgetPersistence(executor) { _, _ ->
            throw IllegalStateException("storage unavailable")
        }
        var result: Boolean? = null

        persistence.persist("profile-a", 2) { result = it }
        executor.runNext()

        assertFalse(requireNotNull(result))
    }

    @Test
    fun preservesSubmissionOrderForBudgetUpdates() {
        val executor = QueuedExecutor()
        val writes = mutableListOf<Int>()
        val persistence = RendererRecoveryBudgetPersistence(executor) { _, attempts ->
            writes += attempts
            true
        }

        persistence.persist("profile-a", 0) { }
        persistence.persist("profile-a", 1) { }
        persistence.persist("profile-a", 2) { }
        assertTrue(writes.isEmpty())

        executor.runAll()

        assertEquals(listOf(0, 1, 2), writes)
    }
}
