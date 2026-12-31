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

/**
 * Finds expired persisted retry-deadline keys for one browser profile.
 * Other profile data, non-deadline preferences, and future deadlines are retained.
 */
internal fun expiredRetryDeadlinePreferenceKeys(
    preferences: Map<String, *>,
    profilePrefix: String,
    nowMillis: Long
): List<String> = preferences.entries.mapNotNull { (key, value) ->
    if (key.startsWith(profilePrefix) && (value as? Long)?.let { it <= nowMillis } == true) {
        key
    } else {
        null
    }
}
