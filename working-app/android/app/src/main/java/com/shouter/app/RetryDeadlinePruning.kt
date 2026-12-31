package com.shouter.app

internal const val PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS = 6 * 60 * 60 * 1000L

/** Removes only retry deadlines that are already due. */
internal fun pruneExpiredRetryDeadlines(deadlines: MutableMap<String, Long>, nowMillis: Long) {
    deadlines.entries.removeAll { it.value <= nowMillis }
}

/** Finds expired persisted retry-deadline keys for one browser profile. */
internal fun expiredRetryDeadlinePreferenceKeys(
    preferences: Map<String, *>,
    profilePrefix: String,
    nowMillis: Long
): List<String> = preferences.entries.mapNotNull { (key, value) ->
    if (key.startsWith(profilePrefix) && (value as? Long)?.let { it <= nowMillis } == true) key else null
}

/**
 * Avoids materializing SharedPreferences.all on every retry. A profile is
 * scanned at most once per interval, with a scan allowed on first use or
 * after a backwards wall-clock adjustment.
 */
internal fun shouldPrunePersistedRetryDeadlines(lastPrunedAtMillis: Long, nowMillis: Long): Boolean =
    lastPrunedAtMillis <= 0L ||
        nowMillis < lastPrunedAtMillis ||
        nowMillis - lastPrunedAtMillis >= PERSISTED_RETRY_DEADLINE_PRUNE_INTERVAL_MS
