package com.shouter.app

internal const val PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS = 6 * 60 * 60 * 1000L

/** Removes only retry deadlines that are already due. */
internal fun pruneExpiredRetryDeadlines(deadlines: MutableMap<String, Long>, nowMillis: Long) {
    deadlines.entries.removeAll { it.value <= nowMillis }
}

/** Finds expired persisted retry-deadline keys matching the supplied prefix. */
internal fun expiredRetryDeadlinePreferenceKeys(
    preferences: Map<String, *>,
    retryDeadlinePrefix: String,
    nowMillis: Long
): List<String> = preferences.entries.mapNotNull { (key, value) ->
    if (key.startsWith(retryDeadlinePrefix) && (value as? Long)?.let { it <= nowMillis } == true) key else null
}

/**
 * Avoids materializing SharedPreferences.all on every retry. Preferences are
 * scanned at most once per app-wide interval. If the wall clock moves backwards,
 * cleanup is deferred until the clock reaches the next interval boundary
 * rather than causing a full preference scan on every retry.
 */
internal fun shouldPrunePersistedRetryDeadlines(lastPrunedAtMillis: Long, nowMillis: Long): Boolean =
    lastPrunedAtMillis <= 0L ||
        (nowMillis >= lastPrunedAtMillis &&
            nowMillis - lastPrunedAtMillis >= PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS)


/** Finds handled-at timestamp keys whose command IDs are no longer retained. */
internal fun staleHandledAtPreferenceKeys(
    preferences: Map<String, *>,
    handledAtPrefix: String,
    retainedHandledIds: Set<String>
): List<String> = preferences.keys.filter { key ->
    key.startsWith(handledAtPrefix) &&
        key.removePrefix(handledAtPrefix) !in retainedHandledIds
}

/** Avoids scanning SharedPreferences more than once per profile per six hours. */
internal fun shouldPrunePersistedHandledAtTimestamps(
    lastPrunedAtMillis: Long,
    nowMillis: Long
): Boolean =
    lastPrunedAtMillis <= 0L ||
        (nowMillis >= lastPrunedAtMillis &&
            nowMillis - lastPrunedAtMillis >= PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS)
