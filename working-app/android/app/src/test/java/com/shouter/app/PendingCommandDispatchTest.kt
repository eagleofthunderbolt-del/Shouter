package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PendingCommandDispatchTest {
    @Test
    fun callbackReturningNormallyVisitsEveryCommandInOrder() {
        val visited = mutableListOf<String>()

        dispatchPendingCommandsInOrder(listOf("A", "B", "C")) { command ->
            visited += command
        }

        assertEquals(listOf("A", "B", "C"), visited)
    }

    @Test
    fun callbackExceptionPropagatesAndStopsBeforeFollowingCommand() {
        val visited = mutableListOf<String>()
        val failure = IllegalStateException("synthetic callback failure")

        val thrown = try {
            dispatchPendingCommandsInOrder(listOf("A", "B", "C")) { command ->
                visited += command
                if (command == "B") throw failure
            }
            null
        } catch (error: IllegalStateException) {
            error
        }

        assertSame(failure, thrown)
        assertEquals(listOf("A", "B"), visited)
    }
}
