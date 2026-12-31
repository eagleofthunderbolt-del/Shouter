package com.shouter.app

/**
 * Backoff for waiting on a new-chat continuation banner or the restored composer.
 * Retries remain active while monitoring is enabled; only the delay is bounded.
 */
internal object ContextRecoveryRetryPolicy {
    private const val MAX_BACKOFF_STEP = 4
    private const val MAX_RETRY_STATE = 5
    private const val MAX_DELAY_MILLIS = 3_000L

    fun delayMillis(attempt: Int, initialDelayMillis: Long): Long {
        val multiplier = 1L shl attempt.coerceIn(0, MAX_BACKOFF_STEP)
        return (initialDelayMillis * multiplier).coerceAtMost(MAX_DELAY_MILLIS)
    }

    fun nextAttempt(attempt: Int): Int =
        if (attempt >= MAX_RETRY_STATE) MAX_RETRY_STATE else (attempt + 1).coerceAtLeast(0)
}
