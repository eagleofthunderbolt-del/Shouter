package com.shouter.app

import java.util.concurrent.Executor

/**
 * Serializes durable per-profile recovery-budget writes and reports completion
 * only after the supplied writer has returned. The caller owns UI-thread
 * dispatch; this class deliberately has no Android dependencies.
 */
internal class RendererRecoveryBudgetPersistence(
    private val executor: Executor,
    private val write: (profileId: String, attempts: Int) -> Boolean
) {
    fun persist(
        profileId: String,
        attempts: Int,
        onComplete: (Boolean) -> Unit
    ) {
        executor.execute {
            val persisted = try {
                write(profileId, attempts)
            } catch (_: Exception) {
                false
            }
            onComplete(persisted)
        }
    }
}
