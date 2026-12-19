package org.hei.shouter.platform

/**
 * Process-local monotonic limiter for eligible accessibility events.
 *
 * It is checked before event.source is obtained, so throttled events do not cause
 * source-node access or command parsing. It retains only one elapsed-realtime value.
 */
internal class DiagnosticEventRateLimiter(
    private var minimumIntervalMillis: Long
) {
    private var lastAcceptedAtMillis: Long? = null

    init {
        require(minimumIntervalMillis > 0)
    }

    @Synchronized
    fun setEventsPerSecond(eventsPerSecond: Int) {
        require(eventsPerSecond in 1..30)
        minimumIntervalMillis = 1000L / eventsPerSecond
    }

    @Synchronized
    fun tryAcquire(nowMillis: Long): Boolean {
        require(nowMillis >= 0)
        val previous = lastAcceptedAtMillis
        if (previous == null) {
            lastAcceptedAtMillis = nowMillis
            return true
        }

        // A regressing clock is unexpected for elapsedRealtime; fail closed once.
        if (nowMillis < previous) {
            lastAcceptedAtMillis = nowMillis
            return false
        }

        if (nowMillis - previous < minimumIntervalMillis) return false

        lastAcceptedAtMillis = nowMillis
        return true
    }

    @Synchronized
    fun reset() {
        lastAcceptedAtMillis = null
    }
}
