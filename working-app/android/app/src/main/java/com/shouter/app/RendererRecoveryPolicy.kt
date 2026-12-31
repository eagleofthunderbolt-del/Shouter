package com.shouter.app

/**
 * Bounds automatic WebView recreation after repeated renderer or initialization
 * failures. A stable page resets the counter; after the automatic budget is
 * exhausted, the user can explicitly retry from the panel's Retry button.
 */
internal object RendererRecoveryPolicy {
    const val MAX_AUTOMATIC_ATTEMPTS = 8
    private const val INITIAL_DELAY_MS = 1_500L
    private const val MAX_DELAY_MS = 60_000L

    fun shouldPauseBeforeNextAttempt(completedAttempts: Int): Boolean =
        boundedAttempts(completedAttempts) >= MAX_AUTOMATIC_ATTEMPTS

    fun boundedAttempts(attempts: Int): Int = attempts.coerceIn(0, MAX_AUTOMATIC_ATTEMPTS)

    fun delayMillis(attempt: Int): Long {
        require(attempt > 0) { "attempt must be positive" }
        val shift = (attempt - 1).coerceAtMost(6)
        return (INITIAL_DELAY_MS * (1L shl shift)).coerceAtMost(MAX_DELAY_MS)
    }
}
