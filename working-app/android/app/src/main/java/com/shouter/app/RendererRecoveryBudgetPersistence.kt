package com.shouter.app

import java.util.concurrent.Executor

/**
 * Maintains a process-wide view of each profile's recovery budget and serializes
 * durable reads, increments, and resets. Pending operations are reflected by
 * read(), so a recreated Activity cannot observe an older disk value while a
 * prior Activity's write is still queued.
 *
 * Failed operations leave the last successfully persisted value authoritative.
 * Later increments are calculated from that durable value, not from a failed
 * optimistic reset.
 */
internal class RendererRecoveryBudgetPersistence(
    private val executor: Executor,
    private val readPersisted: (profileId: String) -> Int,
    private val write: (profileId: String, attempts: Int) -> Boolean
) {
    private enum class Operation { INCREMENT, RESET }

    private data class PendingOperation(
        val id: Long,
        val operation: Operation
    )

    private data class State(
        var durableAttempts: Int,
        var nextOperationId: Long = 0,
        val pending: MutableList<PendingOperation> = mutableListOf()
    )

    private val lock = Any()
    private val states = mutableMapOf<String, State>()

    fun read(profileId: String): Int = synchronized(lock) {
        val state = stateFor(profileId)
        visibleAttempts(state)
    }

    fun increment(profileId: String, onComplete: (Boolean, Int) -> Unit) {
        enqueue(profileId, Operation.INCREMENT, onComplete)
    }

    fun reset(profileId: String, onComplete: (Boolean, Int) -> Unit) {
        enqueue(profileId, Operation.RESET, onComplete)
    }

    private fun enqueue(
        profileId: String,
        operation: Operation,
        onComplete: (Boolean, Int) -> Unit
    ) {
        val pending = synchronized(lock) {
            val state = stateFor(profileId)
            val item = PendingOperation(++state.nextOperationId, operation)
            state.pending += item
            item
        }

        executor.execute {
            val target = synchronized(lock) {
                val state = stateFor(profileId)
                when (pending.operation) {
                    Operation.INCREMENT -> (state.durableAttempts + 1).coerceAtMost(MAX_ATTEMPTS)
                    Operation.RESET -> 0
                }
            }
            val persisted = try {
                write(profileId, target)
            } catch (_: Exception) {
                false
            }
            val effective = synchronized(lock) {
                val state = stateFor(profileId)
                if (persisted) state.durableAttempts = target
                state.pending.removeAll { it.id == pending.id }
                visibleAttempts(state)
            }
            onComplete(persisted, effective)
        }
    }

    private fun stateFor(profileId: String): State =
        states.getOrPut(profileId) {
            val persisted = try {
                readPersisted(profileId)
            } catch (_: Exception) {
                0
            }
            State(persisted.coerceIn(0, MAX_ATTEMPTS))
        }

    private fun visibleAttempts(state: State): Int {
        var visible = state.durableAttempts
        state.pending.forEach { pending ->
            visible = when (pending.operation) {
                Operation.INCREMENT -> (visible + 1).coerceAtMost(MAX_ATTEMPTS)
                Operation.RESET -> 0
            }
        }
        return visible
    }

    private companion object {
        const val MAX_ATTEMPTS = 8
    }
}
