package com.shouter.app

/**
 * Checks a newline-delimited persisted ID list without materializing the split
 * list used by readIds(). The delimiter and blank-entry behavior match
 * readIds(key).filter(String::isNotBlank).
 */
internal fun persistedCommandIdListContains(serializedIds: String, id: String): Boolean {
    if (id.isEmpty()) return false

    var lineStart = 0
    while (lineStart <= serializedIds.length) {
        val newline = serializedIds.indexOf('\n', lineStart)
        val lineEnd = if (newline >= 0) newline else serializedIds.length
        if (lineEnd - lineStart == id.length &&
            serializedIds.regionMatches(lineStart, id, 0, id.length)
        ) {
            return true
        }
        if (newline < 0) break
        lineStart = newline + 1
    }
    return false
}

/**
 * Looks up one persisted in-flight timestamp without building the complete
 * Map<String, Long>. Duplicate valid IDs retain the same last-valid-entry
 * behavior as readInFlight().toMap(); malformed entries remain ignored.
 */
internal fun persistedInFlightTimestamp(serialized: String, id: String): Long? {
    if (id.isEmpty()) return null

    var result: Long? = null
    serialized.lineSequence().forEach { line ->
        val separator = line.lastIndexOf('|')
        if (separator == id.length &&
            separator > 0 &&
            line.regionMatches(0, id, 0, id.length)
        ) {
            line.substring(separator + 1).toLongOrNull()?.let { result = it }
        }
    }
    return result
}
