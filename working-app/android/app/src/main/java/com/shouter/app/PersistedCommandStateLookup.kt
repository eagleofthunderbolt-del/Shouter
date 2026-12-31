package com.shouter.app

/**
 * Checks a newline-delimited persisted ID list without materializing the split
 * list used by readIds(). The delimiter and blank-entry behavior match
 * readIds(key).filter(String::isNotBlank).
 */
internal fun persistedCommandIdListContains(serializedIds: String, id: String): Boolean {
    if (id.isBlank()) return false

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
    var lineStart = 0
    while (lineStart <= serialized.length) {
        val lf = serialized.indexOf('\n', lineStart)
        val cr = serialized.indexOf('\r', lineStart)
        val delimiter = when {
            lf < 0 -> cr
            cr < 0 -> lf
            else -> minOf(lf, cr)
        }
        val lineEnd = if (delimiter >= 0) delimiter else serialized.length

        var separator = lineEnd - 1
        while (separator >= lineStart && serialized[separator] != '|') {
            separator--
        }
        if (separator - lineStart == id.length &&
            separator > lineStart &&
            serialized.regionMatches(lineStart, id, 0, id.length)
        ) {
            parseLongRange(serialized, separator + 1, lineEnd)?.let { result = it }
        }

        if (delimiter < 0) break
        lineStart = if (
            serialized[delimiter] == '\r' &&
            delimiter + 1 < serialized.length &&
            serialized[delimiter + 1] == '\n'
        ) delimiter + 2 else delimiter + 1
    }
    return result
}

/** Parses the same signed decimal Long syntax as toLongOrNull(), without a substring. */
private fun parseLongRange(value: String, start: Int, end: Int): Long? {
    if (start >= end) return null

    var index = start
    val negative = value[index] == '-'
    if (negative || value[index] == '+') index++
    if (index >= end) return null

    val limit = if (negative) Long.MIN_VALUE else -Long.MAX_VALUE
    val multiplyLimit = limit / 10L
    var result = 0L
    while (index < end) {
        val digit = value[index] - '0'
        if (digit !in 0..9 || result < multiplyLimit) return null
        result *= 10L
        if (result < limit + digit) return null
        result -= digit.toLong()
        index++
    }
    return if (negative) result else -result
}
