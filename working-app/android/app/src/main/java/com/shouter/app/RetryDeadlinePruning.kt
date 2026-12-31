package com.shouter.app

/**
 * Removes only retry deadlines that are already due. Future deadlines remain
 * available for the existing retry gate; no command state is discarded.
 */
internal fun pruneExpiredRetryDeadlines(
    deadlines: MutableMap<String, Long>,
    nowMillis: Long
) {
    deadlines.entries.removeAll { it.value <= nowMillis }
}
