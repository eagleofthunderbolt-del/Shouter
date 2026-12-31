package com.shouter.app

internal enum class BrowserInspectionTimeoutResult {
    STALE,
    RETRY,
    PAUSE
}

/**
 * Tracks one outstanding WebView inspection callback.
 *
 * A timed-out token is invalidated before another inspection can begin, so a
 * late callback cannot complete or mutate the newer inspection. Repeated
 * timeouts eventually pause monitoring rather than allowing an unbounded queue
 * of JavaScript evaluations against a stalled renderer.
 */
internal class BrowserInspectionRecoveryState(
    private val maxConsecutiveTimeouts: Int = 3
) {
    private var nextToken = 0L
    private var inFlightToken: Long? = null
    private var consecutiveTimeouts = 0

    init {
        require(maxConsecutiveTimeouts > 0)
    }

    val isInFlight: Boolean
        get() = inFlightToken != null

    val timeoutStreak: Int
        get() = consecutiveTimeouts

    fun begin(): Long? {
        if (inFlightToken != null) return null
        nextToken += 1
        inFlightToken = nextToken
        return nextToken
    }

    fun complete(token: Long): Boolean {
        if (inFlightToken != token) return false
        inFlightToken = null
        consecutiveTimeouts = 0
        return true
    }

    fun timeout(token: Long): BrowserInspectionTimeoutResult {
        if (inFlightToken != token) return BrowserInspectionTimeoutResult.STALE
        inFlightToken = null
        nextToken += 1
        consecutiveTimeouts += 1
        return if (consecutiveTimeouts >= maxConsecutiveTimeouts) {
            BrowserInspectionTimeoutResult.PAUSE
        } else {
            BrowserInspectionTimeoutResult.RETRY
        }
    }

    fun reset() {
        nextToken += 1
        inFlightToken = null
        consecutiveTimeouts = 0
    }

    fun cancel() {
        nextToken += 1
        inFlightToken = null
    }
}
